// SPDX-License-Identifier: MIT
import java.lang.ref.ReferenceQueue;
import java.lang.ref.WeakReference;
import java.util.concurrent.locks.LockSupport;

/** Each class is an app: its code ends once its thread is over the limit. */
public class Apps {
    static class Leaks implements Probe.App {
        public void run(Probe probe) {
            probe.thing = Refs.fill();
            probe.say("at the limit" + (Refs.stopping() ? ", STOPPING" : ""));
            probe.untilGo();
            try {
                Refs.add(Refs.weak, Refs.LOCK, 1);
                probe.say("WENT ON");
            } finally {
                probe.say("RAN ITS FINALLY");
            }
        }
    }

    /** Another thread of the same run. */
    static class LeaksToo implements Probe.App {
        public void run(Probe probe) {
            probe.ready.incrementAndGet();
            Refs.add(Refs.weak, Refs.LOCK, 1);
            probe.say("THE SECOND THREAD WENT ON");
        }
    }

    /** Adds while the hook call of the first thread lasts, then until it ends. */
    static class AddsMeanwhile implements Probe.App {
        public void run(Probe probe) throws Exception {
            while (true) {
                if (Refs.add(Refs.weak, Refs.LOCK, 1)[0] == 0 || Refs.stopping())
                    probe.say("REFUSED");
                probe.count++;
                Thread.sleep(1);
            }
        }
    }

    static class Works implements Probe.App {
        public void run(Probe probe) {
            probe.ready.incrementAndGet();
            while (true) {
                Refs.delete(false, Refs.add(false, Refs.LOCK, 1));
                Refs.delete(true, Refs.add(true, Refs.LOCK, 1));
                if (++probe.count % 20 == 0)
                    LockSupport.parkNanos(1_000_000); // else the others hardly get the tables' locks
            }
        }
    }

    /** JNI calls that make no reference. */
    static class Computes implements Probe.App {
        public void run(Probe probe) {
            while (true) {
                Refs.count(Refs.tag(), false);
                probe.count++;
            }
        }
    }

    static class FillsAndWaits implements Probe.App {
        public void run(Probe probe) {
            probe.thing = Refs.fill();
            probe.untilGo();
            probe.thing = Refs.fill();
            probe.say("filled it twice");
        }
    }

    /** Native code that doesn't look for the stop. */
    static class NativeLoop implements Probe.App {
        public void run(Probe probe) {
            probe.untilGo();
            Refs.addMany(Refs.weak, Refs.LOCK, 200_000);
            probe.say("WENT ON");
        }
    }

    static class StartsThreads implements Probe.App {
        public void run(Probe probe) {
            probe.ready.incrementAndGet();
            while (true) {
                new Thread(() -> {}).start();
                Refs.add(Refs.weak, Refs.LOCK, 1);
                probe.count++;
            }
        }
    }

    static class Collects implements Probe.App {
        public void run(Probe probe) {
            probe.ready.incrementAndGet();
            ReferenceQueue<Object> queue = new ReferenceQueue<>();
            WeakReference<Object> cleared = new WeakReference<>(new Object(), queue);
            Refs.fill();
            Runtime.getRuntime().gc();
            probe.say(cleared.get() == null ? "collected" : "NOT CLEARED");
        }
    }

    /** The references over the limit are those of the class linker. */
    static class LoadsCode implements Probe.App {
        public void run(Probe probe) throws Exception {
            probe.ready.incrementAndGet();
            Refs.fill();
            Refs.load();
            probe.say("WENT ON");
        }
    }
}
