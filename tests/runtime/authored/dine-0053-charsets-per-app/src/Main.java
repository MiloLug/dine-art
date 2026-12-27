// SPDX-License-Identifier: MIT
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.lang.ref.CleanupDomain;
import java.lang.ref.WeakReference;
import java.math.BigInteger;
import java.net.URL;
import java.net.URLConnection;
import java.net.URLStreamHandler;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.Charset;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CharsetEncoder;
import java.nio.charset.CoderResult;
import java.nio.charset.StandardCharsets;
import java.nio.charset.UnsupportedCharsetException;
import java.nio.charset.spi.CharsetProvider;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.Signature;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.Date;
import java.util.Enumeration;
import java.util.Iterator;
import java.util.List;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import sun.security.pkcs.ContentInfo;
import sun.security.pkcs.PKCS7;
import sun.security.pkcs.SignerInfo;
import sun.security.x509.AlgorithmId;
import sun.security.x509.CertificateAlgorithmId;
import sun.security.x509.CertificateSerialNumber;
import sun.security.x509.CertificateValidity;
import sun.security.x509.CertificateVersion;
import sun.security.x509.CertificateX509Key;
import sun.security.x509.X500Name;
import sun.security.x509.X509CertImpl;
import sun.security.x509.X509CertInfo;

public class Main extends TwoRuns {
    static volatile String was = "text", is = "TEXT"; // what the own charsets read instead

    public static void main(String[] args) throws Exception {
        begin("charsets", app -> {});
        names();
        text();
        noApp();
        jar();
        if (CleanupDomain.ONE_PROCESS)
            letGo();
        end();
    }

    /** UTF-8, but for one word. */
    static class Own extends Charset {
        Own(String name, String... aliases) {
            super(name, aliases);
        }

        @Override public boolean contains(Charset other) {
            return true;
        }

        @Override public CharsetEncoder newEncoder() {
            return StandardCharsets.UTF_8.newEncoder();
        }

        @Override public CharsetDecoder newDecoder() {
            return new CharsetDecoder(this, 1, 1) {
                @Override protected CoderResult decodeLoop(ByteBuffer in, CharBuffer out) {
                    byte[] bytes = new byte[in.remaining()];
                    in.get(bytes);
                    out.put(StandardCharsets.UTF_8.decode(ByteBuffer.wrap(bytes)).toString().replace(was, is));
                    return CoderResult.UNDERFLOW;
                }
            };
        }
    }

    /** Gives a new charset at each call. */
    public static class Gives extends CharsetProvider {
        @Override public Iterator<Charset> charsets() {
            return Collections.emptyIterator();
        }

        @Override public Charset charsetForName(String name) {
            switch (name) {
                case "X-OWN":
                case "X-ALIAS":
                    return new Own("X-OWN", "X-ALIAS", "UTF-8", "UTF8", "ISO-8859-1", "latin1");
                case "X-UTF-8": // one that calls itself UTF-8
                    return new Own("UTF-8", "UTF8");
                default:
                    return name.toUpperCase().startsWith("UTF") ? new Own(name) : null;
            }
        }
    }

    /** A class path with the provider, for the calling thread. */
    static ClassLoader brings() throws Exception {
        URL list = new URL("x", "", 0, "/", new URLStreamHandler() {
            @Override protected URLConnection openConnection(URL url) {
                return new URLConnection(url) {
                    @Override public void connect() {}

                    @Override public InputStream getInputStream() {
                        return new ByteArrayInputStream(Gives.class.getName().getBytes(StandardCharsets.UTF_8));
                    }
                };
            }
        });
        ClassLoader loader = new ClassLoader(Main.class.getClassLoader()) {
            @Override public Enumeration<URL> getResources(String name) {
                return Collections.enumeration(name.equals("META-INF/services/" + CharsetProvider.class.getName())
                        ? Collections.singletonList(list) : Collections.<URL>emptyList());
            }
        };
        Thread.currentThread().setContextClassLoader(loader);
        return loader;
    }

    static final String[] PLATFORMS = {"UTF-8", "UTF8", "utf8", "ISO-8859-1", "latin1"};

    static void askAll() throws Exception {
        brings();
        for (String name : new String[] {"X-OWN", "X-ALIAS", "X-UTF-8"})
            Charset.forName(name);
    }

    static String kind(String name) {
        try {
            Charset found = Charset.forName(name);
            return (found instanceof Own ? found == Charset.forName(name) ? "own " : "another own each time " : "the platform's ")
                    + (Charset.isSupported(name) ? "" : "NOT SUPPORTED ") + found.name();
        } catch (UnsupportedCharsetException e) {
            return "none" + (Charset.isSupported(name) ? " BUT SUPPORTED" : "");
        }
    }

    static void names() throws Exception {
        for (String name : new String[] {"X-OWN", "X-ALIAS", "X-UTF-8"})
            row(name, () -> kind(name), Main::askAll, () -> {});
        for (String name : PLATFORMS)
            row(name, () -> kind(name), Main::askAll, () -> {});
    }

    static void text() throws Exception {
        byte[] bytes = "text".getBytes(StandardCharsets.UTF_8);
        row("a text", () -> new String(bytes, "UTF-8") + " " + new String(bytes, "UTF8") + " " + new String(bytes, "latin1"),
                Main::askAll, () -> {});
        System.out.println("read as X-OWN by a: " + on(a, () -> new String(bytes, "X-OWN")));
    }

    static void noApp() throws Exception {
        twoNew();
        System.out.println("a thread of no app that brings its own finds " + on(null, () -> {
            brings();
            return new String("text".getBytes(StandardCharsets.UTF_8), "X-ALIAS") + ", " + kind("UTF8");
        }) + "; the next one " + on(null, () -> kind("X-ALIAS")) + ", b " + on(b, () -> kind("X-ALIAS")));
    }

    static byte[] ascii(String text) {
        return text.getBytes(StandardCharsets.US_ASCII);
    }

    static String hash(byte[] bytes) throws Exception {
        return Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-256").digest(bytes));
    }

    static String section(byte[] data) throws Exception {
        return "Name: data\r\nSHA-256-Digest: " + hash(data) + "\r\n\r\n";
    }

    static byte[] manifest(byte[] data) throws Exception {
        return ascii("Manifest-Version: 1.0\r\n\r\n" + section(data));
    }

    static File file(byte[] signatures, byte[] block, byte[] data) throws Exception {
        File file = File.createTempFile("charsets", ".jar");
        file.deleteOnExit();
        try (ZipOutputStream zip = new ZipOutputStream(new FileOutputStream(file))) {
            String[] names = {"META-INF/MANIFEST.MF", "META-INF/A.SF", "META-INF/A.EC", "data"};
            byte[][] entries = {manifest(data), signatures, block, data};
            for (int i = 0; i < names.length; i++) {
                zip.putNextEntry(new ZipEntry(names[i]));
                zip.write(entries[i]);
            }
        }
        return file;
    }

    static String signers(File file) throws Exception {
        try (JarFile jar = new JarFile(file)) {
            JarEntry entry = jar.getJarEntry("data");
            try (InputStream in = jar.getInputStream(entry)) {
                while (in.read() >= 0) {}
            }
            return (entry.getCodeSigners() == null ? 0 : entry.getCodeSigners().length) + " signers";
        } catch (SecurityException e) {
            return "refused";
        }
    }

    /** The signature file of a jar with other data; the signature over it is genuine. */
    static void jar() throws Exception {
        KeyPairGenerator keys = KeyPairGenerator.getInstance("EC");
        keys.initialize(256);
        KeyPair signer = keys.generateKeyPair();
        X500Name name = new X500Name("CN=signer");
        X509CertInfo info = new X509CertInfo();
        info.set(X509CertInfo.VERSION, new CertificateVersion(CertificateVersion.V3));
        info.set(X509CertInfo.SERIAL_NUMBER, new CertificateSerialNumber(1));
        info.set(X509CertInfo.ALGORITHM_ID, new CertificateAlgorithmId(AlgorithmId.get("SHA256withECDSA")));
        info.set(X509CertInfo.SUBJECT, name);
        info.set(X509CertInfo.ISSUER, name);
        info.set(X509CertInfo.KEY, new CertificateX509Key(signer.getPublic()));
        info.set(X509CertInfo.VALIDITY, new CertificateValidity(new Date(0), new Date(4_000_000_000_000L)));
        X509CertImpl certificate = new X509CertImpl(info);
        certificate.sign(signer.getPrivate(), "SHA256withECDSA");

        byte[] data = ascii("signed"), other = ascii("changed");
        byte[] signatures = ascii("Signature-Version: 1.0\r\nSHA-256-Digest-Manifest: " + hash(manifest(data)) + "\r\n\r\n"
                + "Name: data\r\nSHA-256-Digest: " + hash(ascii(section(data))) + "\r\n\r\n");
        Signature signature = Signature.getInstance("SHA256withECDSA");
        signature.initSign(signer.getPrivate());
        signature.update(signatures);
        AlgorithmId digest = new AlgorithmId(AlgorithmId.SHA256_oid);
        ByteArrayOutputStream block = new ByteArrayOutputStream();
        new PKCS7(new AlgorithmId[] {digest}, new ContentInfo(ContentInfo.DATA_OID, null), new X509Certificate[] {certificate},
                new SignerInfo[] {new SignerInfo(name, BigInteger.ONE, digest, new AlgorithmId(AlgorithmId.EC_oid), signature.sign())})
                .encodeSignedData(block);
        File real = file(signatures, block.toByteArray(), data), changed = file(signatures, block.toByteArray(), other);

        was = hash(manifest(data));
        is = hash(manifest(other));
        row("a jar and the same one changed", () -> signers(real) + " " + signers(changed), Main::askAll, () -> {});
    }

    static void letGo() throws Exception {
        List<WeakReference<?>> left = ended();
        System.out.println("an ended run is let go: " + await(30, () -> {
            Runtime.getRuntime().gc();
            Thread.sleep(20);
            left.removeIf(each -> each.get() == null);
            return left.isEmpty();
        }));
    }

    static List<WeakReference<?>> ended() throws Exception {
        Run run = new Run("a");
        List<WeakReference<?>> refs = new ArrayList<>();
        call(run, () -> {
            refs.add(new WeakReference<>(brings()));
            refs.add(new WeakReference<>(Charset.forName("X-OWN")));
            refs.add(new WeakReference<>(run.domain));
        });
        run.finish();
        return refs;
    }
}
