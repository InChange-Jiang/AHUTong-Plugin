import java.io.ByteArrayOutputStream;
import java.io.FileInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.security.MessageDigest;
import java.security.PublicKey;
import java.security.Signature;
import java.security.cert.X509Certificate;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/** Independent verifier for a packed .ahup (mirrors the host algorithm). */
public final class AhupCheck {

    public static void main(String[] args) throws Exception {
        Map<String, byte[]> e = new HashMap<>();
        try (ZipInputStream zip = new ZipInputStream(new FileInputStream(args[0]))) {
            ZipEntry z;
            while ((z = zip.getNextEntry()) != null) {
                if (!z.isDirectory()) e.put(z.getName(), readAll(zip));
            }
        }
        String manifest = new String(e.get("manifest.json"), StandardCharsets.UTF_8);
        byte[] apk = e.get("plugin.apk");
        byte[] icon = e.get("icon.png");
        if (apk == null || icon == null) throw new IllegalStateException("missing payload");

        String id = str(manifest, "id");
        String version = str(manifest, "version");
        String entry = str(manifest, "entryClass");
        String certB64 = str(manifest, "signerCert");
        String fpHex = str(manifest, "signerFingerprint");
        String signatureB64 = str(manifest, "signature");

        ByteArrayOutputStream payload = new ByteArrayOutputStream();
        payload.write(apk);
        payload.write(icon);
        payload.write((id + "\n" + version + "\n" + entry).getBytes(StandardCharsets.UTF_8));
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(payload.toByteArray());

        X509Certificate cert = (X509Certificate) java.security.cert.CertificateFactory
                .getInstance("X.509")
                .generateCertificate(new java.io.ByteArrayInputStream(Base64.getDecoder().decode(certB64)));
        String actualFp = hex(MessageDigest.getInstance("SHA-256").digest(cert.getEncoded()));

        PublicKey pub = cert.getPublicKey();
        Signature sig = Signature.getInstance("SHA256withRSA");
        sig.initVerify(pub);
        sig.update(digest);
        boolean ok = sig.verify(Base64.getDecoder().decode(signatureB64));

        System.out.println("id/version/entry = " + id + " / " + version + " / " + entry);
        System.out.println("fingerprint match = " + fpHex.equalsIgnoreCase(actualFp));
        System.out.println("signature valid   = " + ok);
        System.out.println("cert subject      = " + cert.getSubjectX500Principal().getName());
        System.out.println("RESULT            = " + ((fpHex.equalsIgnoreCase(actualFp) && ok) ? "PASS" : "FAIL"));
    }

    private static byte[] readAll(java.io.InputStream in) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        return out.toByteArray();
    }

    private static String str(String json, String name) {
        int i = json.indexOf("\"" + name + "\"");
        if (i < 0) throw new IllegalArgumentException("missing " + name);
        int colon = json.indexOf(':', i);
        int s = json.indexOf('"', colon + 1);
        int en = json.indexOf('"', s + 1);
        return json.substring(s + 1, en);
    }

    private static String hex(byte[] b) {
        StringBuilder sb = new StringBuilder(b.length * 2);
        for (byte x : b) sb.append(String.format("%02x", x));
        return sb.toString();
    }
}
