// SPDX-License-Identifier: MIT
import java.io.IOException;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.SocketAddress;
import java.net.URI;
import java.net.URL;
import java.net.URLConnection;
import java.net.URLStreamHandler;
import java.net.URLStreamHandlerFactory;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

public class Apps {
    /** What the initializer of a shared class calls. */
    public static class InInitializer implements Runnable {
        @Override public void run() {
            System.out.println(" the app's code in it: " + Locale.getDefault() + ", " + System.getProperty("of"));
            Locale.setDefault(Locale.CHINA);
        }
    }

    /** Runs until the app is stopped. */
    static class Loops implements Probe.App {
        static int i;

        @Override public void run(Probe probe) {
            probe.ready.incrementAndGet();
            while (true)
                i++;
        }
    }

    public static class Proxies extends ProxySelector {
        @Override public List<Proxy> select(URI uri) {
            return Collections.singletonList(Proxy.NO_PROXY);
        }

        @Override public void connectFailed(URI uri, SocketAddress address, IOException e) {}
    }

    /** The app's own handler for files, which a cached jar file's URL then has. */
    public static class Handlers extends URLStreamHandler implements URLStreamHandlerFactory {
        @Override public URLStreamHandler createURLStreamHandler(String protocol) {
            return protocol.equals("file") ? this : null;
        }

        @Override protected URLConnection openConnection(URL url) {
            return new URLConnection(url) {
                @Override public void connect() {}
            };
        }
    }

    /** A value with a class of the app. */
    public static class Value {}
}
