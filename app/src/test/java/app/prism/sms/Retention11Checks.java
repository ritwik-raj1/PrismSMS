package app.prism.sms;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

import android.Manifest;
import android.app.Application;
import android.app.role.RoleManager;
import android.content.*;
import android.database.*;
import android.database.sqlite.SQLiteDatabase;
import android.net.Uri;
import android.os.CancellationSignal;
import android.os.OperationCanceledException;
import android.provider.Telephony;
import java.io.*;
import java.nio.file.Files;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowContentResolver;

/** Local SDK 35 shadows only. The SMS provider and document are synthetic. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk=35)
public class Retention11Checks {
    private final Uri file=Uri.parse("content://synthetic.documents/document/41");
    private final String sender="VM-MOCKAA-S", code="Your verification code is 941273.";
    private final long now=System.currentTimeMillis();
    private Application app;
    private RoleManager role;
    private SQLiteDatabase db;
    private ByteArrayOutputStream document;
    private CancellationSignal signal;
    private int inserts, scans;
    private boolean cancelInsert;

    @Before public void setup() {
        app=RuntimeEnvironment.getApplication();
        role=app.getSystemService(RoleManager.class);
        shadowOf(app).grantPermissions(Manifest.permission.READ_SMS);
        shadowOf(role).addHeldRole(RoleManager.ROLE_SMS);
        signal=new CancellationSignal();
        db=SQLiteDatabase.create(null);
        db.execSQL("CREATE TABLE sms (_id INTEGER PRIMARY KEY AUTOINCREMENT,thread_id INTEGER,address TEXT,"
            +"body TEXT,date INTEGER,date_sent INTEGER DEFAULT 0,type INTEGER,read INTEGER DEFAULT 0,"
            +"seen INTEGER DEFAULT 0,sub_id INTEGER DEFAULT -1)");
        ShadowContentResolver resolver=shadowOf(app.getContentResolver());
        resolver.registerOutputStreamSupplier(file,()->document=new ByteArrayOutputStream());
        resolver.registerInputStreamSupplier(file,()->new ByteArrayInputStream(document.toByteArray()));
        ContentProvider provider=new ContentProvider() {
            public boolean onCreate() { return true; }
            public String getType(Uri uri) { return null; }
            public Cursor query(Uri uri,String[] projection,String selection,String[] args,String order) {
                if ("mms-sms".equals(uri.getAuthority())) {
                    MatrixCursor threads=new MatrixCursor(new String[]{"_id"});
                    threads.addRow(new Object[]{71L});
                    return threads;
                }
                assertEquals(Telephony.Sms.CONTENT_URI,uri);
                scans++;
                return db.query("sms",projection,selection,args,null,null,order);
            }
            public Uri insert(Uri uri,ContentValues values) {
                assertEquals(Telephony.Sms.CONTENT_URI,uri);
                assertEquals(Integer.valueOf(1),values.getAsInteger("type"));
                assertFalse(values.containsKey("_id"));
                inserts++;
                if (cancelInsert) signal.cancel();
                return ContentUris.withAppendedId(uri,db.insertOrThrow("sms",null,values));
            }
            public int update(Uri uri,ContentValues v,String where,String[] args) {
                throw new AssertionError("Unexpected update");
            }
            public int delete(Uri uri,String where,String[] args) {
                assertEquals(Telephony.Sms.CONTENT_URI,uri);
                assertTrue(where.contains("_id=? AND date=?"));
                return db.delete("sms",where,args);
            }
        };
        ShadowContentResolver.registerProviderInternal("sms",provider);
        ShadowContentResolver.registerProviderInternal("mms-sms",provider);
    }

    @After public void close() {
        db.close();
        String[] leftovers=app.getCacheDir().list((dir,name)->name.startsWith("prism-import-"));
        assertArrayEquals(new String[0],leftovers);
    }

    private Row add(long id,long hours,String body) {
        long date=now-TimeUnit.HOURS.toMillis(hours);
        db.execSQL("INSERT INTO sms (_id,thread_id,date,address,body,type) VALUES (?,71,?,?,?,1)",
            new Object[]{id,date,sender,body});
        return new Row(71,id,date,sender,body,1,-1,1);
    }
    private long rows() { return DatabaseUtils.queryNumEntries(db,"sms"); }
    @Test public void coldInboxFetchesOnlyMatchingHeadsAndPreservesCounts() {
        add(1,3,"older"); add(2,1,"latest"); add(3,2,"other");
        db.execSQL("UPDATE sms SET thread_id=72 WHERE _id=3");
        java.util.List<Row> previews=new java.util.ArrayList<>();
        InboxProjection projection=new InboxProjection(previews,true,Collections.emptySet());
        try (Cursor c=SmsRepository.query(app,true,null,null,false)) {
            assertEquals(-1,c.getColumnIndex("body"));
            while(c.moveToNext()) projection.add(SmsRepository.read(c,true));
        }
        projection.loadPreviewBodies(app); projection.finish();
        assertEquals(2,previews.size()); assertEquals(2,previews.get(0).unreadCount);
        assertEquals("latest",previews.get(0).body); assertEquals("other",previews.get(1).body);
        assertEquals(2,scans);
    }
    private SmsBackup.Preview save(int count) throws Exception {
        assertEquals(count,SmsBackup.exportUsing(app,file,null,signal));
        return SmsBackup.inspectUsing(app,file,null,signal);
    }

    @Test public void backupRecoversOnlyMatchingBinnedRowsAndKeepsDuplicateDeliveries() throws Exception {
        Row first=add(1,10,code);
        add(2,10,code);
        Row privateRow=add(3,11,"ONLY_IN_BIN");
        assertTrue(Mailbox.move(app,Collections.singletonList(privateRow),false));
        SmsBackup.Preview checked=save(2);
        assertFalse(document.toString("UTF-8").contains("ONLY_IN_BIN"));
        db.execSQL("DELETE FROM sms WHERE _id=2");
        assertTrue(Mailbox.move(app,Collections.singletonList(first),false));
        SmsBackup.Result r=SmsBackup.restoreUsing(app,file,checked,null,signal);
        assertEquals(2,r.added);
        assertEquals(1,inserts);
        assertEquals(3,rows());
        assertTrue(OtpCleanup.kept(app).contains(first.key()));
        assertEquals(Collections.singleton(privateRow.key()),Mailbox.bin(app).getAll().keySet());
        assertEquals(2,SmsBackup.restoreUsing(app,file,checked,null,signal).skipped);
        assertEquals(1,inserts);
    }

    @Test public void protectedFileWithUnmodifiedPreviewRestoresOnlyAfterAuthentication() throws Exception {
        add(1,7,"SYNTHETIC_SECRET 📫");
        char[] password="test 42 ⁂ Retention".toCharArray();
        try (BackupCipher key=new BackupCipher(password)) {
            assertEquals(1,SmsBackup.exportUsing(app,file,key,signal));
        }
        assertArrayEquals(new char[password.length],password);
        assertFalse(document.toString("UTF-8").contains("SYNTHETIC_SECRET"));
        assertTrue(SmsBackup.isEncrypted(app,file,signal));
        db.execSQL("DELETE FROM sms");
        try (BackupCipher key=new BackupCipher("test 42 ⁂ Retention".toCharArray())) {
            SmsBackup.Preview checked=SmsBackup.inspectUsing(app,file,key,signal);
            byte[] good=document.toByteArray(), modified=good.clone();
            modified[modified.length-1]^=1;
            document.reset(); document.write(modified);
            assertThrows(IOException.class,()->SmsBackup.restoreUsing(app,file,checked,key,signal));
            assertEquals(0,inserts);
            document.reset(); document.write(good);
            assertEquals(1,SmsBackup.restoreUsing(app,file,checked,key,signal).added);
            assertEquals(1,rows());
        }
    }

    @Test public void validDocumentReplacementAndLossOfRoleBothStopRestoreBeforeWrites() throws Exception {
        add(1,1,"First");
        SmsBackup.Preview original=save(1);
        db.execSQL("UPDATE sms SET body='Second'");
        SmsBackup.Preview replacement=save(1);
        db.execSQL("DELETE FROM sms");
        assertThrows(IOException.class,()->SmsBackup.restoreUsing(app,file,original,null,signal));
        shadowOf(role).removeHeldRole(RoleManager.ROLE_SMS);
        assertThrows(SecurityException.class,()->SmsBackup.restoreUsing(app,file,replacement,null,signal));
        assertThrows(SecurityException.class,()->SmsBackup.exportUsing(app,file,null,signal));
        assertEquals(0,inserts);
    }

    @Test public void canceledImportKeepsAlreadyWrittenMetadataAndRetryIsSafe() throws Exception {
        Row first=add(1,12,"Earlier");
        add(2,11,"Later");
        Mailbox.messageArchive(app).edit().putBoolean(first.key(),true).apply();
        SmsBackup.Preview preview=save(2);
        db.execSQL("DELETE FROM sms");
        Mailbox.messageArchive(app).edit().clear().apply();
        cancelInsert=true;
        assertThrows(OperationCanceledException.class,()->SmsBackup.restoreUsing(app,file,preview,null,signal));
        assertEquals(1,rows());
        assertEquals("Earlier",BinItem.loadArchived(app).get(0).body);
        cancelInsert=false;
        signal=new CancellationSignal();
        SmsBackup.Result restored=SmsBackup.restoreUsing(app,file,preview,null,signal);
        assertEquals(1,restored.added); assertEquals(1,restored.skipped);
        assertEquals(2,rows());
    }

    @Test public void previewNeverContainsRawTextAndAnIdReuseCannotExposeOrDeleteAnotherSms() throws Exception {
        Row row=add(1,10,code);
        File cache=new File(app.getCacheDir(),"inbox-preview");
        Files.write(cache.toPath(),("PSM1"+code).getBytes(UTF_8));
        assertTrue(InboxPreview.read(app).isEmpty());
        assertFalse(cache.exists());
        row.unreadCount=9;
        assertTrue(InboxPreview.write(app,Collections.singletonList(row)));
        String bytes=new String(Files.readAllBytes(cache.toPath()),UTF_8);
        assertFalse(bytes.contains("941273"));
        assertFalse(bytes.contains(sender));
        assertEquals(9,InboxPreview.read(app).get(0).unreadCount);
        db.execSQL("UPDATE sms SET body='Changed'");
        assertEquals("Changed",InboxPreview.read(app).get(0).body);
        Mailbox.messageArchive(app).edit().putBoolean(row.key(),true).apply();
        db.execSQL("UPDATE sms SET date=date+1");
        assertTrue(InboxPreview.read(app).isEmpty());
        assertTrue(BinItem.loadArchived(app).isEmpty());
        assertTrue(Mailbox.move(app,Collections.singletonList(row),false));
        assertFalse(cache.exists());
        String token=Mailbox.token(row.key(),Mailbox.bin(app).getAll().get(row.key()));
        assertEquals(1,Mailbox.deletePermanently(app,Collections.singleton(token)));
        assertEquals(1,rows());
        assertTrue(Mailbox.messageArchive(app).getAll().isEmpty());
    }

    @Test public void cleanupIsCancelableThrottledAndIncludesOlderSmsAddedAfterScan() {
        Row old=add(1,88,code);
        Row archived=add(2,90,code);
        add(3,2,code);
        add(4,200,"ordinary message");
        Mailbox.messageArchive(app).edit().putBoolean(archived.key(),true).apply();
        OtpCleanup.setChoice(app,1);
        signal.cancel();
        assertThrows(OperationCanceledException.class,()->OtpCleanup.run(app,signal));
        assertThrows(OperationCanceledException.class,()->Mailbox.purge(app,signal));
        assertEquals(0,scans);
        assertEquals(1,OtpCleanup.run(app));
        assertTrue(Mailbox.bin(app).contains(old.key()));
        assertFalse(Mailbox.bin(app).contains(archived.key()));
        int before=scans;
        assertEquals(0,OtpCleanup.run(app));
        assertEquals(before,scans);
        Row imported=add(5,96,code);
        app.getSharedPreferences("otp_cleanup",0).edit().putLong("last_scan",now-7200000L).apply();
        assertEquals(1,OtpCleanup.run(app));
        assertTrue(Mailbox.bin(app).contains(imported.key()));
        Mailbox.messageArchive(app).edit().clear().apply();
        OtpCleanup.invalidate(app);
        app.getSharedPreferences("otp_cleanup",0).edit().putLong("last_scan",now-7200000L).apply();
        assertEquals(1,OtpCleanup.run(app));
        assertTrue(Mailbox.bin(app).contains(archived.key()));
        assertEquals(5,rows());
    }
}
