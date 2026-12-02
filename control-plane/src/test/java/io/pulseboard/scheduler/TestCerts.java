package io.pulseboard.scheduler;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.Key;
import java.security.KeyStore;
import java.util.Base64;

/** Generates a throwaway self-signed cert (valid for localhost / 127.0.0.1) as PEM files via keytool. */
final class TestCerts {

    final Path cert;
    final Path key;

    private TestCerts(Path cert, Path key) { this.cert = cert; this.key = key; }

    static TestCerts generate() throws Exception {
        Path dir = Files.createTempDirectory("pulseboard-certs");
        Path ks = dir.resolve("ks.p12");
        Path cert = dir.resolve("cert.pem");
        String keytool = Path.of(System.getProperty("java.home"), "bin", "keytool").toString();
        run(keytool, "-genkeypair", "-alias", "t", "-keyalg", "RSA", "-keysize", "2048", "-dname", "CN=localhost",
                "-ext", "SAN=dns:localhost,ip:127.0.0.1", "-validity", "2", "-storetype", "PKCS12",
                "-keystore", ks.toString(), "-storepass", "changeit", "-keypass", "changeit");
        run(keytool, "-exportcert", "-rfc", "-alias", "t", "-keystore", ks.toString(), "-storepass", "changeit",
                "-file", cert.toString());
        KeyStore store = KeyStore.getInstance("PKCS12");
        try (var in = Files.newInputStream(ks)) { store.load(in, "changeit".toCharArray()); }
        Key k = store.getKey("t", "changeit".toCharArray());
        String pem = "-----BEGIN PRIVATE KEY-----\n"
                + Base64.getMimeEncoder(64, "\n".getBytes(StandardCharsets.UTF_8)).encodeToString(k.getEncoded())
                + "\n-----END PRIVATE KEY-----\n";
        Path key = dir.resolve("key.pem");
        Files.writeString(key, pem);
        return new TestCerts(cert, key);
    }

    private static void run(String... cmd) throws IOException, InterruptedException {
        Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
        String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        if (p.waitFor() != 0) throw new IllegalStateException("keytool failed: " + out);
    }
}
