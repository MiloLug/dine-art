// SPDX-License-Identifier: MIT
import java.util.concurrent.atomic.AtomicInteger;

/** Classes that every app uses, as the boot jars' are: they belong to the run whose thread makes them. */
public class Shared {
    public static class Finalized {
        private final Runnable runs;

        public Finalized(Runnable runs) {
            this.runs = runs;
        }

        @Override protected void finalize() {
            runs.run();
        }
    }

    public static class Hangs implements Runnable {
        private final AtomicInteger count;
        private final long millis;

        public Hangs(AtomicInteger count, long millis) {
            this.count = count;
            this.millis = millis;
        }

        @Override public void run() {
            count.incrementAndGet();
            try {
                Thread.sleep(millis);
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
            count.incrementAndGet();
        }
    }

    public interface Natives {
        void locked();
        void plain();
        Object makes();
        void stack(long a, long b, long c, long d, long e, long f, long g, long h, long i, double j, double k,
                double l, double m, double n, double o, double p, double q, double r, Object s);
        void unbound();
    }

    public static final AtomicInteger stopped = new AtomicInteger();

    /** Calls the app until its run has ended, then each of its natives. */
    public static void callNatives(Natives app, Probe probe) {
        app.plain();
        probe.ready.incrementAndGet();
        while (!AppEnd.isStopping())
            Thread.yield();
        Runnable[] calls = {app::locked, app::plain, app::makes, app::unbound,
            () -> app.stack(1, 2, 3, 4, 5, 6, 7, 8, 9, 1, 2, 3, 4, 5, 6, 7, 8, 9, "last")};
        for (Runnable call : calls) {
            try {
                call.run();
                System.out.println("A NATIVE RETURNED");
            } catch (ThreadDeath e) {
                stopped.incrementAndGet();
            }
        }
    }
}
