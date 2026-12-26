// SPDX-License-Identifier: MIT
package java.lang.ref;

import dalvik.system.VMRuntime;
import java.util.ArrayList;

/**
 * Finds pieces of work that take too long. It counts ticks, not the time: while the whole process
 * stands still none pass.
 *
 * @hide
 */
public final class Watchdog {
    private static final long TICK_NANOS = 250_000_000;
    /** Android's limit for one finalizer, 10 s. */
    static final int LIMIT_TICKS = 40;
    static final long LIMIT_SECONDS = LIMIT_TICKS * TICK_NANOS / 1_000_000_000;
    private static final long LATE_NANOS = 1_000_000_000L;

    /** For the threads of no app; its thread is Daemons' FinalizerWatchdogDaemon. */
    public static final Watchdog VM = new Watchdog();

    private final ArrayList<WatchedWork> works = new ArrayList<>(16); // guarded by this
    private boolean closed;

    /** From now on work is watched; its thread may begin a piece. */
    public synchronized void add(WatchedWork work) {
        works.add(work);
        notifyAll();
    }

    public synchronized void remove(WatchedWork work) {
        works.remove(work);
    }

    /** {@link #run} returns, soon. */
    public synchronized void close() {
        closed = true;
        notifyAll();
    }

    public void run() {
        while (true) {
            boolean late = false;
            synchronized (this) {
                while (works.isEmpty() && !closed) {
                    late = true;
                    waitFor(0);
                }
                late |= !waitTick();
                if (closed)
                    return;
            }
            boolean fromZero = late || VMRuntime.getRuntime().isDebuggerActive();
            WatchedWork work;
            for (int i = 0; (work = workAt(i)) != null; i++) {
                Runnable tells;
                try {
                    tells = work.tick(fromZero);
                } catch (OutOfMemoryError e) { // the app's, which may well go on
                    continue;
                }
                if (tells != null)
                    tells.run();
            }
        }
    }

    // One that is removed meanwhile can hide another for one tick.
    private synchronized WatchedWork workAt(int index) {
        return index < works.size() ? works.get(index) : null;
    }

    // False when much more time has passed.
    private synchronized boolean waitTick() {
        long start = System.nanoTime();
        long passed = 0;
        while (passed < TICK_NANOS && !closed) {
            waitFor((TICK_NANOS - passed) / 1_000_000 + 1);
            passed = System.nanoTime() - start;
        }
        return passed <= LATE_NANOS;
    }

    private synchronized void waitFor(long millis) {
        try {
            wait(millis);
        } catch (InterruptedException ignored) { // an app can interrupt the threads of its run
        }
    }
}
