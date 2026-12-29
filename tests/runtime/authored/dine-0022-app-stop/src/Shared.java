// SPDX-License-Identifier: MIT
import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CyclicBarrier;

/** Code and objects that all apps use. One lock per case: held cases run side by side. */
public class Shared {
    public static final Object ENDS = new Object(), LOOPS = new Object(), WAITS = new Object(), SLEEPS = new Object(),
            SECOND = new Object(), ENDLESS = new Object(), NO_HANDLER = new Object(), OWN_END = new Object(),
            SWAP = new Object(), CONTENDED = new Object(), ENTER = new Object(), CHANNEL = new Object(),
            BARRIER_BLOCK = new Object(), READ = new Object(), RECURSIVE = new Object(), UNBALANCED = new Object(), JNI = new Object();
    // the map, its table, the entry, the value
    public static final Map<String, Object> MAP = new HashMap<>();
    public static final CyclicBarrier BARRIER = new CyclicBarrier(3), LATE_BARRIER = new CyclicBarrier(3);

    public static volatile Object anApps, thrower;
    public static volatile Object[] many;

    static {
        MAP.put("lock", new Object());
    }

    public static void callForever(Runnable app) {
        while (true)
            app.run();
    }

    public static void invokeForever(Method app) throws Exception {
        while (true)
            app.invoke(null);
    }

    public static void mark(Probe probe) {
        probe.count = 1;
    }

    /** Enters one, waits until all have theirs, then enters the other. */
    public static void both(Object one, Object other, Probe probe, int threads) {
        synchronized (one) {
            probe.meet(threads);
            synchronized (other) {
                probe.say("has both");
            }
        }
    }

    /** Two threads that want each other's lock again and again, but never while they have one. */
    public static void trade(Object one, Object other, Probe probe) {
        probe.ready.incrementAndGet();
        while (!probe.go) {
            synchronized (one) {
                probe.count++;
            }
            synchronized (other) {
                probe.count++;
            }
        }
        probe.say("traded");
    }

    /** Like both, with a cleanup that waits for a lock of its own. */
    public static void bothThenCleanup(Object one, Object other, Object cleanup, Probe probe) {
        try {
            both(one, other, probe, 2);
        } finally {
            probe.ready.incrementAndGet();
            synchronized (cleanup) {
                probe.say("cleaned up");
            }
        }
    }

    public static void enter(Object lock, Probe probe) {
        probe.ready.incrementAndGet();
        synchronized (lock) {
            probe.count = 1;
        }
    }

    /** Waits at a barrier once the app's code has ended, however it did. */
    public static void thenAwait(Runnable app) throws Exception {
        try {
            app.run();
        } finally {
            LATE_BARRIER.await();
        }
    }

    /** The first use of a class whose initializer sleeps, once the thread is to end. */
    public static void initLater(Probe probe) {
        probe.untilGo();
        Inits.Later.touch();
    }
}
