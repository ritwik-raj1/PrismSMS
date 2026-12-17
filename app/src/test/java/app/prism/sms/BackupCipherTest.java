package app.prism.sms;

import static org.junit.Assert.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.junit.Test;

/** Small fixed interoperability vector generated separately with .NET PBKDF2 and AesGcm. */
public class BackupCipherTest {
    private static final byte[] VECTOR=Base64.getDecoder().decode(
        "UFJJU01TTVMBAAECAwQFBgcICQoLDA0ODxAREhMUFRYXAAAALbiwQj25B6Y87YENxaAHwm2IdioEpT/AdM3sSSZGhkH2y2Ps5Fc5Q+NfadWizAfdHtr1SCOQRmsZDZbmclsAAAAA07VEew2+ubaYFT/JuUaSoA==");
    private static char[] password() { return "सुबह 📫 Café backup 27".toCharArray(); }
    private static byte[] read(byte[] file,BackupCipher key) throws IOException {
        try (InputStream in=key.decrypt(new ByteArrayInputStream(file))) {
            ByteArrayOutputStream out=new ByteArrayOutputStream();
            byte[] buffer=new byte[11];
            int n;
            while ((n=in.read(buffer))!=-1) out.write(buffer,0,n);
            return out.toByteArray();
        }
    }

    @Test public void interoperatesWithAnotherProviderAndRejectsModifiedRecords() throws Exception {
        char[] chars=password();
        try (BackupCipher key=new BackupCipher(chars)) {
            assertEquals("Prism SMS · ₹12 · नमस्ते 📬",new String(read(VECTOR,key),StandardCharsets.UTF_8));
            assertArrayEquals(new char[chars.length],chars);
            byte[] changed=VECTOR.clone();
            changed[42]^=1;
            assertThrows(IOException.class,()->read(changed,key));
            assertThrows(IOException.class,()->read(Arrays.copyOf(VECTOR,VECTOR.length-1),key));
            assertThrows(IOException.class,()->read(Arrays.copyOf(VECTOR,VECTOR.length-20),key));
            assertThrows(IOException.class,()->read(Arrays.copyOf(VECTOR,VECTOR.length+1),key));
        }
    }

    @Test public void repeatedFramesCannotReplaceLaterData() throws Exception {
        ByteArrayOutputStream encrypted=new ByteArrayOutputStream();
        try (BackupCipher key=new BackupCipher(password())) {
            try (OutputStream out=key.encrypt(encrypted)) { out.write(new byte[2*65536]); }
            byte[] file=encrypted.toByteArray();
            assertEquals(2*65536,read(file,key).length);
            int size=4+65536+16;
            System.arraycopy(file,33,file,33+size,size);
            assertThrows(IOException.class,()->read(file,key));
        }
    }
}
