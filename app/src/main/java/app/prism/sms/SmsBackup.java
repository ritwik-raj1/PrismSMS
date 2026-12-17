package app.prism.sms;

import android.content.*;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteStatement;
import android.net.Uri;
import android.os.CancellationSignal;
import android.provider.DocumentsContract;
import android.provider.Telephony;
import android.util.JsonReader;
import android.util.JsonToken;
import android.util.JsonWriter;
import java.io.*;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.StandardOpenOption;
import java.security.*;
import java.util.*;

/** Portable, versioned SMS history. Never replay a queued send or reuse device-specific row, SIM or thread IDs. */
final class SmsBackup {
    private static final String FORMAT = "PrismSMS";
    private static final int VERSION = 2;
    private static final String[] COLUMNS = {"_id","thread_id","address","body","date","date_sent","type","read","seen"};
    private static final String HISTORY = "type IN (1,2,5)";
    private static final int MAX_BODY = 1024 * 1024;
    private static final int MAX_ROWS=500_000;
    private static final long MIB=1024L*1024L, MAX_BYTES=256*MIB, RESERVE=16*MIB;

    private static void requireAccess(Context c,CancellationSignal signal) {
        signal.throwIfCanceled();
        if (!Messages.isDefault(c) || c.checkSelfPermission(android.Manifest.permission.READ_SMS)
                !=android.content.pm.PackageManager.PERMISSION_GRANTED)
            throw new SecurityException("SMS access required");
    }
    static final class Limit extends IOException {
        Limit(String detail) { super(detail); }
    }
    private static void checkSpace(File directory,long bytes) throws Limit {
        if (directory.getUsableSpace()<RESERVE+bytes)
            throw new Limit("Free up storage on this phone before restoring messages.");
    }
    private static void checkCount(int count) throws Limit {
        if (count>=MAX_ROWS) throw new Limit("This backup exceeds 500,000 messages.");
    }
    // Apply a byte budget to the document as well as the decrypted stream. A
    // valid encrypted file adds roughly 80 KiB of frames at the maximum size.
    private static final class LimitedInput extends FilterInputStream {
        private final CancellationSignal cancellation;
        private long left;
        LimitedInput(InputStream source,long limit,CancellationSignal signal) {
            super(source); left=limit; cancellation=signal;
        }
        private void debit(int count) throws Limit {
            if (count>0 && (left-=count)<0) throw new Limit("This backup exceeds the 256 MiB limit.");
        }
        @Override public int read() throws IOException {
            cancellation.throwIfCanceled();
            int value=in.read();
            if (value>=0) debit(1);
            return value;
        }
        @Override public int read(byte[] bytes,int start,int length) throws IOException {
            cancellation.throwIfCanceled();
            int read=in.read(bytes,start,(int)Math.min(length,left+1));
            debit(read);
            return read;
        }
    }
    private static final class LimitedOutput extends FilterOutputStream {
        private final CancellationSignal cancellation;
        private final File stagingDirectory;
        private long written,nextCheck;
        LimitedOutput(OutputStream dest,CancellationSignal signal,File stagingDirectory) {
            super(dest); cancellation=signal; this.stagingDirectory=stagingDirectory;
        }
        private void debit(int size) throws Limit {
            cancellation.throwIfCanceled();
            written+=size;
            // Staging upgrades older files with missing metadata.
            if (written>(stagingDirectory==null ? MAX_BYTES : MAX_BYTES+32*MIB))
                throw new Limit("This backup exceeds the 256 MiB limit.");
            if (stagingDirectory!=null && written>=nextCheck) {
                checkSpace(stagingDirectory,MIB);
                nextCheck=written+MIB;
            }
        }
        @Override public void write(int b) throws IOException { debit(1); out.write(b); }
        @Override public void write(byte[] bytes,int start,int length) throws IOException {
            debit(length);
            out.write(bytes,start,length);
        }
        @Override public void close() throws IOException {
            // The staging channel will be rewound and read before it is closed.
            if (stagingDirectory!=null) flush();
            else super.close();
        }
    }

    static final class Preview {
        final int count;
        final long created;
        final String checksum;
        Preview(int count,long created,String checksum) {
            this.count=count; this.created=created; this.checksum=checksum;
        }
    }
    static final class Result {
        final int added, skipped;
        Result(int added,int skipped) { this.added=added; this.skipped=skipped; }
    }

    private static SharedPreferences threads(Context c) { return c.getSharedPreferences("archived_threads",0); }
    private static boolean isCategory(Object value) {
        if (!(value instanceof String)) return false;
        try { return Category.valueOf((String)value)!=Category.IMPORTANT; }
        catch (IllegalArgumentException unknown) { return false; }
    }
    // Older Prism versions can still read backups without per-message annotations.
    // Sender defaults and learned rules are local preferences, never exported.
    private static int exportVersion(Map<String,?> choices,Set<String> bin) {
        for (Map.Entry<String,?> pref:choices.entrySet()) {
            String name=pref.getKey();
            if (name.startsWith("star:") && Boolean.TRUE.equals(pref.getValue()) && !bin.contains(name.substring(5)))
                return VERSION;
            if (name.startsWith("one:") && isCategory(pref.getValue()) && !bin.contains(name.substring(4)))
                return VERSION;
        }
        return 1;
    }
    private static MessageDigest sha256() {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException impossible) { throw new AssertionError(impossible); }
    }
    private static byte[] bytes(String value) { return value.getBytes(StandardCharsets.UTF_8); }
    private static String base64(byte[] value) {
        return android.util.Base64.encodeToString(value,android.util.Base64.NO_WRAP);
    }

    private static final class Entry {
        String address, body;
        long date, sent;
        int type;
        boolean read, seen, archivedChat, archivedSms, keepOtp, starred;
        String category="";

        Entry(Cursor cursor) {
            address=cursor.getString(2);
            if (address==null || address.trim().isEmpty()) address="Unknown";
            body=cursor.isNull(3) ? "" : cursor.getString(3);
            date=cursor.getLong(4); sent=Math.max(0,cursor.getLong(5)); type=cursor.getInt(6);
            read=cursor.getInt(7)!=0; seen=cursor.getInt(8)!=0;
        }
        Entry(JsonReader in,int version) throws IOException {
            in.beginObject();
            field(in,"address",JsonToken.STRING); address=in.nextString();
            field(in,"body",JsonToken.STRING); body=in.nextString();
            field(in,"date",JsonToken.NUMBER); date=in.nextLong();
            field(in,"dateSent",JsonToken.NUMBER); sent=in.nextLong();
            field(in,"type",JsonToken.NUMBER); type=in.nextInt();
            field(in,"read",JsonToken.BOOLEAN); read=in.nextBoolean();
            field(in,"seen",JsonToken.BOOLEAN); seen=in.nextBoolean();
            field(in,"archivedChat",JsonToken.BOOLEAN); archivedChat=in.nextBoolean();
            field(in,"archivedSms",JsonToken.BOOLEAN); archivedSms=in.nextBoolean();
            field(in,"keepOtp",JsonToken.BOOLEAN); keepOtp=in.nextBoolean();
            if (version>=2) {
                field(in,"starred",JsonToken.BOOLEAN); starred=in.nextBoolean();
                field(in,"category",JsonToken.STRING); category=in.nextString();
                if (!category.isEmpty() && !isCategory(category)) throw new IOException("Invalid SMS category");
            }
            in.endObject();
            validate();
        }
        void validate() throws IOException {
            if (address==null || address.trim().isEmpty() || address.length()>512 || address.indexOf('\0')>=0
                    || body.length()>MAX_BODY || date<0 || sent<0 ||
                    (type!=Telephony.Sms.MESSAGE_TYPE_INBOX && type!=Telephony.Sms.MESSAGE_TYPE_SENT
                        && type!=Telephony.Sms.MESSAGE_TYPE_FAILED)) throw new IOException("Invalid SMS record");
        }
        void write(JsonWriter out,int version) throws IOException {
            out.beginObject().name("address").value(address).name("body").value(body)
                .name("date").value(date).name("dateSent").value(sent).name("type").value(type)
                .name("read").value(read).name("seen").value(seen)
                .name("archivedChat").value(archivedChat).name("archivedSms").value(archivedSms)
                .name("keepOtp").value(keepOtp);
            if (version>=2) out.name("starred").value(starred).name("category").value(category);
            out.endObject();
        }
        // Message identity excludes mutable flags. An SMS read after backup is still the same SMS.
        byte[] identity(MessageDigest digest) {
            digest.update(bytes(date+":"+type+":"+address.length()+":"+address));
            return digest.digest(bytes(body));
        }
        void checksum(MessageDigest file,MessageDigest row,int version) {
            file.update(identity(row));
            String metadata=version>=2 ? ":"+starred+":"+category : "";
            file.update(bytes(":"+sent+":"+read+":"+seen+":"+archivedChat+":"+archivedSms+":"+keepOtp+metadata+"\n"));
        }
    }

    private static MessageDigest checksum(long created,int version) {
        MessageDigest digest=sha256();
        digest.update(bytes(FORMAT+":"+version+":"+created+"\n"));
        return digest;
    }

    private static Cursor history(Context c,CancellationSignal signal) throws IOException {
        requireAccess(c,signal);
        Cursor rows=c.getContentResolver().query(Telephony.Sms.CONTENT_URI,COLUMNS,HISTORY,null,"date ASC, _id ASC",signal);
        if (rows==null) throw new IOException("SMS provider unavailable");
        return rows;
    }

    // Only an empty document returned by CREATE_DOCUMENT may be removed after a failed write.
    static boolean emptyDocument(Context c,Uri uri,CancellationSignal signal) {
        try {
            if (!DocumentsContract.isDocumentUri(c,uri)) return false;
            try (Cursor result=c.getContentResolver().query(uri,
                    new String[]{DocumentsContract.Document.COLUMN_SIZE},null,null,null,signal)) {
                return result!=null && result.moveToFirst() && !result.isNull(0) && result.getLong(0)==0;
            }
        } catch (RuntimeException unknown) { return false; }
    }
    static int exportUsing(Context c,Uri target,BackupCipher protection,CancellationSignal signal) throws IOException {
        requireAccess(c,signal);
        long created=System.currentTimeMillis();
        Set<String> bin=Mailbox.bin(c).getAll().keySet();
        Map<String,?> choices=CategoryRules.preferences(c).getAll();
        int version=exportVersion(choices,bin);
        MessageDigest file=checksum(created,version), row=sha256();
        Set<String> chats=threads(c).getAll().keySet();
        Set<String> filed=Mailbox.messageArchive(c).getAll().keySet();
        Set<String> kept=OtpCleanup.kept(c).getAll().keySet();
        int count=0;
        String expected;
        try (Cursor cursor=history(c,signal);
             OutputStream stream=c.getContentResolver().openOutputStream(target,"wt")) {
            if (stream==null) throw new IOException("No writable document");
            requireAccess(c,signal);
            try (JsonWriter out=writer(new LimitedOutput(protection==null ? stream : protection.encrypt(stream),signal,null))) {
                out.beginObject().name("format").value(FORMAT).name("version").value(version)
                    .name("created").value(created).name("messages").beginArray();
                while (cursor.moveToNext()) {
                    signal.throwIfCanceled();
                    String key=cursor.getLong(0)+":"+cursor.getLong(4);
                    if (bin.contains(key)) continue;
                    if ((count&63)==0) requireAccess(c,signal);
                    checkCount(count);
                    Entry entry=new Entry(cursor);
                    entry.validate();
                    entry.archivedChat=chats.contains(cursor.getString(1));
                    entry.archivedSms=filed.contains(key);
                    entry.keepOtp=kept.contains(key);
                    if (version>=2) {
                        entry.starred=Boolean.TRUE.equals(choices.get("star:"+key));
                        Object exact=choices.get("one:"+key);
                        if (isCategory(exact)) entry.category=(String)exact;
                    }
                    entry.write(out,version);
                    entry.checksum(file,row,version);
                    count++;
                }
                requireAccess(c,signal);
                expected=base64(file.digest());
                out.endArray().name("count").value(count).name("sha256").value(expected).endObject();
            }
        }
        // A stale or partially synced document must not be presented as a verified backup.
        Preview saved=inspectUsing(c,target,protection,signal);
        if (count!=saved.count || !expected.equals(saved.checksum)) throw new IOException("Backup verification failed");
        return count;
    }

    private static JsonWriter writer(OutputStream stream) {
        return new JsonWriter(new BufferedWriter(new OutputStreamWriter(stream,StandardCharsets.UTF_8)));
    }
    private static void field(JsonReader in,String name,JsonToken type) throws IOException {
        if (!name.equals(in.nextName()) || in.peek()!=type) throw new IOException("Unexpected backup field");
    }

    // JsonReader streams the array. Limit a single malformed value before it can exhaust memory.
    private static final class RecordReader extends FilterReader {
        int size;
        RecordReader(InputStream stream) { super(new InputStreamReader(stream,StandardCharsets.UTF_8.newDecoder())); }
        @Override public int read(char[] buffer,int offset,int length) throws IOException {
            int n=super.read(buffer,offset,length);
            if (n>0 && (size+=n)>6*MAX_BODY+16384) throw new IOException("Oversized SMS record");
            return n;
        }
    }

    static boolean isEncrypted(Context c,Uri uri,CancellationSignal signal) throws IOException {
        requireAccess(c,signal);
        try (InputStream stream=c.getContentResolver().openInputStream(uri)) {
            if (stream==null) throw new IOException("No readable document");
            return BackupCipher.hasMagic(new BufferedInputStream(stream));
        }
    }
    static Preview inspectUsing(Context c,Uri uri,BackupCipher protection,CancellationSignal signal) throws IOException {
        return checkFile(c,uri,null,protection,signal);
    }

    private static Preview checkFile(Context c,Uri uri,JsonWriter stage,BackupCipher protection,CancellationSignal signal) throws IOException {
        requireAccess(c,signal);
        try (InputStream stream=c.getContentResolver().openInputStream(uri)) {
            if (stream==null) throw new IOException("No readable document");
            InputStream payload=protection==null ? stream : protection.decrypt(new LimitedInput(stream,MAX_BYTES+MIB,signal));
            RecordReader input=new RecordReader(new LimitedInput(payload,MAX_BYTES,signal));
            try (JsonReader in=new JsonReader(input)) {
                in.beginObject();
                field(in,"format",JsonToken.STRING);
                if (!FORMAT.equals(in.nextString())) throw new IOException("Not a Prism backup");
                field(in,"version",JsonToken.NUMBER);
                int version=in.nextInt();
                if (version<1 || version>VERSION) throw new IOException("Unsupported backup version");
                field(in,"created",JsonToken.NUMBER);
                long created=in.nextLong();
                if (created<=0) throw new IOException("Invalid backup timestamp");
                MessageDigest file=checksum(created,version), row=sha256();
                int count=0;
                field(in,"messages",JsonToken.BEGIN_ARRAY);
                in.beginArray();
                while (in.hasNext()) {
                    checkCount(count);
                    if ((count&255)==0) requireAccess(c,signal);
                    input.size=0;
                    Entry entry=new Entry(in,version);
                    entry.checksum(file,row,version);
                    if (stage!=null) entry.write(stage,VERSION);
                    count++;
                }
                in.endArray();
                field(in,"count",JsonToken.NUMBER);
                if (in.nextInt()!=count) throw new IOException("Incomplete SMS history");
                field(in,"sha256",JsonToken.STRING);
                String digest=base64(file.digest());
                if (!digest.equals(in.nextString())) throw new IOException("Backup checksum failed");
                in.endObject();
                if (in.peek()!=JsonToken.END_DOCUMENT) throw new IOException("Unexpected trailing data");
                requireAccess(c,signal);
                return new Preview(count,created,digest);
            }
        } catch (IllegalStateException | IllegalArgumentException invalid) {
            throw new IOException("Invalid backup",invalid);
        }
    }

    static Result restoreUsing(Context c,Uri uri,Preview approved,BackupCipher protection,CancellationSignal signal) throws IOException {
        requireAccess(c,signal);
        if (approved==null) throw new IOException("Review backup first");
        // The picker may point to a mutable cloud document. Validate and stage
        // the exact approved data before making even the first provider write.
        File directory=c.getCacheDir();
        checkSpace(directory,MIB);
        File stage=new File(directory,"prism-import-"+UUID.randomUUID()+".tmp");
        try (FileChannel data=FileChannel.open(stage.toPath(),StandardOpenOption.CREATE_NEW,
                StandardOpenOption.READ,StandardOpenOption.WRITE,StandardOpenOption.DELETE_ON_CLOSE)) {
            // On Android require an unlinked file before writing any plaintext.
            // The open channel stays valid even after the directory entry is gone.
            if (File.separatorChar=='/' && stage.exists() && !stage.delete())
                throw new IOException("Cannot safely stage backup");
            try (JsonWriter out=writer(new LimitedOutput(Channels.newOutputStream(data),signal,directory))) {
                out.beginArray();
                Preview current=checkFile(c,uri,out,protection,signal);
                if (!approved.checksum.equals(current.checksum) || approved.count!=current.count)
                    throw new IOException("Backup changed since preview");
                out.endArray();
            }
            data.position(0);
            try (JsonReader in=new JsonReader(new InputStreamReader(Channels.newInputStream(data),StandardCharsets.UTF_8))) {
                try { return merge(c,in,signal); }
                finally { OtpCleanup.invalidate(c); }
            }
        }
    }

    // Keep history identities in a disposable, size-limited index. No message
    // bodies or addresses enter this database. Serialize restores, while regular
    // mailbox operations need only wait for a small batch of provider writes.
    private static synchronized Result merge(Context c,JsonReader in,CancellationSignal signal) throws IOException {
        requireAccess(c,signal);
        File directory=c.getCacheDir();
        File index=new File(directory,"prism-import-index.db");
        if (index.exists() && !SQLiteDatabase.deleteDatabase(index))
            throw new IOException("Could not reset restore index");
        checkSpace(directory,MIB);
        try (SQLiteDatabase db=SQLiteDatabase.openOrCreateDatabase(index,(SQLiteDatabase.CursorFactory)null)) {
            db.setMaximumSize(128*MIB);
            db.execSQL("CREATE TABLE matches (digest TEXT,hidden INTEGER,smsKey TEXT,PRIMARY KEY(digest,hidden,smsKey)) WITHOUT ROWID");
            db.execSQL("CREATE TABLE existingThreads (id INTEGER PRIMARY KEY)");
            MessageDigest digest=sha256();
            // Salt the temporary index so a crash cannot leave reusable body fingerprints.
            byte[] salt=new byte[16];
            new SecureRandom().nextBytes(salt);
            indexHistory(c,db,digest,salt,signal);
            return importRows(c,in,db,digest,salt,signal);
        } finally {
            SQLiteDatabase.deleteDatabase(index);
        }
    }

    private static void indexHistory(Context c,SQLiteDatabase db,MessageDigest digest,byte[] salt,
            CancellationSignal signal) throws IOException {
        SharedPreferences bin=Mailbox.bin(c);
        int count=0;
        try (Cursor cursor=history(c,signal);
             SQLiteStatement add=db.compileStatement("INSERT INTO matches VALUES (?,?,?)");
             SQLiteStatement thread=db.compileStatement("INSERT OR IGNORE INTO existingThreads VALUES (?)")) {
            db.beginTransaction();
            try {
                while (cursor.moveToNext()) {
                    signal.throwIfCanceled();
                    if ((count++&1023)==0) {
                        requireAccess(c,signal);
                        checkSpace(c.getCacheDir(),MIB);
                    }
                    thread.bindLong(1,cursor.getLong(1));
                    thread.execute();
                    Entry entry=new Entry(cursor);
                    String key=cursor.getLong(0)+":"+entry.date;
                    digest.update(salt);
                    add.bindString(1,base64(entry.identity(digest)));
                    add.bindLong(2,bin.contains(key) ? 1 : 0);
                    add.bindString(3,key);
                    add.execute();
                }
                db.setTransactionSuccessful();
            } finally { db.endTransaction(); }
        }
    }

    private static Result importRows(Context c,JsonReader in,SQLiteDatabase db,MessageDigest digest,
            byte[] salt,CancellationSignal signal) throws IOException {
        SharedPreferences bin=Mailbox.bin(c), archived=threads(c);
        Map<String,Long> ids=new LinkedHashMap<String,Long>(128,.75f,true) {
            @Override protected boolean removeEldestEntry(Map.Entry<String,Long> eldest) { return size()>256; }
        };
        int added=0,skipped=0;
        in.beginArray();
        try (SQLiteStatement match=db.compileStatement(
                "SELECT COALESCE((SELECT hidden||smsKey FROM matches WHERE digest=? ORDER BY hidden,smsKey LIMIT 1),'')");
             SQLiteStatement consume=db.compileStatement(
                "DELETE FROM matches WHERE digest=? AND hidden=? AND smsKey=?");
             SQLiteStatement existing=db.compileStatement(
                "SELECT EXISTS(SELECT 1 FROM existingThreads WHERE id=?)")) {
            while (in.hasNext()) {
                requireAccess(c,signal);
                checkSpace(c.getCacheDir(),MIB);
                List<Entry> batch=new ArrayList<>(64);
                int chars=0;
                while (batch.size()<64 && chars<131072 && in.hasNext()) {
                    signal.throwIfCanceled();
                    Entry entry=new Entry(in,VERSION);
                    batch.add(entry);
                    chars+=entry.body.length();
                }
                db.beginTransaction();
                try {
                    synchronized (Mailbox.class) {
                        requireAccess(c,signal);
                        Set<String> recover=new HashSet<>();
                        SharedPreferences.Editor file=Mailbox.messageArchive(c).edit();
                        SharedPreferences.Editor kept=OtpCleanup.kept(c).edit();
                        SharedPreferences.Editor choices=CategoryRules.preferences(c).edit();
                        try {
                            for (Entry entry:batch) {
                                signal.throwIfCanceled();
                                digest.update(salt);
                                String hash=base64(entry.identity(digest));
                                match.bindString(1,hash);
                                String found=match.simpleQueryForString();
                                if (!found.isEmpty()) {
                                    // Consume one occurrence. An identical second delivery
                                    // in a real backup must survive a phone reset.
                                    boolean hidden=found.charAt(0)=='1';
                                    String key=found.substring(1);
                                    consume.bindString(1,hash);
                                    consume.bindLong(2,hidden ? 1 : 0);
                                    consume.bindString(3,key);
                                    consume.execute();
                                    if (hidden && bin.contains(key)) recover.add(key);
                                    else skipped++;
                                    continue;
                                }
                                long thread=ids.computeIfAbsent(entry.address,a -> Telephony.Threads.getOrCreateThreadId(c,a));
                                String key=insertHistory(c,entry,thread);
                                String threadKey=Long.toString(thread);
                                if (entry.archivedChat && !archived.contains(threadKey)) {
                                    existing.bindLong(1,thread);
                                    if (existing.simpleQueryForLong()==0)
                                        archived.edit().putString(threadKey,entry.address).apply();
                                }
                                if (entry.archivedSms || (entry.archivedChat && !archived.contains(threadKey)))
                                    file.putBoolean(key,true);
                                if (entry.keepOtp) kept.putBoolean(key,true);
                                if (entry.starred) choices.putBoolean("star:"+key,true);
                                if (!entry.category.isEmpty()) choices.putString("one:"+key,entry.category);
                                added++;
                            }
                        } finally {
                            // Persist metadata for rows already inserted even if interrupted.
                            file.apply(); kept.apply(); choices.apply();
                        }
                        if (!recover.isEmpty()) {
                            requireAccess(c,signal);
                            if (!Mailbox.restoreKeys(c,recover)) throw new IOException("Could not restore matching SMS from the Bin");
                            added+=recover.size();
                        }
                    }
                    db.setTransactionSuccessful();
                } finally { db.endTransaction(); }
            }
        }
        in.endArray();
        return new Result(added,skipped);
    }

    private static String insertHistory(Context c,Entry entry,long thread) throws IOException {
        ContentValues values=new ContentValues();
        values.put("thread_id",thread);
        values.put("address",entry.address); values.put("body",entry.body);
        values.put("date",entry.date); values.put("date_sent",entry.sent);
        values.put("read",entry.read ? 1 : 0); values.put("seen",entry.seen ? 1 : 0);
        values.put("type",entry.type);
        // Insert history only. There is no outbox entry or call to SmsManager.
        Uri inserted=c.getContentResolver().insert(Telephony.Sms.CONTENT_URI,values);
        if (inserted==null) throw new IOException("SMS insert failed");
        return ContentUris.parseId(inserted)+":"+entry.date;
    }
}
