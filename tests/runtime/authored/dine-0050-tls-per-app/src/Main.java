// SPDX-License-Identifier: MIT
import com.android.okhttp.OkHttpClient;
import com.android.okhttp.Protocol;
import com.android.okhttp.internal.Internal;
import com.android.okhttp.internal.framed.FramedConnection;
import com.android.okhttp.internal.framed.Header;
import com.android.org.conscrypt.AllocatedBuffer;
import com.android.org.conscrypt.BufferAllocator;
import com.android.org.conscrypt.Conscrypt;
import com.android.org.conscrypt.TrustManagerImpl;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URL;
import java.nio.charset.Charset;
import java.security.InvalidKeyException;
import java.security.KeyFactory;
import java.security.KeyManagementException;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.MessageDigestSpi;
import java.security.PrivateKey;
import java.security.Provider;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.security.Security;
import java.security.SignatureSpi;
import java.security.cert.CertPathBuilder;
import java.security.cert.CertPathBuilderException;
import java.security.cert.CertStore;
import java.security.cert.Certificate;
import java.security.cert.CertificateException;
import java.security.cert.CertificateFactory;
import java.security.cert.CollectionCertStoreParameters;
import java.security.cert.PKIXBuilderParameters;
import java.security.cert.TrustAnchor;
import java.security.cert.X509CertSelector;
import java.security.cert.X509Certificate;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import javax.net.ServerSocketFactory;
import javax.net.SocketFactory;
import javax.net.ssl.HostnameVerifier;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.KeyManager;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.ManagerFactoryParameters;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLContextSpi;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLPeerUnverifiedException;
import javax.net.ssl.SSLServerSocket;
import javax.net.ssl.SSLServerSocketFactory;
import javax.net.ssl.SSLSession;
import javax.net.ssl.SSLSessionContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManager;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.TrustManagerFactorySpi;
import javax.net.ssl.X509ExtendedTrustManager;
import javax.net.ssl.X509TrustManager;
import libcore.net.NetworkSecurityPolicy;

public class Main extends TwoRuns {
    static Server selfSigned, byRoot;

    public static void main(String[] args) throws Exception {
        begin("tls", app -> {});
        selfSigned = new Server(Certs.SELF_SIGNED, Certs.SELF_SIGNED_KEY);
        byRoot = new Server(Certs.SERVER, Certs.SERVER_KEY);
        lax();
        laxOnNoApp();
        ofNoApp();
        hosts();
        trustStore();
        pool();
        sessions();
        contexts();
        identity();
        settings();
        policy();
        blocklist();
        forgedChain();
        streams();
        internals();
        hanging();
        letGo();
        end();
    }

    // What a sets as its default to reach the self-signed server

    static final Get<String> BY_CONTEXT = () -> exchange(SSLContext.getDefault().getSocketFactory(), "localhost", selfSigned.port);
    static final Get<String> BY_FACTORY = () -> exchange((SSLSocketFactory) SSLSocketFactory.getDefault(), "localhost", selfSigned.port);
    static final Get<String> BY_CONNECTION = () -> get("https://localhost:" + selfSigned.port);

    static void lax() throws Exception {
        twoNew();
        call(a, () -> SSLContext.setDefault(laxContext()));
        everybody("SSLContext.setDefault", BY_CONTEXT);
        twoNew();
        call(a, () -> HttpsURLConnection.setDefaultSSLSocketFactory(laxContext().getSocketFactory()));
        everybody("HttpsURLConnection.setDefaultSSLSocketFactory", BY_CONNECTION);
        twoNew();
        call(a, () -> {
            SSLSocketFactory.getDefault();
            field(SSLSocketFactory.class, "defaultSocketFactory").set(null, laxContext().getSocketFactory());
        });
        everybody("the default factory's field", BY_FACTORY);
        everybody("  and HttpsURLConnection", BY_CONNECTION);
        twoNew();
        call(a, () -> Security.setProperty("ssl.SocketFactory.provider", LaxFactory.class.getName()));
        everybody("ssl.SocketFactory.provider", BY_FACTORY);
        everybody("  and HttpsURLConnection", BY_CONNECTION);
        twoNew();
        call(a, () -> Security.insertProviderAt(new LaxContexts(), 1));
        everybody("an own provider of SSLContext.Default", BY_CONTEXT);
        everybody("  and HttpsURLConnection", BY_CONNECTION);
        twoNew();
        SocketFactory ofA = new LaxFactory();
        call(a, () -> SocketFactory.setDefault(ofA));
        everybody("SocketFactory.setDefault", () -> SocketFactory.getDefault() == ofA ? "a's" : "the platform's");
        call(null, () -> SocketFactory.setDefault(ofA));
        everybody("  and on no app's", () -> SocketFactory.getDefault() == ofA ? "a's" : "the platform's");
    }

    static void laxOnNoApp() throws Exception {
        twoNew();
        SSLSocketFactory lax = laxContext().getSocketFactory();
        call(null, () -> {
            SSLContext.setDefault(laxContext());
            HttpsURLConnection.setDefaultSSLSocketFactory(lax);
            field(SSLSocketFactory.class, "defaultSocketFactory").set(null, lax);
            Security.setProperty("ssl.SocketFactory.provider", LaxFactory.class.getName());
            Security.insertProviderAt(new LaxContexts(), 1);
        });
        everybody("all of them on a thread of no app, SSLContext", BY_CONTEXT);
        everybody("  factory", BY_FACTORY);
        everybody("  HttpsURLConnection", BY_CONNECTION);
        call(null, () -> {
            Security.removeProvider("LaxContexts");
            Security.setProperty("ssl.SocketFactory.provider", Security.getPlatformProperty("ssl.SocketFactory.provider"));
        });
    }

    /** The objects that all threads of no app share can't be changed. */
    static void ofNoApp() throws Exception {
        call(null, () -> {
            SSLContext context = SSLContext.getDefault();
            String init;
            try {
                context.init(null, new TrustManager[] {new AcceptAll()}, null);
                init = "done";
            } catch (KeyManagementException e) {
                init = "refused";
            }
            org.apache.http.conn.ssl.SSLSocketFactory apache = org.apache.http.conn.ssl.SSLSocketFactory.getSocketFactory();
            apache.setHostnameVerifier(org.apache.http.conn.ssl.SSLSocketFactory.ALLOW_ALL_HOSTNAME_VERIFIER);
            System.out.println("on a thread of no app: the same context " + (context == SSLContext.getDefault())
                    + ", the same factory " + (SSLSocketFactory.getDefault() == HttpsURLConnection.getDefaultSSLSocketFactory())
                    + ", init " + init + ", then " + BY_CONTEXT.get() + "; the next one's verifier in apache's factory "
                    + (org.apache.http.conn.ssl.SSLSocketFactory.getSocketFactory().getHostnameVerifier()
                            == org.apache.http.conn.ssl.SSLSocketFactory.ALLOW_ALL_HOSTNAME_VERIFIER ? "accepts all" : "checks"));
        });
    }

    /** Both apps trust the server, so that only the verifier can refuse the wrong host. */
    static void hosts() throws Exception {
        twoNew();
        for (Run run : new Run[] {a, b})
            call(run, () -> HttpsURLConnection.setDefaultSSLSocketFactory(rootContext().getSocketFactory()));
        call(a, () -> {
            HttpsURLConnection.setDefaultHostnameVerifier((host, session) -> true);
            org.apache.http.conn.ssl.SSLSocketFactory.getSocketFactory().setHostnameVerifier(
                    org.apache.http.conn.ssl.SSLSocketFactory.ALLOW_ALL_HOSTNAME_VERIFIER);
        });
        for (Run run : new Run[] {a, b}) {
            System.out.println("the wrong host: " + run.name + " " + on(run, () -> get("https://127.0.0.1:" + byRoot.port))
                    + ", with apache's factory " + on(run, Main::apache));
        }
    }

    static String apache() throws Exception {
        try (Socket plain = new Socket("127.0.0.1", byRoot.port);
             Socket socket = org.apache.http.conn.ssl.SSLSocketFactory.getSocketFactory()
                     .createSocket(plain, "127.0.0.1", byRoot.port, true)) {
            return "answered";
        } catch (IOException e) {
            return why(e);
        }
    }

    static void trustStore() throws Exception {
        String store = file("root", rootStore());
        Get<String> byContext = () -> exchange(SSLContext.getDefault().getSocketFactory(), "localhost", byRoot.port);
        for (boolean aFirst : new boolean[] {true, false}) {
            twoNew();
            if (!aFirst)
                on(b, byContext);
            call(a, () -> System.setProperty("javax.net.ssl.trustStore", store));
            System.out.println("javax.net.ssl.trustStore of a, " + (aFirst ? "a" : "b") + " first: a " + on(a, byContext)
                    + ", b " + on(b, byContext) + ", no app " + on(null, byContext));
        }
        call(null, () -> System.setProperty("javax.net.ssl.trustStore", store));
        Get<String> byName = () -> exchange(SSLContext.getInstance("Default").getSocketFactory(), "localhost", byRoot.port);
        System.out.println("  of no app: b " + on(b, byContext) + ", a run made after it " + on(new Run("after"), byContext) + ", no app " + on(null, byContext) + ", by its name " + on(null, byName));
        call(null, () -> System.clearProperty("javax.net.ssl.trustStore"));
    }

    /** a and b use the very same objects, so that only the pool can tell their connections apart. */
    static void pool() throws Exception {
        twoNew();
        SSLSocketFactory factory = laxContext().getSocketFactory();
        HostnameVerifier verifier = (host, session) -> true;
        selfSigned.keepAlive = true;
        for (Run run : new Run[] {a, b}) {
            call(run, () -> {
                HttpsURLConnection.setDefaultSSLSocketFactory(factory);
                HttpsURLConnection.setDefaultHostnameVerifier(verifier);
            });
        }
        int before = selfSigned.accepted.get();
        String answers = on(a, BY_CONNECTION) + " " + on(a, BY_CONNECTION);
        int ofA = selfSigned.accepted.get() - before;
        answers += " " + on(b, BY_CONNECTION);
        int both = selfSigned.accepted.get() - before;
        b = new Run("b");
        System.out.println("pooled: " + answers + "; connections for a's two requests " + ofA + ", with b's " + both
                + "; b without settings " + on(b, BY_CONNECTION));
        selfSigned.keepAlive = false;
    }

    /** The default contexts of both apps get one trust manager object, which is what a session is kept for. */
    static void sessions() throws Exception {
        String store = file("root", rootStore());
        for (String version : new String[] {"TLSv1.2", "TLSv1.3"}) {
            twoNew();
            try (Server server = new Server(Certs.SERVER, Certs.SERVER_KEY, version)) {
                Managers.manager = new Counting();
                Get<String> connect = () -> exchange(SSLContext.getDefault().getSocketFactory(), "localhost", server.port);
                for (Run run : new Run[] {a, b}) {
                    call(run, () -> {
                        System.setProperty("javax.net.ssl.trustStore", store);
                        Security.insertProviderAt(new Managers(), 1);
                    });
                }
                String result = on(a, connect) + " " + on(a, connect);
                int ofA = Managers.manager.checks.get();
                result += " " + on(b, connect);
                System.out.println(version + " sessions: " + result + "; full handshakes of a's two " + ofA + ", with b's "
                        + Managers.manager.checks);
            }
        }
        Managers.manager = null;
    }

    /** What the default factories keep, read by reflection: the platform's roots sign no server here. */
    static void contexts() throws Exception {
        twoNew();
        Map<String, Get<Object>> factories = new LinkedHashMap<>();
        factories.put("SSLSocketFactory", SSLSocketFactory::getDefault);
        factories.put("SSLServerSocketFactory", SSLServerSocketFactory::getDefault);
        factories.put("SSLContext.getInstance(\"Default\")", () -> SSLContext.getInstance("Default").getSocketFactory());
        factories.put("okhttp", () -> {
            Method defaults = OkHttpClient.class.getDeclaredMethod("copyWithDefaults");
            defaults.setAccessible(true);
            return ((OkHttpClient) defaults.invoke(new OkHttpClient())).getSslSocketFactory();
        });
        for (Map.Entry<String, Get<Object>> factory : factories.entrySet()) {
            Get<Object> parameters = () -> value(factory.getValue().get(), "sslParameters");
            Object[] all = {on(a, parameters), on(b, parameters), on(null, parameters)};
            StringBuilder line = new StringBuilder(factory.getKey() + ", of a, b and no app:");
            for (String part : new String[] {"clientSessionContext", "serverSessionContext", "x509TrustManager"})
                line.append(' ').append(part).append(' ').append(distinct(value(all[0], part), value(all[1], part), value(all[2], part)));
            Object key = value(all[0], "x509KeyManager");
            line.append(", a's key manager is b's ").append(key != null && key == value(all[1], "x509KeyManager"));
            System.out.println(line);
        }
    }

    static String distinct(Object... values) {
        Map<Object, Object> all = new java.util.IdentityHashMap<>();
        for (Object value : values)
            all.put(value, value);
        return all.size() + " of " + values.length;
    }

    static void identity() throws Exception {
        KeyStore client = KeyStore.getInstance("PKCS12");
        client.load(new ByteArrayInputStream(Base64.getDecoder().decode(Certs.CLIENT_P12)), "secret".toCharArray());
        KeyStore keys = emptyStore();
        keys.setKeyEntry("key", client.getKey("client", "secret".toCharArray()), "secret".toCharArray(), client.getCertificateChain("client"));
        String keyStore = file("client", keys), root = file("root", rootStore());
        byRoot.asksForClient = true;
        Map<String, Get<String>> clients = new LinkedHashMap<>();
        clients.put("the default context", () -> exchange(SSLContext.getDefault().getSocketFactory(), "localhost", byRoot.port));
        clients.put("a context without key managers", () -> exchange(rootContext().getSocketFactory(), "localhost", byRoot.port));
        for (Map.Entry<String, Get<String>> each : clients.entrySet()) {
            twoNew();
            for (Run run : new Run[] {a, b})
                call(run, () -> System.setProperty("javax.net.ssl.trustStore", root));
            call(a, () -> {
                System.setProperty("javax.net.ssl.keyStore", keyStore);
                System.setProperty("javax.net.ssl.keyStorePassword", "secret");
            });
            StringBuilder line = new StringBuilder("javax.net.ssl.keyStore of a, " + each.getKey() + ":");
            for (Run run : new Run[] {a, b, a}) {
                byRoot.client = "not asked";
                line.append(' ').append(run.name).append(' ').append(on(run, each.getValue())).append(" as ").append(byRoot.client);
            }
            System.out.println(line);
        }
        byRoot.asksForClient = false;
    }

    static void settings() throws Exception {
        twoNew();
        Get<Integer> timeout = () -> SSLContext.getDefault().getClientSessionContext().getSessionTimeout();
        call(a, () -> SSLContext.getDefault().getClientSessionContext().setSessionTimeout(7));
        System.out.println("session timeout: " + found(timeout));

        AtomicInteger allocated = new AtomicInteger();
        call(a, () -> Conscrypt.setDefaultBufferAllocator(new BufferAllocator() {
            @Override public AllocatedBuffer allocateDirectBuffer(int capacity) {
                allocated.incrementAndGet();
                return BufferAllocator.unpooled().allocateDirectBuffer(capacity);
            }
        }));
        SSLSocketFactory factory = rootContext().getSocketFactory();
        Get<String> allocates = () -> {
            int before = allocated.get();
            exchange(factory, "localhost", byRoot.port);
            return allocated.get() > before ? "used" : "not used";
        };
        System.out.println("buffer allocator of a: " + found(allocates));

        Get<Object> engines = () -> {
            Object made = rootContext().getServerSocketFactory();
            return field(made.getClass(), "useEngineSocket").get(made);
        };
        boolean before = (Boolean) on(a, engines);
        call(a, () -> Conscrypt.setUseEngineSocketByDefault(!before));
        System.out.println("server sockets over an engine, changed by a: a " + (!before == (Boolean) on(a, engines))
                + ", b " + (!before == (Boolean) on(b, engines)) + ", VM " + (!before == (Boolean) on(null, engines)));

        Method groups = Class.forName("com.android.org.conscrypt.NativeSsl").getDeclaredMethod("getParsedTlsNamedGroupsPropertyOrNull");
        groups.setAccessible(true);
        Get<String> parsed = () -> Arrays.toString((int[]) groups.invoke(null));
        call(a, () -> System.setProperty("jdk.tls.namedGroups", "P-384"));
        String ofA = on(a, parsed);
        call(b, () -> System.setProperty("jdk.tls.namedGroups", "no group")); // the last good value stays
        System.out.println("named groups: a " + ofA + ", b, which names none, " + on(b, parsed) + ", VM " + on(null, parsed));

        String old = on(a, () -> {
            try {
                return Conscrypt.newProviderBuilder().isTlsV1Deprecated(false).isTlsV1Enabled(true).build().getName();
            } catch (UnsupportedOperationException e) {
                return "refused";
            }
        });
        System.out.println("TLS 1.0 from a: " + old + "; protocols "
                + found(() -> Arrays.toString(rootContext().getSupportedSSLParameters().getProtocols())));
    }

    static final class Policy extends NetworkSecurityPolicy {
        @Override public boolean isCleartextTrafficPermitted() {
            return false;
        }
        @Override public boolean isCleartextTrafficPermitted(String host) {
            return false;
        }
        @Override public boolean isCertificateTransparencyVerificationRequired(String host) {
            return true;
        }
    }

    static void policy() throws Exception {
        try (ServerSocket plain = new ServerSocket(0, 10, InetAddress.getByName("127.0.0.1"))) {
            daemon(() -> {
                while (true) {
                    try (Socket socket = plain.accept()) {
                        answer(socket, "plain");
                    }
                }
            });
            Get<String> cleartext = () -> get("http://127.0.0.1:" + plain.getLocalPort());
            Get<String> transparency = () -> exchange(rootContext().getSocketFactory(), "localhost", byRoot.port);
            for (boolean ofA : new boolean[] {true, false}) {
                twoNew();
                call(ofA ? a : null, () -> NetworkSecurityPolicy.setInstance(new Policy()));
                System.out.println("a strict policy of " + (ofA ? "a" : "no app") + ": cleartext " + found(cleartext)
                        + "; transparency " + found(transparency));
            }
        }
    }

    /** A trust manager looks a key up by its digest and keeps the answer. */
    static void blocklist() throws Exception {
        X509Certificate blocked = certificate(Certs.KIOSK);
        String data = System.getenv("ANDROID_DATA");
        File list = data == null ? null : new File(data, "misc/keychain/pubkey_blacklist.txt");
        if (list != null) {
            list.getParentFile().mkdirs();
            StringBuilder hash = new StringBuilder();
            for (byte part : MessageDigest.getInstance("SHA-1").digest(blocked.getPublicKey().getEncoded()))
                hash.append(String.format("%02x", part));
            try (OutputStream out = new FileOutputStream(list)) {
                out.write((hash + "\n").getBytes());
            }
        }
        twoNew();
        KeyStore none = KeyStore.getInstance("BKS");
        none.load(null, null);
        TrustManagerImpl everybodys = new TrustManagerImpl(none); // the default one is another class on iOS
        Get<String> check = () -> {
            try {
                everybodys.checkServerTrusted(new X509Certificate[] {blocked}, "ECDHE_ECDSA");
                return "accepted";
            } catch (CertificateException e) {
                return String.valueOf(e.getMessage()).contains("blocklisted") ? "blocklisted" : "not trusted";
            }
        };
        call(a, () -> Security.insertProviderAt(new OneDigest(), 1));
        System.out.println("a blocklisted key, and a's digests are all the same: a " + on(a, check) + ", b " + on(b, check));
        if (list != null)
            list.delete();
    }

    /** The platform's own path builder keeps certificates, and a certificate keeps who has verified it. */
    static void forgedChain() throws Exception {
        twoNew();
        X509Certificate good = certificate(Certs.SERVER);
        byte[] der = good.getEncoded();
        der[der.length - 1] ^= 1; // the signature's last byte
        X509Certificate forged = (X509Certificate) CertificateFactory.getInstance("X.509").generateCertificate(new ByteArrayInputStream(der));
        call(a, () -> Security.insertProviderAt(new LaxSignatures(), 1));
        System.out.println("a forged chain, and a provider of a's that takes every signature: " + found(() -> builds(forged))
                + "; a good chain: " + found(() -> builds(good)));
    }

    static String builds(X509Certificate certificate) throws Exception {
        X509CertSelector target = new X509CertSelector();
        target.setCertificate(certificate);
        PKIXBuilderParameters parameters = new PKIXBuilderParameters(
                Collections.singleton(new TrustAnchor(certificate(Certs.ROOT), null)), target);
        parameters.addCertStore(CertStore.getInstance("Collection",
                new CollectionCertStoreParameters(Collections.singletonList(certificate))));
        parameters.setRevocationEnabled(false);
        try {
            CertPathBuilder.getInstance("PKIX", "CertPathProvider").build(parameters);
            return "built";
        } catch (CertPathBuilderException e) {
            return "refused";
        }
    }

    /** okhttp's pool for HTTP/2 and SPDY streams: each app's run on threads of its own. */
    static void streams() throws Exception {
        twoNew();
        Get<String> group = () -> {
            CompletableFuture<String> on = new CompletableFuture<>();
            try (ServerSocket listener = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"));
                 Socket client = new Socket(listener.getInetAddress(), listener.getLocalPort());
                 Socket server = listener.accept()) {
                FramedConnection accepted = new FramedConnection.Builder("localhost", false, server).protocol(Protocol.HTTP_2)
                        .handler(stream -> {
                            stream.close(com.android.okhttp.internal.framed.ErrorCode.NO_ERROR);
                            on.complete(Thread.currentThread().getThreadGroup().getName());
                        }).build();
                accepted.sendConnectionPreface();
                FramedConnection asking = new FramedConnection.Builder("localhost", true, client).protocol(Protocol.HTTP_2).build();
                asking.sendConnectionPreface();
                asking.newStream(Arrays.asList(new Header(Header.TARGET_METHOD, "GET"), new Header(Header.TARGET_PATH, "/")), false, true);
                return on.get(30, TimeUnit.SECONDS);
            }
        };
        System.out.println("HTTP/2 streams run in the group of: a " + on(a, group) + ", b " + on(b, group));
    }

    static void internals() throws Exception {
        twoNew();
        Internal before = Internal.instance();
        call(a, () -> Internal.setInstance(null));
        System.out.println("okhttp's internals after a's call: " + (before != null && Internal.instance() == before ? "the same" : "ANOTHER"));
    }

    /** a's code hangs where the defaults are made, and holds each lock that it can name. */
    static void hanging() throws Exception {
        twoNew();
        Hangs.reached = new CountDownLatch(3);
        a.thread(() -> {
            Security.setProperty("ssl.SocketFactory.provider", Hangs.class.getName());
            SSLSocketFactory.getDefault();
        });
        a.thread(() -> {
            Security.setProperty("ssl.ServerSocketFactory.provider", HangsAsServer.class.getName());
            SSLServerSocketFactory.getDefault();
        });
        a.thread(() -> {
            Security.insertProviderAt(new HangingContexts(), 1);
            SSLContext.getDefault();
        });
        Hangs.reached.await();
        List<Object> locks = new ArrayList<>(Arrays.asList(SSLContext.class, SSLSocketFactory.class, SSLServerSocketFactory.class,
                HttpsURLConnection.class, SocketFactory.class, ServerSocketFactory.class, Charset.class,
                NetworkSecurityPolicy.class, Conscrypt.class, OkHttpClient.class, Internal.class));
        for (String name : new String[] {"DefaultSSLContextImpl", "OpenSSLContextImpl", "SSLParametersImpl", "NativeSsl",
                "NativeCrypto", "Platform", "InternalProvider"})
            locks.add(Class.forName("com.android.org.conscrypt." + name));
        CountDownLatch held = new CountDownLatch(1);
        a.thread(() -> hold(locks, 0, held));
        held.await();
        Get<String> works = () -> {
            SSLServerSocketFactory.getDefault();
            SocketFactory.getDefault();
            ServerSocketFactory.getDefault();
            Charset.defaultCharset();
            return exchange((SSLSocketFactory) SSLSocketFactory.getDefault(), "localhost", byRoot.port) + " "
                    + exchange(SSLContext.getDefault().getSocketFactory(), "localhost", byRoot.port) + " "
                    + get("https://localhost:" + byRoot.port) + " " + exchange(rootContext().getSocketFactory(), "localhost", byRoot.port);
        };
        System.out.println("beside an app that hangs in its defaults: b " + on(b, works) + "; no app " + on(null, works));
        a.stop();
    }

    static void hold(List<Object> locks, int from, CountDownLatch held) throws InterruptedException {
        if (from == locks.size()) {
            held.countDown();
            new CountDownLatch(1).await();
        }
        synchronized (locks.get(from)) {
            hold(locks, from + 1, held);
        }
    }

    static void letGo() throws Exception {
        Map<String, WeakReference<?>> left = ended();
        await(30, () -> {
            Runtime.getRuntime().gc();
            Thread.sleep(20);
            left.values().removeIf(value -> value.get() == null);
            return left.isEmpty();
        });
        System.out.println("an ended run is let go: " + (left.isEmpty() ? "all" : "BUT FOR " + left.keySet()));
    }

    static Map<String, WeakReference<?>> ended() throws Exception {
        Run run = new Run("a");
        String root = file("root", rootStore());
        Map<String, WeakReference<?>> refs = new LinkedHashMap<>();
        call(run, () -> {
            System.setProperty("javax.net.ssl.trustStore", root);
            refs.put("the default context", new WeakReference<>(SSLContext.getDefault()));
            refs.put("the default trust manager", new WeakReference<>(Conscrypt.getDefaultX509TrustManager()));
            refs.put("the default factory", new WeakReference<>(SSLSocketFactory.getDefault()));
            SSLServerSocketFactory.getDefault();
            HttpsURLConnection.setDefaultHostnameVerifier((host, session) -> true);
            refs.put("its verifier", new WeakReference<>(HttpsURLConnection.getDefaultHostnameVerifier()));
            get("https://localhost:" + byRoot.port);
            SocketFactory own = new LaxFactory();
            SocketFactory.setDefault(own);
            refs.put("its socket factory", new WeakReference<>(own));
            NetworkSecurityPolicy policy = new Policy();
            NetworkSecurityPolicy.setInstance(policy);
            refs.put("its policy", new WeakReference<>(policy));
            BufferAllocator allocator = new BufferAllocator() {
                @Override public AllocatedBuffer allocateDirectBuffer(int capacity) {
                    return BufferAllocator.unpooled().allocateDirectBuffer(capacity);
                }
            };
            Conscrypt.setDefaultBufferAllocator(allocator);
            refs.put("its allocator", new WeakReference<>(allocator));
            refs.put("apache's factory", new WeakReference<>(org.apache.http.conn.ssl.SSLSocketFactory.getSocketFactory()));
            refs.put("its log factory", new WeakReference<>(org.apache.commons.logging.LogFactory.getFactory()));
            refs.put("the loader", new WeakReference<>(run.loader));
            refs.put("the domain", new WeakReference<>(run.domain));
        });
        run.finish();
        return refs;
    }

    // Helpers

    /** get on a thread of a and of b, in the common pool of each, and on a thread of no app. */
    static void everybody(String what, Get<String> get) throws Exception {
        Get<String> inPool = () -> ForkJoinPool.commonPool().submit(get::get).get();
        System.out.println(what + ": a " + on(a, get) + ", its pool " + on(a, inPool) + "; b " + on(b, get) + ", its pool "
                + on(b, inPool) + "; no app " + on(null, get));
    }

    static Field field(Class<?> of, String name) throws Exception {
        for (Class<?> each = of; ; each = each.getSuperclass()) {
            try {
                Field field = each.getDeclaredField(name);
                field.setAccessible(true);
                return field;
            } catch (NoSuchFieldException e) {
                if (each.getSuperclass() == null)
                    throw e;
            }
        }
    }

    static Object value(Object of, String name) throws Exception {
        return field(of.getClass(), name).get(of);
    }

    static String get(String url) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) new URL(url).openConnection();
        connection.setConnectTimeout(20_000);
        connection.setReadTimeout(20_000);
        try (InputStream in = connection.getInputStream()) {
            while (in.read() >= 0) {}
            return "answered";
        } catch (IOException e) {
            return why(e);
        }
    }

    static String exchange(SSLSocketFactory factory, String host, int port) throws IOException {
        Socket plain = new Socket("127.0.0.1", port);
        plain.setSoTimeout(20_000);
        try (SSLSocket socket = (SSLSocket) factory.createSocket(plain, host, port, true)) {
            android.net.ssl.SSLSockets.setUseSessionTickets(socket, true);
            SSLParameters parameters = socket.getSSLParameters();
            parameters.setEndpointIdentificationAlgorithm("HTTPS");
            socket.setSSLParameters(parameters);
            socket.getOutputStream().write("GET / HTTP/1.1\r\n\r\n".getBytes());
            int length = 0;
            while (socket.getInputStream().read() >= 0) // to the end: a TLS 1.3 server sends the session after the handshake
                length++;
            return length > 0 ? "answered" : "no answer";
        } catch (IOException e) {
            return why(e);
        }
    }

    static String why(IOException e) {
        for (Throwable cause = e; cause != null; cause = cause.getCause()) {
            if (cause instanceof CertificateException)
                return "refused";
        }
        if (e instanceof SSLPeerUnverifiedException || String.valueOf(e.getMessage()).contains("hostname"))
            return "refused for the host";
        return String.valueOf(e.getMessage()).startsWith("Cleartext") ? "refused as cleartext" : e.toString();
    }

    static void daemon(Body body) {
        Thread thread = new Thread(OUTSIDE, () -> {
            try {
                body.run();
            } catch (Exception e) {
                // the client reports it
            }
        });
        thread.setDaemon(true);
        thread.start();
    }

    static void answer(Socket connection, String body) throws IOException {
        InputStream in = connection.getInputStream();
        String request = "";
        for (int c; !request.endsWith("\r\n\r\n"); request += (char) c) {
            if ((c = in.read()) < 0)
                throw new IOException("closed");
        }
        connection.getOutputStream().write(("HTTP/1.1 200 OK\r\nContent-Length: " + body.length() + "\r\n\r\n" + body).getBytes());
    }

    static final class Server implements AutoCloseable {
        final SSLServerSocket socket;
        final int port;
        final AtomicInteger accepted = new AtomicInteger();
        volatile boolean keepAlive, asksForClient;
        volatile String client;

        Server(String certificate, String key, String... versions) throws Exception {
            KeyStore store = emptyStore();
            PrivateKey secret = KeyFactory.getInstance("EC").generatePrivate(new PKCS8EncodedKeySpec(Base64.getDecoder().decode(key)));
            store.setKeyEntry("key", secret, new char[0], new Certificate[] {certificate(certificate)});
            KeyManagerFactory keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
            keys.init(store, new char[0]);
            SSLContext context = SSLContext.getInstance("TLS");
            context.init(keys.getKeyManagers(), rootManagers(), null);
            socket = (SSLServerSocket) context.getServerSocketFactory().createServerSocket(0, 10, InetAddress.getByName("127.0.0.1"));
            if (versions.length > 0)
                socket.setEnabledProtocols(versions);
            port = socket.getLocalPort();
            daemon(() -> {
                while (true) {
                    SSLSocket connection = (SSLSocket) socket.accept();
                    accepted.incrementAndGet();
                    daemon(() -> serve(connection));
                }
            });
        }

        void serve(SSLSocket connection) throws Exception {
            try (SSLSocket closed = connection) {
                android.net.ssl.SSLSockets.setUseSessionTickets(connection, true);
                connection.setWantClientAuth(asksForClient);
                connection.startHandshake();
                if (asksForClient) {
                    try {
                        client = connection.getSession().getPeerPrincipal().getName();
                    } catch (SSLPeerUnverifiedException e) {
                        client = "nobody";
                    }
                }
                do {
                    answer(connection, "tls");
                } while (keepAlive);
            }
        }

        @Override public void close() throws IOException {
            socket.close();
        }
    }

    static X509Certificate certificate(String der) throws Exception {
        return (X509Certificate) CertificateFactory.getInstance("X.509")
                .generateCertificate(new ByteArrayInputStream(Base64.getDecoder().decode(der)));
    }

    static KeyStore emptyStore() throws Exception {
        KeyStore store = KeyStore.getInstance(KeyStore.getDefaultType());
        store.load(null, null);
        return store;
    }

    static KeyStore rootStore() throws Exception {
        KeyStore store = emptyStore();
        store.setCertificateEntry("root", certificate(Certs.ROOT));
        return store;
    }

    static String file(String name, KeyStore store) throws Exception {
        File file = File.createTempFile(name, ".store");
        file.deleteOnExit();
        try (OutputStream out = new FileOutputStream(file)) {
            store.store(out, "secret".toCharArray());
        }
        return file.getPath();
    }

    static TrustManager[] rootManagers() throws Exception {
        TrustManagerFactory factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        factory.init(rootStore());
        return factory.getTrustManagers();
    }

    static SSLContext rootContext() throws Exception {
        SSLContext context = SSLContext.getInstance("TLS");
        context.init(null, rootManagers(), null);
        return context;
    }

    static SSLContext laxContext() throws Exception {
        SSLContext context = SSLContext.getInstance("TLS");
        context.init(null, new TrustManager[] {new AcceptAll()}, null);
        return context;
    }

    // What an app brings

    static class AcceptAll extends X509ExtendedTrustManager {
        @Override public void checkServerTrusted(X509Certificate[] chain, String type, Socket socket) throws CertificateException {}
        @Override public void checkServerTrusted(X509Certificate[] chain, String type, SSLEngine engine) throws CertificateException {}
        @Override public void checkServerTrusted(X509Certificate[] chain, String type) {}
        @Override public void checkClientTrusted(X509Certificate[] chain, String type) {}
        @Override public void checkClientTrusted(X509Certificate[] chain, String type, Socket socket) {}
        @Override public void checkClientTrusted(X509Certificate[] chain, String type, SSLEngine engine) {}
        @Override public X509Certificate[] getAcceptedIssuers() {
            return new X509Certificate[0];
        }
    }

    static final class Counting extends AcceptAll {
        final AtomicInteger checks = new AtomicInteger();

        @Override public void checkServerTrusted(X509Certificate[] chain, String type, Socket socket) {
            checks.incrementAndGet();
        }
        @Override public void checkServerTrusted(X509Certificate[] chain, String type, SSLEngine engine) {
            checks.incrementAndGet();
        }
    }

    public static final class Managers extends Provider {
        static volatile Counting manager;

        Managers() {
            super("Managers", 1, "");
            put("TrustManagerFactory.PKIX", Factory.class.getName());
        }

        public static final class Factory extends TrustManagerFactorySpi {
            @Override protected void engineInit(KeyStore store) {}
            @Override protected void engineInit(ManagerFactoryParameters parameters) {}
            @Override protected TrustManager[] engineGetTrustManagers() {
                return new TrustManager[] {manager};
            }
        }
    }

    /** The default factory's class of an app. */
    public static class LaxFactory extends SSLSocketFactory {
        private final SSLSocketFactory lax;

        public LaxFactory() throws Exception {
            lax = laxContext().getSocketFactory();
        }

        @Override public String[] getDefaultCipherSuites() {
            return lax.getDefaultCipherSuites();
        }
        @Override public String[] getSupportedCipherSuites() {
            return lax.getSupportedCipherSuites();
        }
        @Override public Socket createSocket(Socket socket, String host, int port, boolean autoClose) throws IOException {
            return lax.createSocket(socket, host, port, autoClose);
        }
        @Override public Socket createSocket(String host, int port) {
            throw new UnsupportedOperationException();
        }
        @Override public Socket createSocket(InetAddress host, int port) {
            throw new UnsupportedOperationException();
        }
        @Override public Socket createSocket(String host, int port, InetAddress local, int localPort) {
            throw new UnsupportedOperationException();
        }
        @Override public Socket createSocket(InetAddress host, int port, InetAddress local, int localPort) {
            throw new UnsupportedOperationException();
        }
    }

    public static final class Hangs extends LaxFactory {
        static CountDownLatch reached;

        public Hangs() throws Exception {
            hang();
        }

        static void hang() throws InterruptedException {
            reached.countDown();
            new CountDownLatch(1).await();
        }
    }

    public static final class HangsAsServer extends SSLServerSocketFactory {
        public HangsAsServer() throws Exception {
            Hangs.hang();
        }

        @Override public String[] getDefaultCipherSuites() {
            return null;
        }
        @Override public String[] getSupportedCipherSuites() {
            return null;
        }
        @Override public ServerSocket createServerSocket(int port) {
            return null;
        }
        @Override public ServerSocket createServerSocket(int port, int backlog) {
            return null;
        }
        @Override public ServerSocket createServerSocket(int port, int backlog, InetAddress address) {
            return null;
        }
    }

    public static final class LaxContexts extends Provider {
        LaxContexts() {
            super("LaxContexts", 1, "");
            put("SSLContext.Default", LaxSpi.class.getName());
            put("SSLContext.TLS", LaxSpi.class.getName());
        }
    }

    public static final class HangingContexts extends Provider {
        HangingContexts() {
            super("HangingContexts", 1, "");
            put("SSLContext.Default", HangingSpi.class.getName());
        }
    }

    public static final class HangingSpi extends LaxSpi {
        public HangingSpi() throws Exception {
            Hangs.hang();
        }
    }

    public static class LaxSpi extends SSLContextSpi {
        private final SSLContext lax;

        public LaxSpi() throws Exception {
            lax = SSLContext.getInstance("TLSv1.3");
            lax.init(null, new TrustManager[] {new AcceptAll()}, null);
        }

        @Override protected void engineInit(KeyManager[] keys, TrustManager[] trust, SecureRandom random) {}
        @Override protected SSLSocketFactory engineGetSocketFactory() {
            return lax.getSocketFactory();
        }
        @Override protected SSLServerSocketFactory engineGetServerSocketFactory() {
            return lax.getServerSocketFactory();
        }
        @Override protected SSLEngine engineCreateSSLEngine() {
            return lax.createSSLEngine();
        }
        @Override protected SSLEngine engineCreateSSLEngine(String host, int port) {
            return lax.createSSLEngine(host, port);
        }
        @Override protected SSLSessionContext engineGetServerSessionContext() {
            return lax.getServerSessionContext();
        }
        @Override protected SSLSessionContext engineGetClientSessionContext() {
            return lax.getClientSessionContext();
        }
    }

    public static final class OneDigest extends Provider {
        OneDigest() {
            super("OneDigest", 1, "");
            put("MessageDigest.SHA-1", Zeros.class.getName());
        }

        public static final class Zeros extends MessageDigestSpi {
            @Override protected int engineGetDigestLength() {
                return 20;
            }
            @Override protected void engineUpdate(byte input) {}
            @Override protected void engineUpdate(byte[] input, int offset, int len) {}
            @Override protected byte[] engineDigest() {
                return new byte[20];
            }
            @Override protected void engineReset() {}
        }
    }

    public static final class LaxSignatures extends Provider {
        LaxSignatures() {
            super("LaxSignatures", 1, "");
            put("Signature.SHA256withECDSA", Lax.class.getName());
        }

        public static final class Lax extends SignatureSpi {
            @Override protected void engineInitVerify(PublicKey key) {}
            @Override protected void engineInitSign(PrivateKey key) throws InvalidKeyException {
                throw new InvalidKeyException();
            }
            @Override protected void engineUpdate(byte b) {}
            @Override protected void engineUpdate(byte[] b, int offset, int len) {}
            @Override protected byte[] engineSign() {
                return null;
            }
            @Override protected boolean engineVerify(byte[] signature) {
                return true;
            }
            @Override protected void engineSetParameter(String param, Object value) {}
            @Override protected Object engineGetParameter(String param) {
                return null;
            }
        }
    }
}
