// SPDX-License-Identifier: MIT
import dalvik.system.PathClassLoader;
import java.lang.ref.CleanupDomain;
import java.util.concurrent.atomic.AtomicInteger;

/** What an embedder does with runs of apps, for the tests of their end. */
public class Embedder {
    static final ThreadGroup OUTSIDE = Thread.currentThread().getThreadGroup();
    static final String CODE = System.getProperty("java.class.path").replace(".jar", "-ex.jar"); // beside it, on the phone too
    static final AtomicInteger uncaught = new AtomicInteger();
    static boolean countsUncaught = true; // before begin
    /** The default handler of each run and of the VM. */
    static final Thread.UncaughtExceptionHandler COUNTS = (thread, e) -> {
        System.out.println("UNCAUGHT " + e);
        uncaught.incrementAndGet();
    };
    static long lastTag = 0xa0;
    private static Loaded loaded;
    static Run two; // the app beside all the others

    /** What an embedder makes for one run of an app. */
    static class Run {
        final String name;
        final ThreadGroup group;
        final long tag = ++lastTag;
        final ClassLoader loader = new PathClassLoader(CODE, Embedder.class.getClassLoader());
        final Probe probe = new Probe();
        final CleanupDomain domain;
        Thread last; // that thread() made
        long stoppedAt;
        volatile long endedAt;

        Run(String name) {
            this.name = name;
            group = new ThreadGroup(OUTSIDE.getParent(), name);
            domain = new CleanupDomain(group);
            if (countsUncaught)
                domain.defaultUncaughtExceptionHandler = COUNTS;
            setTag(group, tag);
        }

        Run start() throws Exception {
            Class<?> code = loader.loadClass("Apps$" + name);
            loaded.accept(loader);
            java.lang.reflect.Constructor<?> made = code.getDeclaredConstructor();
            made.setAccessible(true);
            Probe.App app = (Probe.App) made.newInstance();
            return thread(() -> app.run(probe));
        }

        Run thread(Body body) {
            Thread thread = new Thread(group, () -> {
                try {
                    body.run();
                } catch (Exception e) {
                    probe.say("threw " + e);
                }
            });
            thread.setDaemon(true); // one may be left over at the end
            last = thread;
            thread.start();
            return this;
        }

        Run ready(int threads) throws InterruptedException {
            if (!await(30, () -> probe.ready.get() >= threads))
                System.out.println(name + ": NOT READY");
            return this;
        }

        Run stop() {
            stoppedAt = System.nanoTime();
            Embedder.stop(group);
            return this;
        }

        /** All that an embedder does at a run's end. Nothing of the VM keeps the run after it. */
        void finish() throws InterruptedException {
            stop().domain.closeServices();
            if (!ends(30))
                System.out.println(name + ": STILL THERE");
            domain.cleanUpEnded();
            group.destroy();
        }

        int threads() {
            return Embedder.threads(tag);
        }

        boolean ends(int seconds) throws InterruptedException {
            return await(seconds, () -> threads() == 0);
        }

        /** Until the last thread of thread() or start() has ended. */
        Run joined() throws InterruptedException {
            last.join(30_000);
            if (last.isAlive())
                System.out.println(name + ": STILL RUNS");
            return this;
        }

        // stopped, and where it had to get its threads out of, it did
        void report() throws InterruptedException {
            boolean ended = ends(30);
            System.out.println(name + ": " + (ended ? "ended" : "STILL THERE") + said());
        }

        /** Notes when it ends while Main does something else. */
        void watch() {
            Thread watcher = new Thread(() -> {
                try {
                    if (ends(60))
                        endedAt = System.nanoTime();
                } catch (InterruptedException e) {
                    throw new IllegalStateException(e);
                }
            });
            watcher.setDaemon(true);
            watcher.start();
        }

        /** report, with whether the deadline of five seconds had to pass. */
        void report(boolean atDeadline) throws InterruptedException {
            boolean ended = ends(30);
            long ms = ((endedAt == 0 ? System.nanoTime() : endedAt) - stoppedAt) / 1_000_000;
            String when = ms >= 4900 ? "at the deadline" : "before the deadline";
            System.out.println(name + ": " + (ended ? "ended " + when : "STILL THERE") + said()
                    + (ms >= 4900 == atDeadline ? "" : " WRONG: after " + ms + " ms"));
        }

        String said() {
            String said = probe.said();
            return said.isEmpty() ? "" : " [" + said + "]";
        }
    }

    interface Body {
        void run() throws Exception;
    }

    interface Check {
        boolean holds() throws InterruptedException;
    }

    static boolean await(int seconds, Check condition) throws InterruptedException {
        for (long end = System.nanoTime() + seconds * 1_000_000_000L; !condition.holds(); Thread.sleep(1))
            if (System.nanoTime() > end)
                return false;
        return true;
    }

    static Run run(String name) {
        return new Run(name);
    }

    /** Whether app two can take the monitor of each object now. */
    static void free(String what, Object... locks) throws InterruptedException {
        AtomicInteger taken = new AtomicInteger();
        two.thread(() -> {
            for (Object lock : locks) {
                synchronized (lock) {
                    taken.incrementAndGet();
                }
            }
        });
        if (!await(10, () -> taken.get() == locks.length))
            System.out.println(what + ": STILL LOCKED after " + taken);
    }

    interface Loaded {
        void accept(ClassLoader app) throws Exception;
    }

    /** library has the natives, loaded gets the loader of each run's code before it is used. */
    static void begin(String library, Loaded loaded) {
        Embedder.loaded = loaded;
        System.loadLibrary(library);
        if (countsUncaught)
            Thread.setDefaultUncaughtExceptionHandler(COUNTS);
        two = new Run("two");
    }

    static void end() throws InterruptedException {
        System.out.println("uncaught: " + uncaught);
        await(10, () -> threads(two.tag) == 0);
        System.out.println("monitors that nobody will release: " + ownerlessMonitors());
    }

    static native void setTag(ThreadGroup group, long tag);
    static native boolean stop(ThreadGroup group);
    static native boolean stopCurrent();
    static native int threads(long tag);
    static native int ownerlessMonitors();
    static native long cpuMillis();
    static native String[] log(); // the stop's log lines so far
}
