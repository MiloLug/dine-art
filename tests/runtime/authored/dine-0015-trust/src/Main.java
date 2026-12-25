// SPDX-License-Identifier: MIT
import android.system.Os;

import com.android.org.conscrypt.SecTrustManager;
import com.android.org.conscrypt.TrustManagerImpl;

import libcore.net.NetworkSecurityPolicy;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.security.Key;
import java.security.KeyStore;
import java.security.KeyStoreException;
import java.security.KeyStoreSpi;
import java.security.NoSuchAlgorithmException;
import java.security.Provider;
import java.security.Security;
import java.security.cert.Certificate;
import java.security.cert.CertificateException;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.Date;
import java.util.Enumeration;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.net.ssl.HandshakeCompletedListener;
import javax.net.ssl.ManagerFactoryParameters;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.SSLEngineResult;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSession;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509ExtendedTrustManager;

public class Main {
    static final boolean DARWIN = Os.uname().sysname.equals("Darwin");
    static final String HTTPS = "HTTPS";
    static final String TYPE = "ECDHE_ECDSA";

    static X509Certificate[] good;

    public static void main(String[] args) throws Exception {
        good = chain(Certs.SERVER, Certs.INTERMEDIATE);
        factory();
        appKeyStore();
        platformTrust();
        foreignAndroidCAStore();
        androidCAStore();
        secTrustArguments();
        secTrustHosts();
        secTrustResults();
        transparency();
        System.out.println("done");
    }

    static void factory() throws Exception {
        for (String name : new String[] {"PKIX", "X509"}) {
            TrustManagerFactory factory = TrustManagerFactory.getInstance(name);
            try {
                factory.getTrustManagers();
                System.out.println(name + " before init: trust managers");
            } catch (IllegalStateException e) {
                System.out.println(name + " before init: illegal state");
            }
            try {
                factory.init(new ManagerFactoryParameters() {});
                System.out.println(name + " with parameters: taken");
            } catch (java.security.InvalidAlgorithmParameterException e) {
                System.out.println(name + " with parameters: invalid parameter");
            }
            factory.init((KeyStore) null);
            TrustManager first = factory.getTrustManagers()[0], second = factory.getTrustManagers()[0];
            Class<?> platform = DARWIN ? SecTrustManager.class : TrustManagerImpl.class;
            System.out.println(name + " gives the platform's: " + (first.getClass() == platform)
                    + ", one of its own each time: " + (first != second));
            factory.init(keyStore(Certs.ROOT));
            System.out.println(name + " over a KeyStore: " + factory.getTrustManagers()[0].getClass().getSimpleName());
        }
    }

    static void appKeyStore() throws Exception {
        TrustManagerImpl trusting = trusting(Certs.ROOT);
        List<X509Certificate> verified = trusting.checkServerTrusted(good, TYPE, "host.test");
        System.out.println("app's store, good chain: up to the root "
                + verified.equals(Arrays.asList(chain(Certs.SERVER, Certs.INTERMEDIATE, Certs.ROOT))));
        System.out.println("two arguments: " + result(() -> trusting.checkServerTrusted(good, TYPE)));
        System.out.println("client: "
                + result(() -> trusting.checkClientTrusted(chain(Certs.CLIENT, Certs.INTERMEDIATE), "EC")));
        System.out.println("client as a server: " + bad(Certs.CLIENT, Certs.INTERMEDIATE));
        System.out.println("no intermediate: " + bad(Certs.SERVER));
        System.out.println("expired: " + bad(Certs.EXPIRED, Certs.INTERMEDIATE));
        System.out.println("self-signed: " + bad(Certs.SELF_SIGNED));
        System.out.println("other root: " + bad(Certs.BY_OTHER, Certs.OTHER_ROOT));
        System.out.println("root with the trusted one's name: " + bad(Certs.BY_IMPOSTOR, Certs.IMPOSTOR_ROOT));
        System.out.println("signed by a leaf: " + bad(Certs.BY_LEAF, Certs.SERVER, Certs.INTERMEDIATE));
        System.out.println("empty KeyStore: " + result(() -> trusting().checkServerTrusted(good, TYPE)));
        arguments(trusting);
        for (String host : new String[] {"host.test", "wrong.test"}) {
            System.out.println("identification of " + host + ": "
                    + result(() -> trusting.checkServerTrusted(good, TYPE, new Engine(session(host), HTTPS))));
        }
        System.out.println("identification of no host accepted: "
                + result(() -> trusting.checkServerTrusted(good, TYPE, new Engine(session(null), HTTPS))).equals("accepted"));
    }

    static String bad(String... certificates) {
        // A new trust manager each time: it keeps the intermediates it has seen.
        return result(() -> trusting(Certs.ROOT).checkServerTrusted(chain(certificates), TYPE));
    }

    static void arguments(X509ExtendedTrustManager manager) {
        System.out.println("  null chain: " + result(() -> manager.checkServerTrusted(null, TYPE)));
        System.out.println("  empty chain: " + result(() -> manager.checkServerTrusted(new X509Certificate[0], TYPE)));
        System.out.println("  null type: " + result(() -> manager.checkServerTrusted(good, null)));
        System.out.println("  empty type: " + result(() -> manager.checkServerTrusted(good, "")));
        System.out.println("  empty client chain: "
                + result(() -> manager.checkClientTrusted(new X509Certificate[0], TYPE)));
        // Whatever the exception: TrustManagerImpl's isn't one that the API names.
        System.out.println("  null certificate accepted: "
                + result(() -> manager.checkServerTrusted(new X509Certificate[] {null}, TYPE)).equals("accepted"));
    }

    static void platformTrust() throws Exception {
        X509ExtendedTrustManager platform = platform();
        System.out.println("platform, chain of a foreign root: " + result(() -> platform.checkServerTrusted(good, TYPE)));
        System.out.println("with the root: " + result(() -> platform.checkServerTrusted(
                chain(Certs.SERVER, Certs.INTERMEDIATE, Certs.ROOT), TYPE)));
        System.out.println("the root alone: " + result(() -> platform.checkServerTrusted(chain(Certs.ROOT), TYPE)));
        System.out.println("client: "
                + result(() -> platform.checkClientTrusted(chain(Certs.CLIENT, Certs.INTERMEDIATE), "EC")));
        arguments(platform);
        X509Certificate[] issuers = platform.getAcceptedIssuers();
        System.out.println("accepted issuers: " + (DARWIN ? issuers.length == 0 : !Arrays.asList(issuers).contains(null)));
    }

    // An app's KeyStore that calls itself the platform's, and lists a root of the app.

    static void foreignAndroidCAStore() throws Exception {
        Provider provider = new Provider("Foreign", 1, "") {
            { put("KeyStore.AndroidCAStore", ForeignStore.class.getName()); }
        };
        KeyStore foreign = KeyStore.getInstance("AndroidCAStore", provider);
        foreign.load(null, null);
        TrustManagerFactory factory = TrustManagerFactory.getInstance("PKIX");
        factory.init(foreign);
        X509ExtendedTrustManager manager = (X509ExtendedTrustManager) factory.getTrustManagers()[0];
        System.out.println("app's own AndroidCAStore: " + result(() -> manager.checkServerTrusted(good, TYPE)));
        Security.insertProviderAt(provider, 1);
        try {
            X509ExtendedTrustManager platform = platform();
            System.out.println("platform beside it: " + result(() -> platform.checkServerTrusted(good, TYPE))
                    + ", its root is an accepted issuer: "
                    + Arrays.asList(platform.getAcceptedIssuers()).contains(chain(Certs.ROOT)[0]));
        } finally {
            Security.removeProvider("Foreign");
        }
    }

    public static final class ForeignStore extends KeyStoreSpi {
        @Override public Key engineGetKey(String alias, char[] password) { return null; }
        @Override public Certificate[] engineGetCertificateChain(String alias) { return null; }
        @Override public Certificate engineGetCertificate(String alias) {
            try {
                return chain(Certs.ROOT)[0];
            } catch (CertificateException e) {
                throw new AssertionError(e);
            }
        }
        @Override public Date engineGetCreationDate(String alias) { return null; }
        @Override public void engineSetKeyEntry(String alias, Key key, char[] password, Certificate[] chain) {}
        @Override public void engineSetKeyEntry(String alias, byte[] key, Certificate[] chain) {}
        @Override public void engineSetCertificateEntry(String alias, Certificate certificate) {}
        @Override public void engineDeleteEntry(String alias) {}
        @Override public Enumeration<String> engineAliases() {
            return Collections.enumeration(Collections.singleton("system:0"));
        }
        @Override public boolean engineContainsAlias(String alias) { return true; }
        @Override public int engineSize() { return 1; }
        @Override public boolean engineIsKeyEntry(String alias) { return false; }
        @Override public boolean engineIsCertificateEntry(String alias) { return true; }
        @Override public String engineGetCertificateAlias(Certificate certificate) { return "system:0"; }
        @Override public void engineStore(OutputStream stream, char[] password) {}
        @Override public void engineLoad(InputStream stream, char[] password) {}
    }

    static void androidCAStore() throws Exception {
        boolean asDocumented;
        try {
            KeyStore store = KeyStore.getInstance("AndroidCAStore");
            store.load(null, null);
            asDocumented = !DARWIN && !store.containsAlias("system:00000000.0") && refusesChanges(store);
            for (String alias : Collections.list(store.aliases())) {
                asDocumented &= alias.startsWith("system:") && store.isCertificateEntry(alias) && !store.isKeyEntry(alias)
                        && store.getCertificate(alias) != null;
            }
        } catch (KeyStoreException e) {
            asDocumented = DARWIN && e.getCause() instanceof NoSuchAlgorithmException;
        }
        System.out.println("AndroidCAStore as documented: " + asDocumented);
    }

    static boolean refusesChanges(KeyStore store) throws Exception {
        try {
            store.setCertificateEntry("system:0", chain(Certs.ROOT)[0]);
            return false;
        } catch (UnsupportedOperationException expected) {
        }
        try {
            store.deleteEntry("system:0");
            return false;
        } catch (UnsupportedOperationException expected) {
        }
        try {
            store.store(new ByteArrayOutputStream(), null);
            return false;
        } catch (UnsupportedOperationException expected) {
            return true;
        }
    }

    // iOS's trust manager. Linux has no native method for it, and asking for one is an evaluation that failed.

    static void secTrustArguments() throws Exception {
        SecTrustManager manager = new SecTrustManager();
        arguments(manager);
        System.out.println("  a null further on: " + evaluated(() -> manager.checkServerTrusted(
                new X509Certificate[] {good[0], null}, TYPE)));
        System.out.println("two arguments: " + evaluated(() -> manager.checkServerTrusted(good, TYPE)));
        System.out.println("client: " + evaluated(() -> manager.checkClientTrusted(good, TYPE)));
        System.out.println("OCSP and SCT data: "
                + evaluated(() -> manager.checkServerTrusted(good, null, null, TYPE, "host.test")));
        System.out.println("issuers: " + manager.getAcceptedIssuers().length);
        System.out.println("null engine: " + evaluated(() -> manager.checkServerTrusted(good, TYPE, (SSLEngine) null)));
        System.out.println("null engine, client: "
                + evaluated(() -> manager.checkClientTrusted(good, TYPE, (SSLEngine) null)));
        System.out.println("null socket: " + evaluated(() -> manager.checkServerTrusted(good, TYPE, (Socket) null)));
        System.out.println("plain socket: " + evaluated(() -> manager.checkServerTrusted(good, TYPE, new Socket())));
        SSLContext context = SSLContext.getInstance("TLS");
        context.init(null, null, null);
        Socket idle = context.getSocketFactory().createSocket();
        System.out.println("socket outside a handshake: " + evaluated(() -> manager.checkServerTrusted(good, TYPE, idle)));
        System.out.println("engine outside a handshake: "
                + evaluated(() -> manager.checkServerTrusted(good, TYPE, context.createSSLEngine("host.test", 443))));
        System.out.println("engine outside a handshake, client: "
                + evaluated(() -> manager.checkClientTrusted(good, TYPE, context.createSSLEngine("host.test", 443))));
    }

    static void secTrustHosts() throws Exception {
        SecTrustManager manager = new SecTrustManager();
        for (String host : new String[] {"host.test", null, "", ".", "...", "host.test\0", "\0", "\ud800host.test",
                "b\u00fccher.test", "127.0.0.1"}) {
            System.out.println("host " + (host != null ? "'" + words(host) + "'" : null)
                    + ": argument " + evaluated(() -> manager.checkServerTrusted(good, TYPE, host))
                    + "; engine " + evaluated(() -> manager.checkServerTrusted(good, TYPE, new Engine(session(host), null)))
                    + "; engine HTTPS "
                    + evaluated(() -> manager.checkServerTrusted(good, TYPE, new Engine(session(host), HTTPS)))
                    + "; socket " + evaluated(() -> manager.checkServerTrusted(good, TYPE, new Wire(session(host), null)))
                    + "; socket https "
                    + evaluated(() -> manager.checkServerTrusted(good, TYPE, new Wire(session(host), "https")))
                    + "; client " + evaluated(() -> manager.checkClientTrusted(good, TYPE, new Engine(session(host), null)))
                    + "; client HTTPS "
                    + evaluated(() -> manager.checkClientTrusted(good, TYPE, new Wire(session(host), HTTPS))));
        }
        System.out.println("name of a refused ECH, bad: " + evaluated(() -> manager.checkServerTrusted(good, TYPE,
                new Engine(session("host.test", "."), HTTPS)))
                + "; nobody asks: " + evaluated(() -> manager.checkServerTrusted(good, TYPE,
                new Engine(session("host.test", "."), null))));
        System.out.println("name of a refused ECH, host bad: " + evaluated(() -> manager.checkServerTrusted(good, TYPE,
                new Engine(session(".", "public.test"), HTTPS))));
        System.out.println("no refused ECH: " + evaluated(() -> manager.checkServerTrusted(good, TYPE,
                new Engine(session(".", null), HTTPS))));
    }

    static String words(String text) {
        StringBuilder words = new StringBuilder();
        for (char c : text.toCharArray()) words.append(c >= ' ' && c < 127 ? "" + c : "<" + Integer.toHexString(c) + ">");
        return words.toString();
    }

    // What SecTrust answers after a success, handed to the conversion alone.

    static void secTrustResults() throws Exception {
        Method verifiedChain = SecTrustManager.class.getDeclaredMethod("verifiedChain", byte[][].class, byte[].class);
        verifiedChain.setAccessible(true);
        byte[] leaf = good[0].getEncoded(), issuer = good[1].getEncoded();
        byte[][][] answers = {{leaf, issuer}, null, {}, {null}, {issuer, leaf}, {leaf, null}, {leaf, {0x30, 0}}};
        for (byte[][] answer : answers) {
            System.out.println("answer: " + result(() -> {
                List<?> verified;
                try {
                    verified = (List<?>) verifiedChain.invoke(null, answer, leaf);
                } catch (InvocationTargetException e) {
                    throw (Exception) e.getCause();
                }
                if (!verified.equals(Arrays.asList(good))) throw new AssertionError(verified);
            }));
        }
    }

    static void transparency() throws Exception {
        TrustManagerImpl app = trusting(Certs.ROOT);
        SecTrustManager sec = new SecTrustManager();
        NetworkSecurityPolicy before = NetworkSecurityPolicy.getInstance();
        NetworkSecurityPolicy.setInstance(new NetworkSecurityPolicy() {
            @Override public boolean isCleartextTrafficPermitted() { return true; }
            @Override public boolean isCleartextTrafficPermitted(String host) { return true; }
            @Override public boolean isCertificateTransparencyVerificationRequired(String host) {
                return "host.test".equals(host);
            }
        });
        try {
            TrustManagerImpl later = trusting(Certs.ROOT);
            System.out.println("transparency demanded, app's store: "
                    + result(() -> later.checkServerTrusted(good, TYPE, "host.test"))
                    + "; for another host: " + result(() -> later.checkServerTrusted(good, TYPE, "other.test"))
                    + "; client: " + result(() -> later.checkClientTrusted(chain(Certs.CLIENT, Certs.INTERMEDIATE), "EC")));
            System.out.println("SecTrust, HTTPS: "
                    + evaluated(() -> sec.checkServerTrusted(good, TYPE, new Engine(session("host.test"), HTTPS)))
                    + "; for another host: "
                    + evaluated(() -> sec.checkServerTrusted(good, TYPE, new Engine(session("other.test"), HTTPS)))
                    + "; after a refused ECH: " + evaluated(() -> sec.checkServerTrusted(good, TYPE,
                            new Engine(session("host.test", "public.test"), HTTPS)))
                    + "; to another host: " + evaluated(() -> sec.checkServerTrusted(good, TYPE,
                            new Engine(session("other.test", "host.test"), HTTPS)))
                    + "; client: "
                    + evaluated(() -> sec.checkClientTrusted(good, TYPE, new Engine(session("host.test"), HTTPS))));
            System.out.println("SecTrust: " + evaluated(() -> sec.checkServerTrusted(good, TYPE, "host.test"))
                    + "; for another host: " + evaluated(() -> sec.checkServerTrusted(good, TYPE, "other.test"))
                    + "; engine: "
                    + evaluated(() -> sec.checkServerTrusted(good, TYPE, new Engine(session("host.test"), null)))
                    + "; client: "
                    + evaluated(() -> sec.checkClientTrusted(good, TYPE, new Engine(session("host.test"), null))));
        } finally {
            NetworkSecurityPolicy.setInstance(before);
        }
        System.out.println("demanded no more: " + evaluated(() -> sec.checkServerTrusted(good, TYPE, "host.test")));
    }

    // helpers

    interface Check {
        void run() throws Exception;
    }

    static String result(Check check) {
        try {
            check.run();
            return "accepted";
        } catch (CertificateException e) {
            return "rejected";
        } catch (IllegalArgumentException e) {
            return "illegal argument";
        } catch (Throwable e) {
            return "failed with " + e.getClass().getName();
        }
    }

    static final Pattern EVALUATED = Pattern.compile(
            "(?:SecTrust rejected the chain|The certificate chain could not be checked)( for host [^:]*)?(?::.*)?",
            Pattern.DOTALL);

    /** Tells a rejection by the evaluation, and the host that it was asked about, from one before it. */
    static String evaluated(Check check) {
        try {
            check.run();
            return "accepted";
        } catch (CertificateException e) {
            Matcher message = EVALUATED.matcher(e.getMessage());
            if (!message.matches() || !(e.getCause() == null || e.getCause() instanceof UnsatisfiedLinkError)) {
                return "refused";
            }
            String host = message.group(1);
            return "evaluated" + (host != null ? words(host) : "");
        } catch (Throwable e) {
            return "failed with " + e.getClass().getName();
        }
    }

    static X509ExtendedTrustManager platform() throws Exception {
        TrustManagerFactory factory = TrustManagerFactory.getInstance("PKIX");
        factory.init((KeyStore) null);
        return (X509ExtendedTrustManager) factory.getTrustManagers()[0];
    }

    static TrustManagerImpl trusting(String... roots) throws Exception {
        TrustManagerFactory factory = TrustManagerFactory.getInstance("PKIX");
        factory.init(keyStore(roots));
        return (TrustManagerImpl) factory.getTrustManagers()[0];
    }

    static KeyStore keyStore(String... roots) throws Exception {
        KeyStore store = KeyStore.getInstance(KeyStore.getDefaultType());
        store.load(null, null);
        int i = 0;
        for (X509Certificate root : chain(roots)) store.setCertificateEntry("root" + i++, root);
        return store;
    }

    static X509Certificate[] chain(String... certificates) throws CertificateException {
        CertificateFactory factory = CertificateFactory.getInstance("X.509");
        X509Certificate[] chain = new X509Certificate[certificates.length];
        for (int i = 0; i < chain.length; i++) {
            chain[i] = (X509Certificate) factory.generateCertificate(
                    new ByteArrayInputStream(Base64.getDecoder().decode(certificates[i])));
        }
        return chain;
    }

    static SSLSession session(String host) {
        return session(null, SSLSession.class, host, null);
    }

    static SSLSession session(String host, String echName) throws Exception {
        return session(null, Class.forName("com.android.org.conscrypt.ConscryptSession"), host, echName);
    }

    static SSLSession session(ClassLoader loader, Class<?> type, String host, String echName) {
        return (SSLSession) Proxy.newProxyInstance(loader, new Class<?>[] {type}, (proxy, method, args) -> {
            switch (method.getName()) {
                case "getPeerHost": return host;
                case "getEchNameOverride": return echName;
                case "getPeerCertificates": return good;
                default: throw new UnsupportedOperationException(method.getName());
            }
        });
    }

    static SSLParameters parameters(String identification) {
        SSLParameters parameters = new SSLParameters();
        parameters.setEndpointIdentificationAlgorithm(identification);
        return parameters;
    }

    static final class Engine extends SSLEngine {
        final SSLSession session;
        final String identification;

        Engine(SSLSession session, String identification) {
            this.session = session;
            this.identification = identification;
        }

        @Override public SSLSession getHandshakeSession() { return session; }
        @Override public SSLParameters getSSLParameters() { return parameters(identification); }

        @Override public SSLEngineResult wrap(ByteBuffer[] in, int offset, int length, ByteBuffer out) { return null; }
        @Override public SSLEngineResult unwrap(ByteBuffer in, ByteBuffer[] out, int offset, int length) { return null; }
        @Override public Runnable getDelegatedTask() { return null; }
        @Override public void closeInbound() {}
        @Override public boolean isInboundDone() { return false; }
        @Override public void closeOutbound() {}
        @Override public boolean isOutboundDone() { return false; }
        @Override public String[] getSupportedCipherSuites() { return null; }
        @Override public String[] getEnabledCipherSuites() { return null; }
        @Override public void setEnabledCipherSuites(String[] suites) {}
        @Override public String[] getSupportedProtocols() { return null; }
        @Override public String[] getEnabledProtocols() { return null; }
        @Override public void setEnabledProtocols(String[] protocols) {}
        @Override public SSLSession getSession() { return null; }
        @Override public void beginHandshake() {}
        @Override public SSLEngineResult.HandshakeStatus getHandshakeStatus() { return null; }
        @Override public void setUseClientMode(boolean mode) {}
        @Override public boolean getUseClientMode() { return true; }
        @Override public void setNeedClientAuth(boolean need) {}
        @Override public boolean getNeedClientAuth() { return false; }
        @Override public void setWantClientAuth(boolean want) {}
        @Override public boolean getWantClientAuth() { return false; }
        @Override public void setEnableSessionCreation(boolean flag) {}
        @Override public boolean getEnableSessionCreation() { return true; }
    }

    static final class Wire extends SSLSocket {
        final SSLSession session;
        final String identification;

        Wire(SSLSession session, String identification) {
            this.session = session;
            this.identification = identification;
        }

        @Override public SSLSession getHandshakeSession() { return session; }
        @Override public SSLParameters getSSLParameters() { return parameters(identification); }

        @Override public String[] getSupportedCipherSuites() { return null; }
        @Override public String[] getEnabledCipherSuites() { return null; }
        @Override public void setEnabledCipherSuites(String[] suites) {}
        @Override public String[] getSupportedProtocols() { return null; }
        @Override public String[] getEnabledProtocols() { return null; }
        @Override public void setEnabledProtocols(String[] protocols) {}
        @Override public SSLSession getSession() { return null; }
        @Override public void addHandshakeCompletedListener(HandshakeCompletedListener listener) {}
        @Override public void removeHandshakeCompletedListener(HandshakeCompletedListener listener) {}
        @Override public void startHandshake() {}
        @Override public void setUseClientMode(boolean mode) {}
        @Override public boolean getUseClientMode() { return true; }
        @Override public void setNeedClientAuth(boolean need) {}
        @Override public boolean getNeedClientAuth() { return false; }
        @Override public void setWantClientAuth(boolean want) {}
        @Override public boolean getWantClientAuth() { return false; }
        @Override public void setEnableSessionCreation(boolean flag) {}
        @Override public boolean getEnableSessionCreation() { return true; }
    }
}
