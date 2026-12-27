// SPDX-License-Identifier: MIT
public class Main {
    public static void main(String[] args) throws Exception {
        System.loadLibrary("staysrunnable");

        Thread thread = staying();
        StackTraceElement[] trace = thread.getStackTrace();
        System.out.println("stack trace: " + trace.length + " frames, it still runs: " + stays() + ", logged: " + (stackTimeouts() == 1));
        thread.join();

        thread = staying();
        int timeouts = pauseTimeouts();
        long start = System.nanoTime(), cpu = cpuMillis();
        pause();
        long ms = (System.nanoTime() - start) / 1_000_000;
        cpu = cpuMillis() - cpu;
        System.out.println("pause: it still runs: " + stays() + ", logged: " + (pauseTimeouts() > timeouts) + ", waited: " + (ms > 1500)
                + (cpu * 2 < ms ? ", idle" : ", BUSY: " + cpu + " of " + ms + " ms"));
        thread.join();

        waitForGc();
        thread = staying();
        Thread collects = new Thread(() -> Runtime.getRuntime().gc());
        collects.start();
        while (collects.getState() == Thread.State.RUNNABLE)
            Thread.sleep(1);
        waitForGc();
        System.out.println("collection held up: it still runs: " + stays());
        collects.join();
        thread.join();
        waitInAStorm();

        thread = new Thread(() -> System.out.println("another thread runs"));
        thread.start();
        thread.join();
        Runtime.getRuntime().gc();
        System.out.println("done");
    }

    // The collections of eight threads leave no gap: a wait for a moment without any would see many of them.
    static void waitInAStorm() throws InterruptedException {
        Thread[] threads = new Thread[8];
        for (int i = 0; i < threads.length; i++) {
            threads[i] = new Thread(() -> {
                while (!Thread.interrupted())
                    Runtime.getRuntime().gc();
            });
            threads[i].start();
        }
        long seen = 0;
        for (int i = 0; i < WAITS; i++)
            seen += collectionsDuringWait();
        for (Thread thread : threads)
            thread.interrupt();
        for (Thread thread : threads)
            thread.join();
        System.out.println("collections without a gap: " + (seen < 3 * WAITS ? "waits for one" : "WAITED FOR " + seen + " in " + WAITS + " calls"));
    }

    static long collectionsDuringWait() {
        long before = collections();
        waitForGc();
        return collections() - before;
    }

    static long collections() {
        return Long.parseLong(dalvik.system.VMDebug.getRuntimeStat("art.gc.gc-count"));
    }

    static final int WAITS = 50;

    static Thread staying() throws InterruptedException {
        while (true) {
            int before = begun();
            Thread thread = new Thread(Main::stayRunnable, "stays runnable");
            thread.start();
            while (begun() == before)
                Thread.sleep(1);
            if (stays())
                return thread;
            // The VM paused all threads for its own reasons, this one too until the other's end.
            thread.join();
        }
    }

    @dalvik.annotation.optimization.FastNative
    static native void stayRunnable();
    static native int begun(); // calls of stayRunnable so far
    static native boolean stays();
    static native void pause(); // of all threads
    static native void waitForGc();
    static native int stackTimeouts();
    static native int pauseTimeouts();
    static native long cpuMillis();
}
