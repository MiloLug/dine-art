// SPDX-License-Identifier: MIT
import java.util.concurrent.locks.ReentrantLock;

/** Shared classes whose initializers wait for a lock. */
public class InitsJuc {
    public static final ReentrantLock ONE = new ReentrantLock(), OTHER = new ReentrantLock();
    public static volatile Probe probe;

    public static class Locks {
        static {
            SharedJuc.both(ONE, OTHER, probe, 2);
        }

        public static String touch() {
            return "good";
        }
    }
}
