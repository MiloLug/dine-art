// SPDX-License-Identifier: MIT
import java.io.IOException;
import java.lang.reflect.Field;
import java.net.InetAddress;
import java.net.Socket;
import java.security.Provider;
import java.security.Security;
import javax.net.SocketFactory;
import javax.net.ssl.HostnameVerifier;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocketFactory;
import libcore.net.NetworkSecurityPolicy;

public class Main extends TwoRuns {
    public static void main(String[] args) throws Exception {
        begin("tls", app -> {});
        field(); // first: before anything has asked for the default
        shared();
        end();
    }

    static final class Own extends SSLSocketFactory {
        @Override public String[] getDefaultCipherSuites() {
            return new String[0];
        }
        @Override public String[] getSupportedCipherSuites() {
            return new String[0];
        }
        @Override public Socket createSocket(Socket socket, String host, int port, boolean autoClose) throws IOException {
            throw new IOException();
        }
        @Override public Socket createSocket(String host, int port) throws IOException {
            throw new IOException();
        }
        @Override public Socket createSocket(InetAddress host, int port) throws IOException {
            throw new IOException();
        }
        @Override public Socket createSocket(String host, int port, InetAddress local, int localPort) throws IOException {
            throw new IOException();
        }
        @Override public Socket createSocket(InetAddress host, int port, InetAddress local, int localPort) throws IOException {
            throw new IOException();
        }
    }

    static void field() throws Exception {
        twoNew();
        Field field = SSLSocketFactory.class.getDeclaredField("defaultSocketFactory");
        field.setAccessible(true);
        Get<Object> read = () -> field.get(null);
        System.out.println("the field at first: " + on(a, read));
        Get<String> got = () -> SSLSocketFactory.getDefault() instanceof Own ? "the written one" : "the platform's";
        call(a, () -> field.set(null, new Own()));
        System.out.println("written before the first getDefault(): " + on(a, got));
        call(a, () -> field.set(null, new Own()));
        System.out.println("written after it: " + found(got));
        call(a, () -> Security.addProvider(new Provider("late", 1, "") {}));
        System.out.println("then a provider added: " + found(got));
        SocketFactory before = on(a, SSLSocketFactory::getDefault);
        System.out.println("read: " + (on(b, read) == before));
        call(a, () -> field.set(null, null));
        SocketFactory after = on(a, SSLSocketFactory::getDefault);
        System.out.println("null written: another one " + (after != null && after != before) + ", kept " + (on(b, read) == after));
        call(a, () -> Security.removeProvider("late"));
    }

    static void shared() throws Exception {
        twoNew();
        SSLSocketFactory factory = new Own();
        SocketFactory plain = new Own();
        HostnameVerifier verifier = (host, session) -> false;
        SSLContext context = SSLContext.getInstance("TLS");
        NetworkSecurityPolicy policy = new NetworkSecurityPolicy() {
            @Override public boolean isCleartextTrafficPermitted() {
                return true;
            }
            @Override public boolean isCleartextTrafficPermitted(String host) {
                return true;
            }
            @Override public boolean isCertificateTransparencyVerificationRequired(String host) {
                return false;
            }
        };
        call(a, () -> {
            SSLContext.setDefault(context);
            HttpsURLConnection.setDefaultSSLSocketFactory(factory);
            HttpsURLConnection.setDefaultHostnameVerifier(verifier);
            SocketFactory.setDefault(plain);
            NetworkSecurityPolicy.setInstance(policy);
            Security.addProvider(new Provider("of a", 1, "") {});
            Security.setProperty("of a", "set");
        });
        System.out.println("SSLContext: " + found(() -> SSLContext.getDefault() == context));
        System.out.println("HttpsURLConnection's factory: " + found(() -> HttpsURLConnection.getDefaultSSLSocketFactory() == factory));
        System.out.println("  and verifier: " + found(() -> HttpsURLConnection.getDefaultHostnameVerifier() == verifier));
        System.out.println("SocketFactory: " + found(() -> SocketFactory.getDefault() == plain));
        System.out.println("policy: " + found(() -> NetworkSecurityPolicy.getInstance() == policy));
        System.out.println("provider: " + found(() -> Security.getProvider("of a") != null));
        System.out.println("its object: " + found(() -> Security.getProvider("BC") == Security.getProviders()[2]));
        System.out.println("security property: " + found(() -> Security.getProperty("of a")));
    }
}
