import java.io.IOException;
import java.net.Socket;
import java.security.KeyStore;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManager;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509TrustManager;

public class Main {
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
            StringBuilder name = new StringBuilder();
            for (char c : host.toCharArray()) name.append(c < ' ' || c > '~' ? String.format("<%x>", (int) c) : "" + c);
            System.out.println("'" + name + "': " + handshake((SSLSocketFactory) SSLSocketFactory.getDefault(), host));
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
                + handshake(context.getSocketFactory(), "cloudflare-dns.com"));
        System.out.println("done");
    }

    static String handshake(SSLSocketFactory factory, String host) throws Exception {
        try (Socket plain = new Socket("1.1.1.1", 443);
             SSLSocket socket = (SSLSocket) factory.createSocket(plain, host, 443, true)) {
            socket.setSoTimeout(20000);
            SSLParameters parameters = socket.getSSLParameters();
            parameters.setEndpointIdentificationAlgorithm("HTTPS");
            socket.setSSLParameters(parameters);
            socket.startHandshake();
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
