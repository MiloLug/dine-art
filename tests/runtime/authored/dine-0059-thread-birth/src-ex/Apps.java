// SPDX-License-Identifier: MIT
public class Apps {
    static class Starts implements Runnable {
        private final Probe probe;

        Starts(Probe probe) {
            this.probe = probe;
        }

        @Override public void run() {
            try {
                new Thread(() -> probe.say("RAN")).start();
                probe.say("STARTED");
            } catch (Throwable e) {
                probe.say("CAUGHT " + e);
            } finally {
                probe.say("FINALLY");
            }
        }
    }
}
