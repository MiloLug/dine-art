// SPDX-License-Identifier: MIT
import java.io.File;
import java.io.FileInputStream;
import java.util.ArrayList;
import java.util.List;
import sun.misc.Cleaner;

public class Apps {
    static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            throw new AssertionError(e);
        }
    }

    /** Until the run ends. */
    static void loop(Probe probe) {
        probe.ready.incrementAndGet();
        for (int i = 0; ; i++)
            probe.count = i;
    }

    static class CleanerThrows implements Probe.App {
        @Override public void run(Probe probe) {
            Cleaner.create(new Object(), () -> {
                throw new IllegalStateException("of an app");
            });
        }
    }

    static class CleanerLoops implements Probe.App {
        @Override public void run(Probe probe) {
            Cleaner.create(new Object(), () -> loop(probe));
        }
    }

    static class HoldsGroups implements Probe.App {
        @Override public void run(Probe probe) {
            ThreadGroup own = Thread.currentThread().getThreadGroup();
            synchronized (own) {
                synchronized (own.getParent()) {
                    synchronized (java.lang.ref.ReferenceQueue.class) {
                        synchronized (probe.thing) {
                            probe.untilGo();
                        }
                    }
                }
            }
        }
    }

    static class InterruptHangs implements Probe.App {
        @Override public void run(Probe probe) {
            Thread thread = new Thread(() -> sleep(60_000)) {
                @Override public void interrupt() {
                    loop(probe);
                }
            };
            thread.start();
            thread.getThreadGroup().interrupt();
        }
    }

    static class WaitsForGroup implements Probe.App {
        @Override public void run(Probe probe) throws Exception {
            ThreadGroup group = new ThreadGroup("sub");
            synchronized (group) {
                new Thread(group, () -> {
                    synchronized (group) { // the other is in wait() now
                    }
                }).start();
                while (group.activeCount() > 0)
                    group.wait();
            }
            probe.say("woken");
        }
    }

    static class FillsHeap implements Probe.App {
        @Override public void run(Probe probe) {
            List<Object> all = new ArrayList<>(1 << 20);
            int failed = 0;
            long full = 0, millis = probe.count;
            for (int size = 1 << 20; full == 0 || System.nanoTime() - full < millis * 1_000_000; ) {
                try {
                    all.add(new byte[size]);
                } catch (OutOfMemoryError e) {
                    failed++;
                    if (size > 0)
                        size /= 2;
                    else if (full == 0)
                        full = System.nanoTime();
                }
            }
            all = null;
            probe.say(failed > 20 ? "for " + millis + " ms" : "NEVER");
        }
    }

    static class Natives implements Shared.Natives {
        @Override public native synchronized void locked();
        @Override public native void plain();
        @Override public native Object makes();
        @Override public native void stack(long a, long b, long c, long d, long e, long f, long g, long h, long i,
                double j, double k, double l, double m, double n, double o, double p, double q, double r, Object s);
        @Override public native void unbound();
    }

    static class CallsNatives implements Probe.App {
        @Override public void run(Probe probe) {
            Natives natives = new Natives();
            probe.lock = natives;
            Shared.callNatives(natives, probe);
        }
    }

    static class Stream extends FileInputStream {
        Stream(File file) throws java.io.IOException {
            super(file);
        }
    }

    static class NativeFinalizer {
        @Override protected native void finalize();
    }

    static class Leaves implements Probe.App {
        @Override public void run(Probe probe) throws Exception {
            Runnable called = new Runnable() {
                @Override public void run() {
                    probe.say("CALLED BY A SHARED FINALIZER");
                }
            };
            Object own = new Object() {
                @Override protected void finalize() {
                    probe.say("FINALIZED");
                }
            };
            probe.lock = new Object[] {called, new Stream(((File[]) probe.thing)[1]), own, new NativeFinalizer()};
        }
    }

    static class FinalizerLoops implements Probe.App {
        @Override public void run(Probe probe) {
            new Object() {
                @Override protected void finalize() {
                    loop(probe);
                }
            };
        }
    }

    static class HangsInNative implements Probe.App {
        @Override public void run(Probe probe) {
            new Object() {
                @Override protected void finalize() {
                    probe.ready.incrementAndGet();
                    new HangsInNative().sleep();
                    probe.say("WENT ON");
                }
            };
        }

        native void sleep();
    }

    static class Loops implements Probe.App {
        @Override public void run(Probe probe) {
            loop(probe);
        }
    }

    static class Hangs implements Probe.App {
        @Override public void run(Probe probe) {
            switch ((String) probe.thing) {
                case "passes on":
                    Thread.UncaughtExceptionHandler last = Thread.getDefaultUncaughtExceptionHandler();
                    Thread.setDefaultUncaughtExceptionHandler((thread, e) -> {
                        probe.say("passes on");
                        last.uncaughtException(thread, e);
                    });
                    break;
                case "null":
                    Thread.setDefaultUncaughtExceptionHandler(null);
                    break;
                case "deals with it":
                    Thread.setDefaultUncaughtExceptionHandler((thread, e) -> probe.say(thread.getName() + ": " + e.getMessage()));
                    break;
            }
            new Finalized(60_000, probe);
        }
    }

    static class Finalized {
        private final long millis;
        private final Probe probe;

        Finalized(long millis, Probe probe) {
            this.millis = millis;
            this.probe = probe;
        }

        @Override protected void finalize() {
            sleep(millis);
            probe.ready.incrementAndGet();
        }
    }

    static class Slow implements Probe.App {
        @Override public void run(Probe probe) {
            new Finalized(8_000, probe);
        }
    }

    static class ManySlow implements Probe.App {
        @Override public void run(Probe probe) {
            for (int i = 0; i < 12; i++)
                new Finalized(1_000, probe);
        }
    }
}
