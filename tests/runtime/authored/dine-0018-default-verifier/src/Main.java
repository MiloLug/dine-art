// SPDX-License-Identifier: MIT
import java.io.IOException;
import java.lang.ref.CleanupDomain;
import java.lang.ref.WeakReference;
import java.net.URL;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import javax.net.ssl.HostnameVerifier;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLSession;

public class Main {
    static final class Lax implements HostnameVerifier {
        final String owner;

        Lax(String owner) {
            this.owner = owner;
        }

        @Override public boolean verify(String host, SSLSession session) { return true; }
        @Override public String toString() { return owner + "'s"; }
    }

    interface Work {
        void run() throws Exception;
    }

    public static void main(String[] args) throws Exception {
        // Dine may have run apps before.
        boolean apps = CleanupDomain.any();
        System.out.println("nobody's set: " + verifiers());
        set("main");
        System.out.println("set where no app ever ran: " + (apps ? "main's, main's" : verifiers()));

        ThreadGroup a = new ThreadGroup("a"), b = new ThreadGroup("b");
        new CleanupDomain(a);
        new CleanupDomain(b);
        show("two apps, only main has set", a, b);
        in(a, () -> set("a"));
        show("a has set", a, b);
        in(a, () -> {
            ThreadGroup inner = new ThreadGroup("inner");
            // Goes with its last thread; one that stays keeps the domain it was made with.
            inner.setDaemon(true);
            in(inner, () -> System.out.println("a's subgroup: " + verifiers()));
            ExecutorService pool = Executors.newSingleThreadExecutor();
            pool.submit(() -> {
                System.out.println("a's pool: " + verifiers());
                return null;
            });
            pool.shutdown();
            while (!pool.isTerminated()) Thread.sleep(10);
        });
        set("main");
        show("main has set again", a, b);
        in(b, () -> set("b"));
        show("b has set", a, b);

        WeakReference<HostnameVerifier> old = current(a);
        new CleanupDomain(a);
        show("a has started anew", a, b);
        // a's idle cleanup thread holds the old domain for ten seconds
        for (int i = 0; i < 1000 && old.get() != null; i++) {
            Runtime.getRuntime().gc();
            Thread.sleep(20);
        }
        System.out.println("its old one is gone: " + (old.get() == null));
        System.out.println("done");
    }

    static WeakReference<HostnameVerifier> current(ThreadGroup group) throws Exception {
        WeakReference<?>[] current = {null};
        in(group, () -> current[0] = new WeakReference<>(HttpsURLConnection.getDefaultHostnameVerifier()));
        @SuppressWarnings("unchecked") WeakReference<HostnameVerifier> result = (WeakReference<HostnameVerifier>) current[0];
        return result;
    }

    static void show(String when, ThreadGroup a, ThreadGroup b) throws Exception {
        String[] seen = new String[2];
        in(a, () -> seen[0] = verifiers());
        in(b, () -> seen[1] = verifiers());
        System.out.println(when + ": a " + seen[0] + "; b " + seen[1] + "; no app " + verifiers());
    }

    static void set(String owner) {
        HttpsURLConnection.setDefaultHostnameVerifier(new Lax(owner));
    }

    /** The default one and a new connection's. */
    static String verifiers() throws IOException {
        HttpsURLConnection connection = (HttpsURLConnection) new URL("https://host.test/").openConnection();
        return name(HttpsURLConnection.getDefaultHostnameVerifier()) + ", " + name(connection.getHostnameVerifier());
    }

    static String name(HostnameVerifier verifier) {
        return verifier instanceof Lax ? verifier.toString() : verifier.getClass().getSimpleName();
    }

    static void in(ThreadGroup group, Work work) throws Exception {
        Thread thread = new Thread(group, () -> {
            try {
                work.run();
            } catch (Exception e) {
                e.printStackTrace(System.out);
            }
        });
        thread.start();
        thread.join();
    }
}
