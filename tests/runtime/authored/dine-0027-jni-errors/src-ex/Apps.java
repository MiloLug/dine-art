// SPDX-License-Identifier: MIT
import java.lang.ref.WeakReference;

public class Apps {
    static class Row implements Probe.App {
        public void run(Probe probe) throws Exception {
            probe.ready.incrementAndGet();
            try {
                Calls.row((String) probe.thing);
                probe.say("WENT ON");
            } finally {
                probe.say("RAN ITS FINALLY");
            }
        }
    }

    static class UsesBad implements Probe.App {
        public void run(Probe probe) {
            probe.ready.incrementAndGet();
            Calls.useBad(0, probe.count, Calls.weak);
            probe.say("WENT ON");
        }
    }

    static class DeletesTwice implements Probe.App {
        public void run(Probe probe) {
            probe.ready.incrementAndGet();
            Calls.deleteTwice(probe.count);
            probe.say("WENT ON");
        }
    }

    static class FailsLate implements Probe.App {
        public void run(Probe probe) {
            probe.ready.incrementAndGet();
            Calls.failsLate(Calls.LOCK);
            probe.say("WENT ON");
        }
    }

    static class LoopsInCritical implements Probe.App {
        public void run(Probe probe) {
            probe.ready.incrementAndGet();
            Calls.loopsInCritical();
            probe.say("WENT ON");
        }
    }

    static class Collects implements Probe.App {
        public void run(Probe probe) {
            for (int i = 0; i < 20; i++) {
                WeakReference<Object> garbage = garbage();
                Runtime.getRuntime().gc();
                if (garbage.get() == null)
                    probe.count++;
            }
            probe.ready.incrementAndGet();
        }

        // a frame of its own: the caller's registers would keep the object
        static WeakReference<Object> garbage() {
            return new WeakReference<>(new Object());
        }
    }

    static class Works implements Probe.App {
        public void run(Probe probe) {
            probe.ready.incrementAndGet();
            while (!probe.go) {
                probe.count++;
                Thread.yield();
            }
        }
    }
}
