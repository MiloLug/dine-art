// SPDX-License-Identifier: MIT
import java.lang.ref.CleanupWorker;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.channels.ServerSocketChannel;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;

public class Main extends Embedder {
    private static final AtomicInteger finalized = new AtomicInteger();
    private static final CountDownLatch HELD = new CountDownLatch(1);

    static class Finalized {
        private final Body body;

        Finalized(Body body) {
            this.body = body;
        }

        @Override protected void finalize() throws Exception {
            body.run();
            finalized.incrementAndGet();
        }
    }

    public static void main(String[] args) throws Exception {
        begin("endedrun", app -> {});
        slow();
        held();
        port();
        end();
    }

    /** What an embedder keeps of a run that left what body made, after one collection. */
    static CleanupWorker ended(Body body) throws Exception {
        Run a = run("a").thread(body).joined();
        a.finish();
        a.domain.cleanUpEnded();
        CleanupWorker worker = a.domain.worker();
        Runtime.getRuntime().gc();
        return worker;
    }

    static void slow() throws Exception {
        CleanupWorker worker = ended(() -> {
            for (int i = 0; i < 3; i++)
                new Finalized(() -> Thread.sleep(200));
        });
        System.out.println("slow finalizers: " + worker.awaitCleaned(20_000) + ", " + finalized + " ran");
    }

    static void held() throws Exception {
        CleanupWorker worker = ended(() -> new Finalized(HELD::await));
        System.out.println("one that hangs: " + worker.awaitCleaned(200) + ", " + finalized + " ran");
        HELD.countDown();
        System.out.println("it goes on: " + worker.awaitCleaned(20_000) + ", " + finalized + " ran");
    }

    static ServerSocketChannel bind(int port) throws Exception {
        return ServerSocketChannel.open().bind(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), port));
    }

    static void port() throws Exception {
        AtomicInteger port = new AtomicInteger();
        CleanupWorker worker = ended(() -> port.set(((InetSocketAddress) bind(0).getLocalAddress()).getPort()));
        System.out.println("a bound port: " + worker.awaitCleaned(20_000));
        bind(port.get()).close();
        System.out.println("it is free");
    }
}
