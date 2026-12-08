import com.android.apksig.ApkSigner;
import com.android.apksig.ApkSignerParameters;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.security.KeyStore;

public final class Sign {
    public static void main(String[] args) throws Exception {
        // args: unsigned.apk signed.apk keystore pass alias
        File unsigned = new File(args[0]);
        File signed = new File(args[1]);
        String ksPath = args[2];
        String ksPass = args[3];
        String alias = args[4];

        KeyStore ks = KeyStore.getInstance("PKCS12");
        try (InputStream is = new FileInputStream(ksPath)) {
            ks.load(is, ksPass.toCharArray());
        }
        java.security.KeyStore.PrivateKeyEntry entry =
                (java.security.KeyStore.PrivateKeyEntry) ks.getEntry(alias,
                        new KeyStore.PasswordProtection(ksPass.toCharArray()));

        ApkSignerParameters params = new ApkSignerParameters.Builder()
                .setKey(entry.getPrivateKey())
                .setKeyCertificateChain(entry.getCertificateChain())
                .setV1SigningEnabled(true)
                .setV2SigningEnabled(true)
                .setV3SigningEnabled(true)
                .build();
        try (FileOutputStream out = new FileOutputStream(signed)) {
            ApkSigner signer = new ApkSigner(params);
            signer.sign(new FileInputStream(unsigned), out);
        }
    }
}
