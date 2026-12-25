// SPDX-License-Identifier: MIT
import com.android.org.conscrypt.HostRootStore;
import com.android.org.conscrypt.TrustManagerImpl;
import com.android.org.conscrypt.TrustedCertificateKeyStoreSpi;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.math.BigInteger;
import java.security.KeyStore;
import java.security.Principal;
import java.security.PublicKey;
import java.security.cert.CertificateEncodingException;
import java.security.cert.CertificateException;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509TrustManager;
import javax.security.auth.x500.X500Principal;

public class Main {
    static final String BEGIN = "-----BEGIN CERTIFICATE-----\n", END = "\n-----END CERTIFICATE-----\n";
    static final List<File> files = new ArrayList<>();

    public static void main(String[] args) throws Exception {
        try {
            bundles();
            lookup();
        } finally {
            for (File file : files) file.delete();
        }
        hostBundle();
    }

    static void bundles() throws Exception {
        String root = pem(Certs.ROOT), other = pem(Certs.OTHER_ROOT);
        String good = "# a comment\n" + root + "# another\n" + other;
        trust("good", file(good));
        trust("broken entries first", file(BEGIN + "!!!" + END + BEGIN + "MAA=" + END + BEGIN + END
                + BEGIN + Certs.OTHER_ROOT + "\n" + root + other));
        trust("the root's own entry broken", file(root.replace("MII", "M!II") + other));
        trust("twice the same", file(root + root));
        trust("without its end", file(BEGIN + Certs.ROOT));
        trust("no certificate", file("nothing here"));
        trust("empty", file(""));
        trust("a folder", new File("/"));
        File missing = new File("/nonexistent/roots.pem");
        trust("missing", missing);
        trust("missing, then good", missing, file(good));
        trust("without the root, then good", file(other), file(good));
        trust("empty, then good", file(""), file(good));
        try {
            store(missing).requireRoots();
            System.out.println("missing: no exception");
        } catch (IllegalStateException e) {
            System.out.println("the exception names the path: " + e.getMessage().contains(missing.getPath()));
        }
    }

    static void trust(String name, File... files) throws Exception {
        HostRootStore store = store(files);
        KeyStore keyStore = keyStore(store);
        TrustManagerImpl manager = new TrustManagerImpl(keyStore, null, store);
        String result;
        try {
            List<X509Certificate> verified = manager.checkServerTrusted(
                    new X509Certificate[] {certificate(Certs.SERVER), certificate(Certs.INTERMEDIATE)}, "RSA", "host.test");
            result = "accepted, up to the root " + verified.get(2).equals(certificate(Certs.ROOT));
        } catch (CertificateException e) {
            result = "rejected";
        }
        System.out.println(name + ": " + keyStore.size() + " roots, " + manager.getAcceptedIssuers().length + " issuers, "
                + result);
    }

    static void lookup() throws Exception {
        HostRootStore store = store(file(pem(Certs.ROOT) + pem(Certs.IMPOSTOR_ROOT) + pem(Certs.OTHER_ROOT)));
        X509Certificate root = certificate(Certs.ROOT);
        System.out.println("anchor: " + root.equals(store.getTrustAnchor(root))
                + ", of an intermediate: " + store.getTrustAnchor(certificate(Certs.INTERMEDIATE)));
        System.out.println("issuer: " + store.findAllIssuers(certificate(Certs.INTERMEDIATE)).equals(Collections.singleton(root))
                + ", of a leaf: " + store.findAllIssuers(certificate(Certs.SERVER)));
        HostRootStore impostor = store(file(pem(Certs.IMPOSTOR_ROOT)));
        System.out.println("same name, other key: anchor " + impostor.getTrustAnchor(root)
                + ", issuers " + impostor.findAllIssuers(certificate(Certs.INTERMEDIATE)));
        X509Certificate lying = new Lying(certificate(Certs.BY_IMPOSTOR), root);
        System.out.println("a certificate that lies: issuers " + store(file(pem(Certs.ROOT))).findAllIssuers(lying)
                + ", anchor " + store.getTrustAnchor(lying));
        KeyStore keyStore = keyStore(store);
        String alias = keyStore.getCertificateAlias(root);
        System.out.println("alias: " + alias.matches("system:0")
                + ", back: " + root.equals(keyStore.getCertificate(alias)) + ", date: " + (keyStore.getCreationDate(alias) != null)
                + ", same name: " + keyStore.getCertificateAlias(certificate(Certs.IMPOSTOR_ROOT))
                + ", unknown: " + keyStore.getCertificateAlias(certificate(Certs.SERVER)) + " " + keyStore.getCertificate("system:3")
                + " " + keyStore.isCertificateEntry("user:0"));
    }

    /** Says that every key has signed it, and that it is another certificate. */
    static final class Lying extends X509Certificate {
        final X509Certificate real, claimed;

        Lying(X509Certificate real, X509Certificate claimed) {
            this.real = real;
            this.claimed = claimed;
        }

        @Override public byte[] getEncoded() throws CertificateEncodingException { return real.getEncoded(); }
        @Override public void verify(PublicKey key) {}
        @Override public void verify(PublicKey key, String provider) {}
        @Override public PublicKey getPublicKey() { return claimed.getPublicKey(); }
        @Override public Principal getIssuerDN() { return claimed.getIssuerDN(); }
        @Override public Principal getSubjectDN() { return claimed.getSubjectDN(); }
        @Override public X500Principal getIssuerX500Principal() { return claimed.getIssuerX500Principal(); }
        @Override public X500Principal getSubjectX500Principal() { return claimed.getSubjectX500Principal(); }
        @Override public String toString() { return "lying"; }
        @Override public void checkValidity() {}
        @Override public void checkValidity(Date date) {}
        @Override public int getVersion() { return 3; }
        @Override public BigInteger getSerialNumber() { return real.getSerialNumber(); }
        @Override public Date getNotBefore() { return real.getNotBefore(); }
        @Override public Date getNotAfter() { return real.getNotAfter(); }
        @Override public byte[] getTBSCertificate() throws CertificateEncodingException { return real.getTBSCertificate(); }
        @Override public byte[] getSignature() { return real.getSignature(); }
        @Override public String getSigAlgName() { return real.getSigAlgName(); }
        @Override public String getSigAlgOID() { return real.getSigAlgOID(); }
        @Override public byte[] getSigAlgParams() { return real.getSigAlgParams(); }
        @Override public boolean[] getIssuerUniqueID() { return null; }
        @Override public boolean[] getSubjectUniqueID() { return null; }
        @Override public boolean[] getKeyUsage() { return null; }
        @Override public int getBasicConstraints() { return 9; }
        @Override public boolean hasUnsupportedCriticalExtension() { return false; }
        @Override public Set<String> getCriticalExtensionOIDs() { return null; }
        @Override public Set<String> getNonCriticalExtensionOIDs() { return null; }
        @Override public byte[] getExtensionValue(String oid) { return null; }
    }

    static void hostBundle() throws Exception {
        KeyStore keyStore = KeyStore.getInstance("AndroidCAStore");
        keyStore.load(null, null);
        Set<X509Certificate> roots = new HashSet<>();
        for (String alias : Collections.list(keyStore.aliases())) roots.add((X509Certificate) keyStore.getCertificate(alias));
        System.out.println("the host has roots: " + !roots.isEmpty());
        for (KeyStore trusted : new KeyStore[] {null, keyStore}) {
            TrustManagerFactory factory = TrustManagerFactory.getInstance("PKIX");
            factory.init(trusted);
            X509TrustManager manager = (X509TrustManager) factory.getTrustManagers()[0];
            System.out.println("they are the accepted issuers: "
                    + roots.equals(new HashSet<>(Arrays.asList(manager.getAcceptedIssuers()))));
            manager.checkServerTrusted(new X509Certificate[] {roots.iterator().next()}, "RSA");
            System.out.println("one of them is trusted");
        }
    }

    static HostRootStore store(File... files) {
        String[] paths = new String[files.length];
        for (int i = 0; i < paths.length; i++) paths[i] = files[i].getPath();
        return new HostRootStore(paths);
    }

    static KeyStore keyStore(HostRootStore store) throws Exception {
        KeyStore keyStore = new KeyStore(new TrustedCertificateKeyStoreSpi(store), null, "AndroidCAStore") {};
        keyStore.load(null, null);
        return keyStore;
    }

    static File file(String text) throws Exception {
        File file = File.createTempFile("roots", ".pem");
        files.add(file);
        try (FileOutputStream out = new FileOutputStream(file)) {
            out.write(text.getBytes("US-ASCII"));
        }
        return file;
    }

    static String pem(String certificate) {
        return BEGIN + certificate.replaceAll("(.{64})", "$1\n") + END;
    }

    static X509Certificate certificate(String base64) throws CertificateException {
        return (X509Certificate) CertificateFactory.getInstance("X.509").generateCertificate(
                new ByteArrayInputStream(Base64.getDecoder().decode(base64)));
    }
}
