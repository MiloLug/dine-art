// SPDX-License-Identifier: MIT
import android.net.ssl.SSLSockets;

import com.android.okhttp.ConnectionPool;
import com.android.okhttp.ConnectionSpec;
import com.android.okhttp.OkHttpClient;
import com.android.okhttp.Protocol;
import com.android.okhttp.Request;
import com.android.okhttp.Response;
import com.android.okhttp.TlsVersion;
import com.android.okhttp.internal.framed.FramedConnection;
import com.android.okhttp.internal.framed.FramedStream;
import com.android.okhttp.internal.framed.Header;
import com.android.okhttp.internal.framed.IncomingStreamHandler;
import com.android.okhttp.okio.BufferedSink;
import com.android.okhttp.okio.Okio;
import com.android.org.conscrypt.Conscrypt;
import com.android.org.conscrypt.ConscryptHostnameVerifier;
import com.android.org.conscrypt.SecTrustManager;

import libcore.net.NetworkSecurityPolicy;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigInteger;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URL;
import java.nio.ByteBuffer;
import java.security.KeyFactory;
import java.security.KeyStore;
import java.security.Principal;
import java.security.PrivateKey;
import java.security.Provider;
import java.security.PublicKey;
import java.security.Security;
import java.security.cert.CertPath;
import java.security.cert.CertPathParameters;
import java.security.cert.CertPathValidatorResult;
import java.security.cert.CertPathValidatorSpi;
import java.security.cert.Certificate;
import java.security.cert.CertificateEncodingException;
import java.security.cert.CertificateException;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.Date;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import javax.net.ssl.HostnameVerifier;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.KeyManager;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.ManagerFactoryParameters;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.SSLEngineResult;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLServerSocket;
import javax.net.ssl.SSLSession;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManager;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.TrustManagerFactorySpi;
import javax.net.ssl.X509ExtendedTrustManager;
import javax.net.ssl.X509TrustManager;
import javax.security.auth.x500.X500Principal;

public class Main {
    static final String LOCALHOST = "https://localhost:";

    static SSLContext trusting;  // the test's root is its only one

    public static void main(String[] args) throws Exception {
        trusting = context(null, trustManagers(Certs.ROOT));
        defaultTrust();
        certificates();
        forgeries();
        refusals();
        halfClosedEngines();
        versions();
        resumption();
        identification();
        secTrust();
        names();
        closing();
        alpn();
        http2();
        clientCertificate();
        transparency();
        System.out.println("app's own org.conscrypt: " + new org.conscrypt.OpenSSLProvider());
        System.out.println("done");
    }

    // Before anything else has made the default trust manager.

    static void defaultTrust() throws Exception {
        Security.insertProviderAt(new Lax(), 1);
        try (Server server = new Server(context(keyManagers(Certs.SERVER, Certs.SERVER_KEY), trustManagers(Certs.ROOT)), false)) {
            System.out.println("default trust with another app's lax provider: "
                    + get(LOCALHOST + server.port, context(null, (TrustManager[]) null)));
        } finally {
            Security.removeProvider("Lax");
        }
    }

    public static final class Lax extends Provider {
        public Lax() {
            super("Lax", 1, "");
            put("TrustManagerFactory.PKIX", Factory.class.getName());
        }

        public static final class Factory extends TrustManagerFactorySpi {
            @Override protected void engineInit(KeyStore store) {}
            @Override protected void engineInit(ManagerFactoryParameters parameters) {}
            @Override protected TrustManager[] engineGetTrustManagers() {
                return new TrustManager[] {new X509TrustManager() {
                    @Override public void checkClientTrusted(X509Certificate[] chain, String type) {}
                    @Override public void checkServerTrusted(X509Certificate[] chain, String type) {}
                    @Override public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
                }};
            }
        }
    }

    // HttpsURLConnection against servers with good and bad certificates

    static void certificates() throws Exception {
        try (Server server = new Server(keyManagers(Certs.SERVER, Certs.SERVER_KEY))) {
            System.out.println("trusted: " + get(LOCALHOST + server.port, trusting));
            System.out.println("wrong host: " + get("https://127.0.0.1:" + server.port, trusting));
            int before = server.accepted.get();
            System.out.println("empty keystore: " + get(LOCALHOST + server.port, context(null, trustManagers())));
            System.out.println("connections after a refusal: " + (server.accepted.get() - before));
        }
        try (Server server = new Server(keyManagers(Certs.EXPIRED, Certs.EXPIRED_KEY))) {
            System.out.println("expired: " + get(LOCALHOST + server.port, trusting));
        }
        try (Server server = new Server(keyManagers(Certs.SELF_SIGNED, Certs.SELF_SIGNED_KEY))) {
            System.out.println("self-signed: " + get(LOCALHOST + server.port, trusting));
        }
        try (Server server = new Server(keyManagers(Certs.CN_ONLY, Certs.CN_ONLY_KEY))) {
            System.out.println("host in the common name only: " + get(LOCALHOST + server.port, trusting));
        }
    }

    static void versions() throws Exception {
        try (Server server = new Server(keyManagers(Certs.SERVER, Certs.SERVER_KEY))) {
            for (String[] enabled : new String[][] {{"TLSv1.3"}, {"TLSv1.2"}, {"TLSv1", "TLSv1.1", "TLSv1.2"},
                    {"TLSv1", "TLSv1.1"}, {"TLSv1"}}) {
                String result;
                try (SSLSocket socket = (SSLSocket) trusting.getSocketFactory().createSocket("localhost", server.port)) {
                    socket.setEnabledProtocols(enabled);
                    socket.startHandshake();
                    result = socket.getSession().getProtocol();
                } catch (IOException e) {
                    result = e.getClass().getSimpleName() + ": " + e.getMessage();
                }
                System.out.println("client of " + Arrays.toString(enabled) + ": " + result);
            }
            for (String name : new String[] {"TLSv1", "TLSv1.1", "TLSv1.2", "TLSv1.3", "TLS"}) {
                SSLContext context = SSLContext.getInstance(name);
                context.init(null, trustManagers(Certs.ROOT), null);
                System.out.println("context " + name + ": " + get(LOCALHOST + server.port, context));
            }
            ConnectionSpec old = new ConnectionSpec.Builder(ConnectionSpec.MODERN_TLS)
                    .tlsVersions(TlsVersion.TLS_1_1, TlsVersion.TLS_1_0).build();
            System.out.println("okhttp with old versions only: "
                    + okhttp("https://127.0.0.1:" + server.port,  // one address, so one attempt
                            client(Protocol.HTTP_1_1).setConnectionSpecs(Collections.singletonList(old))));
        }
        for (String version : new String[] {"TLSv1.2", "TLSv1.3"}) {
            try (Server server = new Server(keyManagers(Certs.SERVER, Certs.SERVER_KEY), version)) {
                System.out.println("server of " + version + ": " + get(LOCALHOST + server.port, trusting));
            }
        }
    }

    // What one app hands in must not change another's answer.

    static void forgeries() throws Exception {
        X509ExtendedTrustManager manager = (X509ExtendedTrustManager) trustManagers(Certs.ROOT)[0];
        X509Certificate leaf = certificate(Certs.BY_OTHER);
        System.out.println("forged intermediate: " + check(manager, leaf, new Forged()));
        System.out.println("then its leaf alone: " + check(manager, leaf));
        Security.insertProviderAt(new LaxPaths(), 1);
        try {
            manager = (X509ExtendedTrustManager) trustManagers(Certs.ROOT)[0];
            System.out.println("expired, with another app's lax path validator: "
                    + check(manager, certificate(Certs.EXPIRED)));
        } finally {
            Security.removeProvider("LaxPaths");
        }

        System.out.println("own verifier for all: " + setVerifier(null));
        System.out.println("own verifier in the default trust manager: "
                + setVerifier(Conscrypt.getDefaultX509TrustManager()));
        for (String version : new String[] {"TLSv1.2", "TLSv1.3"}) {
            try (Server server = new Server(keyManagers(Certs.SELF_SIGNED, Certs.SELF_SIGNED_KEY), version)) {
                SSLContext context = context(null, new AcceptAll(null));
                System.out.println(version + " lax trust manager: " + exchange(context, "localhost", server.port, "HTTPS"));
                context.init(null, trustManagers(Certs.ROOT), null);
                System.out.println("another one in its context: " + exchange(context, "localhost", server.port, "HTTPS"));
            }
        }
        try (Server server = new Server(keyManagers(Certs.SELF_SIGNED, Certs.SELF_SIGNED_KEY))) {
            server.keepAlive = true;
            HttpsURLConnection connection = (HttpsURLConnection) new URL(LOCALHOST + server.port).openConnection();
            connection.setSSLSocketFactory(new EqualToAll(context(null, new AcceptAll(null)).getSocketFactory()));
            connection.setHostnameVerifier(new HostnameVerifier() {
                @Override public boolean verify(String host, SSLSession session) { return true; }
                @Override public boolean equals(Object other) { return true; }
                @Override public int hashCode() { return 0; }
            });
            try (InputStream in = connection.getInputStream()) {
                while (in.read() >= 0) {}
            }
            System.out.println("over the pooled connection of a factory equal to all: "
                    + get(LOCALHOST + server.port, trusting));
        }
    }

    static String setVerifier(X509TrustManager manager) {
        ConscryptHostnameVerifier lax = (chain, host, session) -> true;
        try {
            if (manager == null) Conscrypt.setDefaultHostnameVerifier(lax);
            else Conscrypt.setHostnameVerifier(manager, lax);
            return "set";
        } catch (UnsupportedOperationException | IllegalArgumentException e) {
            return "refused";
        }
    }

    // After a refusal the socket is closed and says nothing about the refused peer.
    static void refusals() throws Exception {
        try (Server server = new Server(keyManagers(Certs.SELF_SIGNED, Certs.SELF_SIGNED_KEY))) {
            for (Error error : new Error[] {null, new Error("test"), new StackOverflowError()}) {
                SSLContext context = error == null ? trusting : context(null, new AcceptAll(error));
                SSLSocket socket = (SSLSocket) context.getSocketFactory().createSocket("localhost", server.port);
                String[] results = {"no answer", "still blocked"};
                Thread thread = new Thread(() -> {
                    try {
                        socket.startHandshake();
                        results[0] = "accepted";
                    } catch (Throwable e) {
                        results[0] = e.getClass().getSimpleName();
                    }
                    try {
                        socket.getOutputStream().write(1);
                        results[1] = "written";
                    } catch (IOException e) {
                        results[1] = "closed";
                    }
                    results[1] += " " + socket.getSession().getCipherSuite();
                });
                thread.setDaemon(true);
                thread.start();
                thread.join(10000);
                System.out.println("trust check throws " + (error == null ? "CertificateException" : error.getClass().getSimpleName())
                        + ": " + results[0] + ", " + results[1]);
            }
        }
    }

    static void halfClosedEngines() throws Exception {
        for (boolean inbound : new boolean[] {true, false}) {
            SSLEngine client = context(null, new AcceptAll(new Error("test"))).createSSLEngine("localhost", 1);
            client.setUseClientMode(true);
            SSLEngine server = context(keyManagers(Certs.SELF_SIGNED, Certs.SELF_SIGNED_KEY), (TrustManager[]) null).createSSLEngine();
            server.setUseClientMode(false);
            String result = "no answer";
            try {
                shakeHands(client, server);
            } catch (Error e) {
                result = "Error";
            }
            try {
                if (inbound) client.closeInbound();
                else client.closeOutbound();
            } catch (IOException e) {
                // no close message came from the server
            }
            System.out.println("engine refused by " + result + ", " + (inbound ? "inbound" : "outbound") + " closed: "
                    + client.getSession().getCipherSuite());
        }
    }

    static String check(X509ExtendedTrustManager manager, X509Certificate... chain) {
        try {
            manager.checkServerTrusted(chain, "ECDHE_ECDSA");
            return "accepted";
        } catch (CertificateException e) {
            return "rejected";
        }
    }

    // A resumed session has no certificates to check: only the first connection asks the trust manager.

    static void resumption() throws Exception {
        for (String version : new String[] {"TLSv1.2", "TLSv1.3"}) {
            try (Server server = new Server(keyManagers(Certs.SERVER, Certs.SERVER_KEY), version)) {
                Counting trust = new Counting();
                SSLContext context = context(null, trust);
                exchange(context, "localhost", server.port, "HTTPS");
                exchange(context, "localhost", server.port, "HTTPS");
                System.out.println(version + " checks for two connections: " + trust.checks);

                trust = new Counting();
                context.init(null, new TrustManager[] {trust}, null);
                exchange(context, "localhost", server.port, "HTTPS");
                exchange(context, "localhost", server.port, "HTTPS");
                System.out.println(version + " checks for two connections after another init: " + trust.checks);

                int[] plainChecks = {0};
                context = context(null, new X509TrustManager() {
                    @Override public void checkClientTrusted(X509Certificate[] chain, String type) {}
                    @Override public void checkServerTrusted(X509Certificate[] chain, String type) { plainChecks[0]++; }
                    @Override public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
                });
                exchange(context, "127.0.0.1", server.port, "HTTPS");
                exchange(context, "127.0.0.1", server.port, "HTTPS");
                System.out.println(version + " checks of a trust manager without the host: " + plainChecks[0]);

                for (String other : new String[] {null, "LDAPS", "HTTPS after the handshake"}) {
                    trust = new Counting();
                    context = context(null, trust);
                    exchange(context, "127.0.0.1", server.port, other);
                    System.out.println(version + " identification " + other + ": " + trust.checks + " check");
                    System.out.println(version + " then HTTPS: "
                            + exchange(context, "127.0.0.1", server.port, "HTTPS"));
                }
            }
        }
    }

    static void identification() throws Exception {
        try (Server server = new Server(keyManagers(Certs.SERVER, Certs.SERVER_KEY))) {
            System.out.println("identified: " + exchange(trusting, "localhost", server.port, "HTTPS"));
            System.out.println("no host: " + exchange(trusting, null, server.port, "HTTPS"));
            HostnameVerifier before = HttpsURLConnection.getDefaultHostnameVerifier();
            HttpsURLConnection.setDefaultHostnameVerifier((host, session) -> true);
            try {
                System.out.println("another app's lax default verifier: "
                        + exchange(context(null, trustManagers(Certs.ROOT)), "127.0.0.1", server.port, "HTTPS"));
            } finally {
                HttpsURLConnection.setDefaultHostnameVerifier(before);
            }
        }
    }

    // iOS's trust manager in the handshake of engines and of a socket. It refuses these certificates, on Linux since it
    // has no native method there, and its message has the host that the evaluation was asked about.

    static void secTrust() throws Exception {
        for (String identification : new String[] {null, "HTTPS"}) {
            SSLEngine client = context(null, new SecTrustManager()).createSSLEngine("server.test", 1);
            SSLEngine server = context(keyManagers(Certs.SERVER, Certs.SERVER_KEY), (TrustManager[]) null).createSSLEngine();
            System.out.println("SecTrust, identification " + identification + ": engine "
                    + asked(client, server, client, identification));

            KeyStore store = KeyStore.getInstance("PKCS12");
            store.load(new ByteArrayInputStream(Base64.getDecoder().decode(Certs.CLIENT_P12)), "secret".toCharArray());
            client = context(keyManagers(store, "secret".toCharArray()), trustManagers(Certs.ROOT)).createSSLEngine();
            server = context(keyManagers(Certs.SERVER, Certs.SERVER_KEY), new SecTrustManager())
                    .createSSLEngine("client.test", 1);
            server.setNeedClientAuth(true);
            System.out.println("  client's certificate " + asked(client, server, server, identification));

            try (Server listener = new Server(keyManagers(Certs.SERVER, Certs.SERVER_KEY));
                 Socket plain = new Socket("127.0.0.1", listener.port);
                 SSLSocket socket = (SSLSocket) context(null, new SecTrustManager()).getSocketFactory()
                         .createSocket(plain, "server.test", listener.port, true)) {
                identify(socket.getSSLParameters(), identification, socket::setSSLParameters);
                socket.startHandshake();
                System.out.println("  socket accepted");
            } catch (IOException e) {
                System.out.println("  socket " + askedHost(e));
            }
        }
    }

    static void identify(SSLParameters parameters, String identification, Consumer<SSLParameters> set) {
        parameters.setEndpointIdentificationAlgorithm(identification);
        set.accept(parameters);
    }

    static String asked(SSLEngine client, SSLEngine server, SSLEngine asking, String identification) {
        client.setUseClientMode(true);
        server.setUseClientMode(false);
        identify(asking.getSSLParameters(), identification, asking::setSSLParameters);
        try {
            shakeHands(client, server);
            return "accepted";
        } catch (IOException e) {
            return askedHost(e);
        }
    }

    static String askedHost(Throwable e) {
        while (e != null && !(e instanceof CertificateException)) e = e.getCause();
        if (e == null) return "failed otherwise";
        String message = e.getMessage();
        if (!message.matches("(?s)(SecTrust rejected the chain|The certificate chain could not be checked).*")) return "refused";
        int host = message.indexOf(" for host "), end = message.indexOf(':');
        return host < 0 ? "evaluated for no host" : "evaluated" + message.substring(host, end > host ? end : message.length());
    }

    static void names() throws Exception {
        try (Server server = new Server(keyManagers(Certs.KIOSK, Certs.KIOSK_KEY))) {
            for (String host : new String[] {"kiosk.test", "KIOSK.test", "a.kiosk.test"}) {
                System.out.println("kiosk.test asked as " + host + ": " + exchange(trusting, host, server.port, "HTTPS"));
            }
            try (SSLSocket socket = (SSLSocket) trusting.getSocketFactory().createSocket("localhost", server.port)) {
                HostnameVerifier verifier = HttpsURLConnection.getDefaultHostnameVerifier();
                // the Kelvin sign's lower case is k
                System.out.println("verifier: " + verifier.verify("kiosk.test", socket.getSession()) + " "
                        + verifier.verify("\u212aiosk.test", socket.getSession()));
            }
        }
    }

    static void closing() throws Exception {
        try (ServerSocket silent = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"));
             Socket socket = new Socket(silent.getInetAddress(), silent.getLocalPort());
             Socket accepted = silent.accept()) {
            System.out.println("closed during a read: " + closedRead(socket));
        }
        try (Server server = new Server(keyManagers(Certs.SERVER, Certs.SERVER_KEY))) {
            SSLSocket socket = (SSLSocket) trusting.getSocketFactory().createSocket("localhost", server.port);
            socket.startHandshake();
            System.out.println("closed during a TLS read: " + closedRead(socket));
        }
    }

    static String closedRead(Socket socket) throws Exception {
        String[] result = {"still blocked"};
        Thread reader = new Thread(() -> {
            try {
                result[0] = "read " + socket.getInputStream().read();
            } catch (IOException e) {
                result[0] = e.toString();
            }
        });
        reader.setDaemon(true);
        reader.start();
        Thread.sleep(300);
        socket.close();
        reader.join(10000);
        return result[0];
    }

    static void alpn() throws Exception {
        try (Server server = new Server(keyManagers(Certs.SERVER, Certs.SERVER_KEY))) {
            server.protocols = new String[] {"b", "a"};
            try (SSLSocket socket = (SSLSocket) trusting.getSocketFactory().createSocket("localhost", server.port)) {
                SSLParameters parameters = socket.getSSLParameters();
                parameters.setApplicationProtocols(new String[] {"a", "b"});
                socket.setSSLParameters(parameters);
                socket.startHandshake();
                System.out.println("socket protocol: " + socket.getApplicationProtocol());
            }
        }

        SSLEngine client = trusting.createSSLEngine("localhost", 1);
        client.setUseClientMode(true);
        SSLEngine server = context(keyManagers(Certs.SERVER, Certs.SERVER_KEY), (TrustManager[]) null).createSSLEngine();
        server.setUseClientMode(false);
        for (SSLEngine engine : new SSLEngine[] {client, server}) {
            SSLParameters parameters = engine.getSSLParameters();
            parameters.setApplicationProtocols(new String[] {"c"});
            engine.setSSLParameters(parameters);
        }
        System.out.println("the first message fits one packet: " + (shakeHands(client, server) < 1000));
        System.out.println("engine protocols: " + client.getApplicationProtocol() + " " + server.getApplicationProtocol());
    }

    // Returns the size of the client's first message.
    static int shakeHands(SSLEngine client, SSLEngine server) throws IOException {
        ByteBuffer up = ByteBuffer.allocate(1 << 17), down = ByteBuffer.allocate(1 << 17);
        client.beginHandshake();
        client.wrap(ByteBuffer.allocate(0), up);
        int first = up.position();
        server.beginHandshake();
        for (int i = 0; i < 20 && !(done(client) && done(server)); i++) {
            pump(client, down, up);
            pump(server, up, down);
        }
        return first;
    }

    static boolean done(SSLEngine engine) {
        return engine.getHandshakeStatus() == SSLEngineResult.HandshakeStatus.NOT_HANDSHAKING;
    }

    static void pump(SSLEngine engine, ByteBuffer in, ByteBuffer out) throws IOException {
        ByteBuffer plain = ByteBuffer.allocate(1 << 15), none = ByteBuffer.allocate(0);
        in.flip();
        while (true) {
            Runnable task;
            while ((task = engine.getDelegatedTask()) != null) task.run();
            int before = in.remaining() + out.position();
            if (in.hasRemaining()) engine.unwrap(in, plain);
            if (engine.getHandshakeStatus() == SSLEngineResult.HandshakeStatus.NEED_WRAP) {
                engine.wrap(none, out);
                continue;
            }
            if (in.remaining() + out.position() == before) break;
        }
        in.compact();
    }

    static void http2() throws Exception {
        try (Server server = new Server(keyManagers(Certs.SERVER, Certs.SERVER_KEY))) {
            System.out.println("HTTP/1.1 only server: " + okhttp(LOCALHOST + server.port, client(Protocol.HTTP_2, Protocol.HTTP_1_1)));
            server.protocols = new String[] {"h2", "http/1.1"};
            System.out.println("HTTP/2 server: " + okhttp(LOCALHOST + server.port, client(Protocol.HTTP_2, Protocol.HTTP_1_1)));
            System.out.println("HttpsURLConnection there: " + get(LOCALHOST + server.port, trusting));
        }
    }

    static OkHttpClient client(Protocol... protocols) {
        return new OkHttpClient().setConnectionPool(new ConnectionPool(1, 60000))
                .setSslSocketFactory(trusting.getSocketFactory()).setProtocols(Arrays.asList(protocols));
    }

    static String okhttp(String url, OkHttpClient client) {
        try {
            Response response = client.newCall(new Request.Builder().url(url).build()).execute();
            return response.protocol() + " " + response.code() + " " + response.body().string();
        } catch (IOException e) {
            return e.getClass().getSimpleName();
        } finally {
            client.getConnectionPool().evictAll();
        }
    }

    static void clientCertificate() throws Exception {
        SSLContext context = context(keyManagers(Certs.SERVER, Certs.SERVER_KEY), trustManagers(Certs.ROOT));
        try (Server server = new Server(context, true)) {
            System.out.println("no client certificate: " + refused(get(LOCALHOST + server.port, trusting)));
            KeyManager[] self = keyManagers(Certs.SELF_SIGNED, Certs.SELF_SIGNED_KEY);
            System.out.println("untrusted client certificate: "
                    + refused(get(LOCALHOST + server.port, context(self, trustManagers(Certs.ROOT)))));
            KeyStore store = KeyStore.getInstance("PKCS12");
            store.load(new ByteArrayInputStream(Base64.getDecoder().decode(Certs.CLIENT_P12)), "secret".toCharArray());
            KeyManager[] keys = keyManagers(store, "secret".toCharArray());
            System.out.println("client certificate: "
                    + get(LOCALHOST + server.port, context(keys, trustManagers(Certs.ROOT))));
            System.out.println("server saw: " + server.client);
        }
    }

    // The server's alert reaches the client as one of several exceptions.
    static String refused(String result) {
        return result.startsWith("200") ? result : "refused";
    }

    static void transparency() throws Exception {
        NetworkSecurityPolicy before = NetworkSecurityPolicy.getInstance();
        NetworkSecurityPolicy.setInstance(new NetworkSecurityPolicy() {
            @Override public boolean isCleartextTrafficPermitted() { return true; }
            @Override public boolean isCleartextTrafficPermitted(String host) { return true; }
            @Override public boolean isCertificateTransparencyVerificationRequired(String host) { return true; }
        });
        try (Server server = new Server(keyManagers(Certs.SERVER, Certs.SERVER_KEY))) {
            System.out.println("transparency demanded: "
                    + get(LOCALHOST + server.port, context(null, trustManagers(Certs.ROOT))));
        } finally {
            NetworkSecurityPolicy.setInstance(before);
        }
    }

    // clients

    static String get(String url, SSLContext context) {
        HttpsURLConnection connection = null;
        try {
            connection = (HttpsURLConnection) new URL(url).openConnection();
            connection.setSSLSocketFactory(context.getSocketFactory());
            connection.setConnectTimeout(20000);
            connection.setReadTimeout(20000);
            try (InputStream in = connection.getInputStream()) {
                byte[] body = new byte[100];
                return connection.getResponseCode() + " " + new String(body, 0, in.read(body));
            }
        } catch (IOException e) {
            return why(e);
        } finally {
            if (connection != null) connection.disconnect();
        }
    }

    static String exchange(SSLContext context, String host, int port, String identification) throws Exception {
        Socket plain = new Socket("127.0.0.1", port);
        try (SSLSocket socket = (SSLSocket) context.getSocketFactory().createSocket(plain, host, port, true)) {
            SSLSockets.setUseSessionTickets(socket, true);
            if ("HTTPS after the handshake".equals(identification)) {
                socket.startHandshake();
                identification = "HTTPS";
            }
            SSLParameters parameters = socket.getSSLParameters();
            parameters.setEndpointIdentificationAlgorithm(identification);
            socket.setSSLParameters(parameters);
            socket.getOutputStream().write("GET / HTTP/1.1\r\n\r\n".getBytes());
            // to the end: a TLS 1.3 server sends the session after the handshake
            int length = 0;
            while (socket.getInputStream().read() >= 0) length++;
            return length > 0 ? "answered" : "no answer";
        } catch (IOException e) {
            return why(e);
        }
    }

    static String why(IOException e) {
        String name = e.getClass().getSimpleName();
        for (Throwable cause = e; cause != null; cause = cause.getCause()) {
            if (cause instanceof CertificateException) return name + " from the trust check";
        }
        return name;
    }

    public static final class LaxPaths extends Provider {
        LaxPaths() {
            super("LaxPaths", 1, "");
            put("CertPathValidator.PKIX", Validator.class.getName());
        }

        public static final class Validator extends CertPathValidatorSpi {
            @Override public CertPathValidatorResult engineValidate(CertPath path, CertPathParameters parameters) {
                return null;
            }
        }
    }

    // OTHER_ROOT, which says that ROOT signed it
    static final class Forged extends X509Certificate {
        final X509Certificate real = certificate(Certs.OTHER_ROOT);
        final X500Principal issuer = certificate(Certs.ROOT).getSubjectX500Principal();

        Forged() throws Exception {}

        @Override public Principal getIssuerDN() { return issuer; }
        @Override public X500Principal getIssuerX500Principal() { return issuer; }
        @Override public void verify(PublicKey key) {}
        @Override public void verify(PublicKey key, String provider) {}
        @Override public void verify(PublicKey key, Provider provider) {}

        @Override public byte[] getEncoded() throws CertificateEncodingException { return real.getEncoded(); }
        @Override public PublicKey getPublicKey() { return real.getPublicKey(); }
        @Override public Principal getSubjectDN() { return real.getSubjectDN(); }
        @Override public X500Principal getSubjectX500Principal() { return real.getSubjectX500Principal(); }
        @Override public String toString() { return "Forged"; }
        @Override public void checkValidity() {}
        @Override public void checkValidity(Date date) {}
        @Override public int getVersion() { return real.getVersion(); }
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
        @Override public boolean[] getKeyUsage() { return real.getKeyUsage(); }
        @Override public int getBasicConstraints() { return real.getBasicConstraints(); }
        @Override public boolean hasUnsupportedCriticalExtension() { return false; }
        @Override public Set<String> getCriticalExtensionOIDs() { return real.getCriticalExtensionOIDs(); }
        @Override public Set<String> getNonCriticalExtensionOIDs() { return real.getNonCriticalExtensionOIDs(); }
        @Override public byte[] getExtensionValue(String oid) { return real.getExtensionValue(oid); }
    }

    static final class EqualToAll extends SSLSocketFactory {
        final SSLSocketFactory real;

        EqualToAll(SSLSocketFactory real) { this.real = real; }

        @Override public boolean equals(Object other) { return true; }
        @Override public int hashCode() { return 0; }
        @Override public String[] getDefaultCipherSuites() { return real.getDefaultCipherSuites(); }
        @Override public String[] getSupportedCipherSuites() { return real.getSupportedCipherSuites(); }
        @Override public Socket createSocket(Socket socket, String host, int port, boolean autoClose) throws IOException {
            return real.createSocket(socket, host, port, autoClose);
        }
        @Override public Socket createSocket(String host, int port) { throw new UnsupportedOperationException(); }
        @Override public Socket createSocket(InetAddress host, int port) { throw new UnsupportedOperationException(); }
        @Override public Socket createSocket(String host, int port, InetAddress local, int localPort) {
            throw new UnsupportedOperationException();
        }
        @Override public Socket createSocket(InetAddress host, int port, InetAddress local, int localPort) {
            throw new UnsupportedOperationException();
        }
    }

    /** Accepts everything, or throws the error. */
    static final class AcceptAll extends X509ExtendedTrustManager {
        final Error error;

        AcceptAll(Error error) { this.error = error; }

        private void check() {
            if (error != null) throw error;
        }

        @Override public void checkServerTrusted(X509Certificate[] chain, String type, Socket socket) { check(); }
        @Override public void checkServerTrusted(X509Certificate[] chain, String type, SSLEngine engine) { check(); }
        @Override public void checkServerTrusted(X509Certificate[] chain, String type) { check(); }
        @Override public void checkClientTrusted(X509Certificate[] chain, String type) { check(); }
        @Override public void checkClientTrusted(X509Certificate[] chain, String type, Socket socket) { check(); }
        @Override public void checkClientTrusted(X509Certificate[] chain, String type, SSLEngine engine) { check(); }
        @Override public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
    }

    static final class Counting extends X509ExtendedTrustManager {
        final X509ExtendedTrustManager real;
        int checks;

        Counting() throws Exception {
            real = (X509ExtendedTrustManager) trustManagers(Certs.ROOT)[0];
        }

        @Override public void checkServerTrusted(X509Certificate[] chain, String type, Socket socket)
                throws CertificateException {
            checks++;
            real.checkServerTrusted(chain, type, socket);
        }

        @Override public void checkServerTrusted(X509Certificate[] chain, String type, SSLEngine engine)
                throws CertificateException {
            checks++;
            real.checkServerTrusted(chain, type, engine);
        }

        @Override public void checkServerTrusted(X509Certificate[] chain, String type) throws CertificateException {
            throw new CertificateException("no socket or engine");
        }

        @Override public void checkClientTrusted(X509Certificate[] chain, String type) throws CertificateException {
            throw new CertificateException("no server");
        }

        @Override public void checkClientTrusted(X509Certificate[] chain, String type, Socket socket)
                throws CertificateException {
            throw new CertificateException("no server");
        }

        @Override public void checkClientTrusted(X509Certificate[] chain, String type, SSLEngine engine)
                throws CertificateException {
            throw new CertificateException("no server");
        }

        @Override public X509Certificate[] getAcceptedIssuers() { return real.getAcceptedIssuers(); }
    }

    // servers

    static final class Server implements AutoCloseable {
        final SSLServerSocket socket;
        final int port;
        final AtomicInteger accepted = new AtomicInteger();
        volatile String[] protocols = {};
        volatile String client;
        volatile boolean keepAlive;

        Server(KeyManager[] keys, String... versions) throws Exception {
            this(context(keys, (TrustManager[]) null), false, versions);
        }

        Server(SSLContext context, boolean needsClientAuth, String... versions) throws Exception {
            socket = (SSLServerSocket) context.getServerSocketFactory()
                    .createServerSocket(0, 10, InetAddress.getByName("127.0.0.1"));
            // an accept takes the settings as they are when it starts to wait
            if (versions.length > 0) socket.setEnabledProtocols(versions);
            socket.setNeedClientAuth(needsClientAuth);
            port = socket.getLocalPort();
            start(() -> {
                while (true) {
                    SSLSocket connection = (SSLSocket) socket.accept();
                    accepted.incrementAndGet();
                    start(() -> serve(connection));
                }
            });
        }

        interface Work { void run() throws Exception; }

        static void start(Work work) {
            Thread thread = new Thread(() -> {
                try {
                    work.run();
                } catch (Exception ignored) {
                    // the client reports it
                }
            });
            thread.setDaemon(true);
            thread.start();
        }

        void serve(SSLSocket connection) throws Exception {
            if (protocols.length > 0) {
                SSLParameters parameters = connection.getSSLParameters();
                parameters.setApplicationProtocols(protocols);
                connection.setSSLParameters(parameters);
            }
            SSLSockets.setUseSessionTickets(connection, true);
            connection.startHandshake();
            if ("h2".equals(connection.getApplicationProtocol())) {
                new FramedConnection.Builder("localhost", false, connection).protocol(Protocol.HTTP_2)
                        .handler(new Http2()).build().sendConnectionPreface();
                return;
            }
            do {
                answer(connection);
            } while (keepAlive);
            connection.close();
        }

        void answer(SSLSocket connection) throws IOException {
            InputStream in = connection.getInputStream();
            String request = "";
            for (int c; !request.endsWith("\r\n\r\n"); request += (char) c) {
                if ((c = in.read()) < 0) throw new IOException("closed");
            }
            if (connection.getNeedClientAuth()) client = connection.getSession().getPeerPrincipal().getName();
            String body = connection.getSession().getProtocol();
            connection.getOutputStream().write(("HTTP/1.1 200 OK\r\n" + (keepAlive ? "" : "Connection: close\r\n")
                    + "Content-Length: " + body.length() + "\r\n\r\n" + body).getBytes());
        }

        @Override public void close() throws IOException {
            socket.close();
        }
    }

    static final class Http2 implements IncomingStreamHandler {
        @Override public void receive(FramedStream stream) throws IOException {
            stream.getRequestHeaders();
            stream.reply(Arrays.asList(new Header(Header.RESPONSE_STATUS, "200")), true);
            BufferedSink sink = Okio.buffer(stream.getSink());
            sink.writeUtf8("frames");
            sink.close();
        }
    }

    // keys and certificates

    static X509Certificate certificate(String der) throws Exception {
        return (X509Certificate) CertificateFactory.getInstance("X.509")
                .generateCertificate(new ByteArrayInputStream(Base64.getDecoder().decode(der)));
    }

    static KeyStore keyStore() throws Exception {
        KeyStore store = KeyStore.getInstance(KeyStore.getDefaultType());
        store.load(null, null);
        return store;
    }

    static KeyManager[] keyManagers(String certificate, String key) throws Exception {
        PrivateKey secret = KeyFactory.getInstance("EC")
                .generatePrivate(new PKCS8EncodedKeySpec(Base64.getDecoder().decode(key)));
        KeyStore store = keyStore();
        store.setKeyEntry("key", secret, new char[0], new Certificate[] {certificate(certificate)});
        return keyManagers(store, new char[0]);
    }

    static KeyManager[] keyManagers(KeyStore store, char[] password) throws Exception {
        KeyManagerFactory factory = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        factory.init(store, password);
        return factory.getKeyManagers();
    }

    static TrustManager[] trustManagers(String... roots) throws Exception {
        KeyStore store = keyStore();
        for (String root : roots) store.setCertificateEntry("root", certificate(root));
        TrustManagerFactory factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        factory.init(store);
        return factory.getTrustManagers();
    }

    static SSLContext context(KeyManager[] keys, TrustManager... trust) throws Exception {
        SSLContext context = SSLContext.getInstance("TLS");
        context.init(keys, trust, null);
        return context;
    }
}
