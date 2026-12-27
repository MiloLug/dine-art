// SPDX-License-Identifier: MIT
import android.system.ErrnoException;
import android.system.Os;

public class Apps {
    /** Sends itself the signals in thing, one after the other. */
    static class Kills implements Probe.App {
        public void run(Probe probe) {
            Thread.currentThread().setName("kills");
            int target = probe.count == Main.OWN_THREAD ? Os.gettid() : probe.count;
            probe.ready.incrementAndGet();
            try {
                for (int signal : (int[]) probe.thing) {
                    try {
                        Os.kill(target, signal);
                        probe.say(signal + " sent");
                    } catch (ErrnoException e) {
                        probe.say(e.getMessage());
                    }
                }
            } finally {
                probe.say("last line");
            }
        }
    }
}
