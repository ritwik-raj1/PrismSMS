package app.prism.sms;

import java.io.*;
import java.nio.ByteBuffer;
import java.security.*;
import java.util.Arrays;
import javax.crypto.*;
import javax.crypto.spec.*;

/**
 * Prism protected backup v1. All integers are big endian.
 * PRISMSMS | version | salt[16] | nonce prefix[8], then
 * (length[4] | ciphertext[length] | GCM tag[16]) including a mandatory empty last record.
 * Each chunk has a distinct counter IV. Authenticate its length and the entire file header.
 * Chunking bounds memory even on Android providers that buffer all GCM input until doFinal.
 */
final class BackupCipher implements AutoCloseable {
    private static final byte[] MAGIC={'P','R','I','S','M','S','M','S'};
    private static final int VERSION=1, ROUNDS=600000, CHUNK=65536;
    private static final int SALT=MAGIC.length+1, PREFIX=SALT+16, HEADER=PREFIX+8;
    private char[] password;
    private byte[] key, boundHeader;

    // Take ownership of this array. Only the derived, file-specific key survives until review.
    BackupCipher(char[] password) {
        this.password=password;
    }

    static boolean hasMagic(InputStream stream) throws IOException {
        for (byte b : MAGIC) if (stream.read()!=(b&255)) return false;
        return true;
    }

    private void bind(byte[] header) throws IOException {
        if (key!=null) {
            if (!Arrays.equals(header,boundHeader)) throw new IOException("Backup changed");
            return;
        }
        if (password==null || password.length==0) throw new IOException("Password required");
        PBEKeySpec spec=new PBEKeySpec(password,Arrays.copyOfRange(header,SALT,PREFIX),ROUNDS,256);
        try {
            key=SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
            boundHeader=header;
        } catch (GeneralSecurityException invalid) {
            throw new IOException("Password derivation unavailable",invalid);
        } finally {
            spec.clearPassword();
            Arrays.fill(password,'\0'); password=null;
        }
    }

    private byte[] crypt(int mode,long counter,int length,byte[] data,int size) throws IOException {
        if (counter>0xffffffffL) throw new IOException("Backup too large");
        byte[] iv=ByteBuffer.allocate(12).put(boundHeader,PREFIX,8).putInt((int)counter).array();
        try {
            Cipher aes=Cipher.getInstance("AES/GCM/NoPadding");
            aes.init(mode,new SecretKeySpec(key,"AES"),new GCMParameterSpec(128,iv));
            aes.updateAAD(boundHeader);
            aes.updateAAD(ByteBuffer.allocate(4).putInt(length).array());
            return aes.doFinal(data,0,size);
        } catch (GeneralSecurityException invalid) {
            throw new IOException("Backup authentication failed",invalid);
        }
    }

    OutputStream encrypt(OutputStream destination) throws IOException {
        if (key!=null) throw new IOException("A new key is required for each backup");
        byte[] header=new byte[HEADER];
        new SecureRandom().nextBytes(header);
        System.arraycopy(MAGIC,0,header,0,MAGIC.length);
        header[MAGIC.length]=VERSION;
        bind(header);
        DataOutputStream out=new DataOutputStream(destination);
        out.write(header);
        return new OutputStream() {
            final byte[] buffer=new byte[CHUNK];
            int used;
            long counter;
            boolean closed;
            private void emit() throws IOException {
                byte[] sealed=crypt(Cipher.ENCRYPT_MODE,counter++,used,buffer,used);
                out.writeInt(used);
                out.write(sealed);
                used=0;
            }
            @Override public void write(int b) throws IOException {
                buffer[used++]=(byte)b;
                if (used==CHUNK) emit();
            }
            @Override public void write(byte[] bytes,int start,int count) throws IOException {
                while (count>0) {
                    int n=Math.min(CHUNK-used,count);
                    System.arraycopy(bytes,start,buffer,used,n);
                    start+=n; used+=n; count-=n;
                    if (used==CHUNK) emit();
                }
            }
            @Override public void close() throws IOException {
                if (closed) return;
                closed=true;
                try {
                    if (used>0) emit();
                    emit(); // Authenticated end marker, including for an empty stream.
                } finally { Arrays.fill(buffer,(byte)0); out.close(); }
            }
        };
    }

    InputStream decrypt(InputStream source) throws IOException {
        DataInputStream in=new DataInputStream(new BufferedInputStream(source));
        byte[] header=new byte[HEADER];
        in.readFully(header);
        if (!hasMagic(new ByteArrayInputStream(header)) || header[MAGIC.length]!=VERSION)
            throw new IOException("Unknown protected backup format");
        bind(header);
        return new InputStream() {
            byte[] plain=new byte[0];
            int offset;
            long counter;
            boolean finished;
            private boolean availableChunk() throws IOException {
                if (finished) return false;
                if (offset<plain.length) return true;
                Arrays.fill(plain,(byte)0);
                int length=in.readInt();
                if (length<0 || length>CHUNK) throw new IOException("Invalid protected record size");
                byte[] sealed=new byte[length+16];
                in.readFully(sealed);
                plain=crypt(Cipher.DECRYPT_MODE,counter++,length,sealed,sealed.length);
                offset=0;
                if (length!=0) return true;
                if (in.read()!=-1) throw new IOException("Unexpected data after backup");
                finished=true;
                return false;
            }
            @Override public int read() throws IOException {
                return availableChunk() ? plain[offset++]&255 : -1;
            }
            @Override public int read(byte[] bytes,int start,int count) throws IOException {
                if (count==0) return 0;
                if (!availableChunk()) return -1;
                int n=Math.min(count,plain.length-offset);
                System.arraycopy(plain,offset,bytes,start,n);
                offset+=n;
                return n;
            }
            @Override public void close() throws IOException {
                Arrays.fill(plain,(byte)0);
                in.close();
                // Android JsonReader can interpret EOFException as ordinary end-of-input.
                // Require the authenticated terminator even if the JSON was already complete.
                if (!finished) throw new IOException("Missing authenticated end of backup");
            }
        };
    }

    @Override public void close() {
        if (password!=null) Arrays.fill(password,'\0');
        if (key!=null) Arrays.fill(key,(byte)0);
        password=null; key=null; boundHeader=null;
    }
}
