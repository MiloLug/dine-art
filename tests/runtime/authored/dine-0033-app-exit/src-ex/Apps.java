// SPDX-License-Identifier: MIT
import java.io.File;
import java.io.PrintWriter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** One class per case. A frame that should have ended says so when it goes on. */
public class Apps {
    static class Exits implements Probe.App {
        @Override public void run(Probe probe) {
            Thread.currentThread().setName("exits");
            try {
                switch ((String) probe.thing) {
                    case "System.exit": System.exit(2); break;
                    case "Runtime.exit": Runtime.getRuntime().exit(3); break;
                    case "Runtime.halt": Runtime.getRuntime().halt(4); break;
                    default:
                        try {
                            throw new AssertionError();
                        } finally {
                            System.exit(5);
                        }
                }
                probe.say("WENT ON");
            } catch (Throwable e) {
                probe.say("CAUGHT " + e);
            } finally {
                probe.say("FINALLY");
            }
        }
    }

    static class ExitInHandler implements Probe.App {
        @Override public void run(Probe probe) {
            Thread.currentThread().setName("throws");
            Thread.setDefaultUncaughtExceptionHandler((thread, e) -> {
                probe.say("handler got " + e.getMessage());
                System.exit(1);
                probe.say("WENT ON");
            });
            throw new AssertionError("one");
        }
    }

    static class ExitBesideHandler implements Probe.App {
        @Override public void run(Probe probe) {
            Thread.setDefaultUncaughtExceptionHandler((thread, e) -> {
                Thread helper = new Thread(() -> System.exit(1), "helper");
                helper.start();
                join(helper);
                probe.say("handler returns");
            });
            Thread fails = new Thread(() -> {
                throw new AssertionError("two");
            });
            fails.start();
            join(fails);
            Thread.currentThread().setName("later");
            System.exit(2);
        }
    }

    static void join(Thread thread) {
        try {
            thread.join();
        } catch (InterruptedException e) {
            throw new AssertionError(e);
        }
    }

    static class MayWait implements Probe.App {
        @Override public void run(Probe probe) {
            Thread.currentThread().setName("exits");
            switch ((String) probe.thing) {
                case "shared monitor":
                    synchronized (Integer.class) {
                        System.exit(0);
                    }
                    break;
                case "own monitor":
                    synchronized (this) {
                        System.exit(0);
                    }
                    break;
                case "shared monitor, halt":
                    synchronized (Integer.class) {
                        Runtime.getRuntime().halt(0);
                    }
                    break;
                default:
                    ((Map<Object, Object>) probe.lock).computeIfAbsent("key", key -> {
                        System.exit(0);
                        return key;
                    });
            }
            probe.say("WENT ON");
        }
    }

    static class Uncaught implements Probe.App {
        @Override public void run(Probe probe) {
            Thread.currentThread().setName("throws");
            switch ((String) probe.thing) {
                case "default handler":
                    Thread.setDefaultUncaughtExceptionHandler((thread, e) -> probe.say("handled " + e.getMessage()));
                    break;
                case "passes on":
                    Thread.UncaughtExceptionHandler last = Thread.getDefaultUncaughtExceptionHandler();
                    Thread.setDefaultUncaughtExceptionHandler((thread, e) -> {
                        probe.say("passes on " + e.getMessage());
                        last.uncaughtException(thread, e);
                        probe.say("WENT ON");
                    });
                    break;
                case "thread's handler":
                    Thread.currentThread().setUncaughtExceptionHandler((thread, e) -> probe.say("handled " + e.getMessage()));
                    break;
                case "null":
                    Thread.setDefaultUncaughtExceptionHandler(null);
                    break;
                case "unprintable":
                    throw new AssertionError("on purpose") {
                        @Override public void printStackTrace(PrintWriter writer) {
                            throw new OutOfMemoryError();
                        }
                    };
            }
            throw new AssertionError("on purpose");
        }
    }

    static class LocksErr implements Probe.App {
        @Override public void run(Probe probe) {
            synchronized (System.err) {
                probe.untilGo();
            }
        }
    }

    static class InEndedRun implements Probe.App {
        @Override public void run(Probe probe) {
            Thread.setDefaultUncaughtExceptionHandler((thread, e) -> probe.say("HANDLED " + e));
            probe.untilGo();
            if (probe.thing.equals("exits"))
                System.exit(1);
            throw new AssertionError("after the end");
        }
    }

    /** What two runs of one app each have for themselves. */
    static class Own implements Probe.App {
        @Override public void run(Probe probe) {
            int own = probe.count;
            Thread.setDefaultUncaughtExceptionHandler((thread, e) -> probe.say(own + " handles " + e.getMessage()));
            Runtime runtime = Runtime.getRuntime();
            runtime.addShutdownHook(new Thread(() -> {
                runtime.runShutdownHooks(); // what an exit in a hook comes to
                probe.say("hook " + own);
            }));
            Thread removed = new Thread(() -> probe.say("REMOVED HOOK"));
            runtime.addShutdownHook(removed);
            if (!runtime.removeShutdownHook(removed))
                probe.say("NOT REMOVED");
            ((File) probe.thing).deleteOnExit();
            probe.untilGo();
            throw new AssertionError("of " + own);
        }
    }

    static class FullHeap implements Probe.App {
        @Override public void run(Probe probe) {
            List<Object> all = new ArrayList<>(1 << 20);
            for (int size = 1 << 20; ; ) {
                try {
                    all.add(new byte[size]);
                } catch (OutOfMemoryError e) {
                    if (size == 0)
                        throw e;
                    size /= 2;
                }
            }
        }
    }
}
