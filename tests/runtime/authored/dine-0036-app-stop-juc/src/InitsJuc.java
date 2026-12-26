// SPDX-License-Identifier: MIT
import java.io.Serializable;
import java.util.concurrent.locks.ReentrantLock;

/** Shared classes whose initializers wait for a lock. */
public class InitsJuc {
    public static final ReentrantLock ONE = new ReentrantLock(), OTHER = new ReentrantLock();
    public static volatile Probe probe;

    public static final Probe base = new Probe();

    /** Its descriptor asks for the constant, which needs the initializer. */
    public static class Base implements Serializable {
        private static final long serialVersionUID = wait7();

        private static long wait7() {
            base.untilGo();
            return 7;
        }
    }

    public static class Derived extends Base {
        private static final long serialVersionUID = 8;
    }

    public static class Locks {
        static {
            SharedJuc.both(ONE, OTHER, probe, 2);
        }

        public static String touch() {
            return "good";
        }
    }
}
