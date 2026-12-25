// SPDX-License-Identifier: MIT
import android.net.ssl.SSLSockets;

import com.android.org.conscrypt.ConscryptX509TrustManager;

import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URL;
import java.security.KeyStore;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicInteger;
import javax.net.ssl.HostnameVerifier;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManager;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509ExtendedTrustManager;
import javax.net.ssl.X509TrustManager;

public class Main {
    static final SSLSocketFactory DEFAULT = (SSLSocketFactory) SSLSocketFactory.getDefault();
    static final String[] HOSTS = {
        "cloudflare-dns.com", "CloudFlare-DNS.com", "a.cloudflare-dns.com", "a.b.cloudflare-dns.com", "other.invalid",
        "cloudflare-dns.com.other.invalid", "xcloudflare-dns.com", "com",
        "1.1.1.1", "1.0.0.1", "1.1.1.2", "1.1.1.1.", "16843009", "0x1010101",
        "2606:4700:4700::1111", "2606:4700:4700::1112", "[::1]", "::1",
        "::ffff:1.1.1.1", "2606:4700:4700::1111%en0",
        "cloudflare-dns.com.", ".cloudflare-dns.com", "a..cloudflare-dns.com", "*.cloudflare-dns.com", "*", "*.com",
        "cloudflare-dns.com\0.other.invalid", "cloudflare-dns.com:443",
        "cloudflare-dn\u017f.com", "cloudf\u2113are-dns.com", "cl\u00f6udflare-dns.com", "cloudflare\u3002dns.com",
    };

    public static void main(String[] args) throws Exception {
        for (String host : HOSTS) {
            System.out.println(words(host) + ": " + handshake(DEFAULT, host, "HTTPS"));
        }
        for (String host : new String[] {
                "cloudflare-dns.com", "other.invalid", "1.1.1.2", "[::1]", "*", "cloudflare-dns.com\0.other.invalid"}) {
            System.out.println(words(host) + " without identification: " + handshake(DEFAULT, host, null)
                    + ", with another kind: " + handshake(DEFAULT, host, "LDAPS"));
        }
        TrustManagerFactory platform = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        platform.init((KeyStore) null);
        X509TrustManager real = (X509TrustManager) platform.getTrustManagers()[0];
        SSLContext context = SSLContext.getInstance("TLS");
        context.init(null, new TrustManager[] {new X509TrustManager() {
            @Override public void checkClientTrusted(X509Certificate[] chain, String type) throws CertificateException {
                real.checkClientTrusted(chain, type);
            }
            @Override public void checkServerTrusted(X509Certificate[] chain, String type) throws CertificateException {
                real.checkServerTrusted(chain, type);
            }
            @Override public X509Certificate[] getAcceptedIssuers() { return real.getAcceptedIssuers(); }
        }}, null);
        System.out.println("an app's trust manager that asks the platform's: "
                + handshake(context.getSocketFactory(), "cloudflare-dns.com", "HTTPS"));
        hostArgument((X509ExtendedTrustManager) real);
        for (String version : new String[] {"TLSv1.2", "TLSv1.3"}) resumption((X509ExtendedTrustManager) real, version);
        connections();
        System.out.println("done");
    }

    static String words(String host) {
        StringBuilder name = new StringBuilder("'");
        for (char c : host.toCharArray()) name.append(c < ' ' || c > '~' ? String.format("<%x>", (int) c) : "" + c);
        return name.append("'").toString();
    }

    /** The overloads that X509TrustManagerExtensions calls. */
    static void hostArgument(X509ExtendedTrustManager real) throws Exception {
        Counting trust = new Counting(real);
        SSLContext context = SSLContext.getInstance("TLS");
        context.init(null, new TrustManager[] {trust}, null);
        handshake(context.getSocketFactory(), "cloudflare-dns.com", "HTTPS");
        ConscryptX509TrustManager platform = (ConscryptX509TrustManager) real;
        for (String host : new String[] {"cloudflare-dns.com", "other.invalid", ".", null}) {
            String result;
            try {
                result = platform.checkServerTrusted(trust.chain, "ECDHE_ECDSA", host).get(0).equals(trust.chain[0])
                        + ", " + platform.checkServerTrusted(trust.chain, null, null, "ECDHE_ECDSA", host).get(0)
                                .equals(trust.chain[0]);
            } catch (CertificateException e) {
                result = "rejected";
            }
            System.out.println("chain with the argument " + host + " gives the leaf: " + result);
        }
    }

    static final int TRIES = 8;

    static void resumption(X509ExtendedTrustManager real, String version) throws Exception {
        Counting trust = new Counting(real);
        SSLContext context = SSLContext.getInstance("TLS");
        context.init(null, new TrustManager[] {trust}, null);
        SSLSocketFactory factory = context.getSocketFactory();
        String first = exchange(factory, "other.invalid", null, version);
        // Not every machine behind the address knows the session.
        boolean resumed = false;
        for (int i = 0; i < TRIES && !resumed; i++) {
            int before = trust.checks;
            resumed = exchange(factory, "other.invalid", null, version).equals("accepted") && trust.checks == before;
        }
        Set<String> identified = new TreeSet<>();
        for (int i = 0; i < TRIES; i++) identified.add(exchange(factory, "other.invalid", "HTTPS", version));
        System.out.println(version + " without identification: " + first + ", resumed: " + resumed
                + "; then with it: " + identified);
    }

    static void connections() throws Exception {
        try (Tunnel tunnel = new Tunnel()) {
            HostnameVerifier yes = (host, session) -> {
                System.out.println("  the app's verifier is asked about " + host);
                return true;
            };
            System.out.println("connection to its name: " + connect(tunnel, "cloudflare-dns.com", null));
            System.out.println("to another name: " + connect(tunnel, "other.invalid", null));
            System.out.println("to another address: " + connect(tunnel, "1.1.1.2", null));
            System.out.println("to another name, verifier says yes: " + connect(tunnel, "other.invalid", yes));
            int before = tunnel.connects.get();
            System.out.println("the same again: " + connect(tunnel, "other.invalid", yes)
                    + ", new connections: " + (tunnel.connects.get() - before));
            System.out.println("the same with the default verifier: " + connect(tunnel, "other.invalid", null)
                    + ", new connections: " + (tunnel.connects.get() - before));
            System.out.println("to another address, verifier says yes: " + connect(tunnel, "1.1.1.2", yes));
            System.out.println("to its name, verifier says no: "
                    + connect(tunnel, "cloudflare-dns.com", (host, session) -> false));
        }
    }

    static String connect(Tunnel tunnel, String host, HostnameVerifier verifier) throws Exception {
        HttpsURLConnection connection =
                (HttpsURLConnection) new URL("https://" + host + "/").openConnection(tunnel.proxy());
        if (verifier != null) connection.setHostnameVerifier(verifier);
        connection.setInstanceFollowRedirects(false);
        connection.setConnectTimeout(20000);
        connection.setReadTimeout(20000);
        try {
            int status = connection.getResponseCode();
            // to the end and without disconnect(): the connection goes to the pool
            try (InputStream in = status < 400 ? connection.getInputStream() : connection.getErrorStream()) {
                while (in != null && in.read() >= 0) {}
            }
            return status > 0 ? "answered" : "no answer";
        } catch (IOException e) {
            return e.getClass().getSimpleName();
        }
    }

    /** An HTTP proxy that takes every CONNECT to 1.1.1.1. */
    static final class Tunnel implements Closeable {
        final ServerSocket server = new ServerSocket(0, 50, java.net.InetAddress.getByName("127.0.0.1"));
        final List<Socket> sockets = new ArrayList<>();
        final List<Thread> threads = new ArrayList<>();
        final AtomicInteger connects = new AtomicInteger();
        boolean closed;

        Tunnel() throws IOException {
            start(() -> {
                while (true) {
                    Socket client = keep(server.accept());
                    start(() -> serve(client));
                }
            });
        }

        Proxy proxy() {
            return new Proxy(Proxy.Type.HTTP, new InetSocketAddress("127.0.0.1", server.getLocalPort()));
        }

        void serve(Socket client) throws IOException {
            InputStream in = client.getInputStream();
            for (int ends = 0; ends < 2;) {
                int c = in.read();
                if (c < 0) return;
                if (c == '\n') ends++;
                else if (c != '\r') ends = 0;
            }
            connects.incrementAndGet();
            Socket target = keep(new Socket("1.1.1.1", 443));
            client.getOutputStream().write("HTTP/1.1 200 OK\r\n\r\n".getBytes());
            start(() -> copy(target, client));
            copy(client, target);
        }

        static void copy(Socket from, Socket to) throws IOException {
            byte[] buffer = new byte[8192];
            InputStream in = from.getInputStream();
            OutputStream out = to.getOutputStream();
            try {
                for (int n; (n = in.read(buffer)) >= 0;) out.write(buffer, 0, n);
            } finally {
                from.close();
                to.close();
            }
        }

        interface Work {
            void run() throws IOException;
        }

        synchronized Socket keep(Socket socket) throws IOException {
            sockets.add(socket);
            if (closed) socket.close();
            return socket;
        }

        synchronized void start(Work work) {
            Thread thread = new Thread(() -> {
                try {
                    work.run();
                } catch (IOException ended) {
                }
            });
            threads.add(thread);
            thread.start();
        }

        @Override public void close() throws IOException {
            synchronized (this) {
                closed = true;
                server.close();
                for (Socket socket : sockets) socket.close();
            }
            for (int i = 0; ; i++) {
                Thread thread;
                synchronized (this) {
                    if (i == threads.size()) return;
                    thread = threads.get(i);
                }
                try {
                    thread.join();
                } catch (InterruptedException e) {
                    throw new AssertionError(e);
                }
            }
        }
    }

    static final class Counting extends X509ExtendedTrustManager {
        final X509ExtendedTrustManager real;
        X509Certificate[] chain;
        int checks;

        Counting(X509ExtendedTrustManager real) {
            this.real = real;
        }

        @Override public void checkServerTrusted(X509Certificate[] chain, String type, SSLEngine engine)
                throws CertificateException {
            checks++;
            this.chain = chain;
            real.checkServerTrusted(chain, type, engine);
        }
        @Override public void checkServerTrusted(X509Certificate[] chain, String type, Socket socket)
                throws CertificateException {
            checks++;
            this.chain = chain;
            real.checkServerTrusted(chain, type, socket);
        }
        @Override public void checkServerTrusted(X509Certificate[] chain, String type) { throw new AssertionError(); }
        @Override public void checkClientTrusted(X509Certificate[] chain, String type) { throw new AssertionError(); }
        @Override public void checkClientTrusted(X509Certificate[] chain, String type, SSLEngine engine) {
            throw new AssertionError();
        }
        @Override public void checkClientTrusted(X509Certificate[] chain, String type, Socket socket) {
            throw new AssertionError();
        }
        @Override public X509Certificate[] getAcceptedIssuers() { return real.getAcceptedIssuers(); }
    }

    static String handshake(SSLSocketFactory factory, String host, String identification) throws Exception {
        return exchange(factory, host, identification, null);
    }

    /** Only a handshake unless there is a version. */
    static String exchange(SSLSocketFactory factory, String host, String identification, String version)
            throws Exception {
        try (Socket plain = new Socket("1.1.1.1", 443);
             SSLSocket socket = (SSLSocket) factory.createSocket(plain, host, 443, true)) {
            socket.setSoTimeout(20000);
            SSLParameters parameters = socket.getSSLParameters();
            parameters.setEndpointIdentificationAlgorithm(identification);
            socket.setSSLParameters(parameters);
            if (version != null) {
                SSLSockets.setUseSessionTickets(socket, true);
                socket.setEnabledProtocols(new String[] {version});
            }
            socket.startHandshake();
            if (version != null) {
                socket.getOutputStream().write(("GET / HTTP/1.1\r\nHost: " + host
                        + "\r\nConnection: close\r\n\r\n").getBytes());
                // to the end: a TLS 1.3 server sends the session after the handshake
                while (socket.getInputStream().read() >= 0) {}
            }
            return "accepted";
        } catch (IOException e) {
            for (Throwable cause = e; cause != null; cause = cause.getCause()) {
                if (cause instanceof CertificateException) return "rejected";
            }
            return e.toString();
        } catch (RuntimeException e) {
            return e.toString();
        }
    }
}
