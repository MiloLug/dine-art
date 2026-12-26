// SPDX-License-Identifier: MIT
/** Shared classes whose initializers take their time. Each is used first by an app that ends then. */
public class Inits {
    public static volatile Probe probe, endless, slow, inDeadlock, interrupted;
    public static volatile Runnable hook, ownEndHook;

    static void sleep(int ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    public static class Sleeps {
        static {
            probe.ready.incrementAndGet();
            sleep(500);
        }

        public static int touch() {
            return 1;
        }
    }

    public static class CallsApp {
        static {
            hook.run();
        }

        public static int touch() {
            return 1;
        }
    }

    public static class Later {
        static {
            sleep(200);
        }

        public static int touch() {
            return 1;
        }
    }

    public static class Interrupted {
        static {
            interrupted.ready.incrementAndGet();
            sleep(1000);
        }

        public static int touch() {
            return 1;
        }
    }

    public static class Endless {
        static {
            endless.untilGo();
        }

        public static int touch() {
            return 1;
        }
    }

    public static class OwnEnd {
        static {
            ownEndHook.run();
        }

        public static int touch() {
            return 1;
        }
    }

    /** Another app initializes it, or holds its Class. */
    public static class Slow {
        public static int value = Integer.parseInt("1");

        static {
            slow.ready.incrementAndGet();
            while (!slow.go)
                sleep(20);
        }

        public static int touch() {
            return 1;
        }
    }

    public static class Locked {
        static int value = Integer.parseInt("1");

        public static int touch() {
            return value;
        }
    }

    /** Its initializer needs a lock that a thread which ends holds. */
    public static class InDeadlock {
        static {
            inDeadlock.meet(2);
            synchronized (inDeadlock.lock) {
                inDeadlock.say("initialized");
            }
        }

        public static int touch() {
            return 1;
        }
    }
}
