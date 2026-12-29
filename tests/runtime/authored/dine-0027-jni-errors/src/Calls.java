// SPDX-License-Identifier: MIT
import java.lang.reflect.Method;

/** Natives that break JNI's rules. */
public class Calls {
    public static class Members {
        public Object object = "";
        public int integer = 7;
        public static Object staticObject = "";
        public static int staticInteger = 7;

        public Members() {
        }

        public Members(String string) {
        }

        public int method() {
            return 7;
        }

        public static int statik() {
            return 7;
        }

        public int takesString(String string) {
            Calls.called = true;
            return 7;
        }
    }

    /** A weak global reference to an object that is gone. */
    public static class Weak {
        final long weak;

        Weak() throws Exception {
            weak = newWeak();
            Runtime.getRuntime().gc();
        }

        // a frame of its own: the caller's registers would keep the object
        private static long newWeak() {
            return Calls.newWeak(new Object());
        }
    }

    public static final int DELETED_GLOBAL = 0, DELETED_WEAK = 1, DELETED_LOCAL = 2, CLEARED_WEAK = 3;
    public static final String[] KINDS = {"deleted global", "deleted weak global", "deleted local", "cleared weak global"};
    public static final Object LOCK = new Object();
    public static volatile boolean called, nested;
    public static Weak weak;

    public static void init() throws Exception {
        init(new Members(), Members.class.getMethod("method"), Members.class.getField("integer"));
        weak = new Weak();
    }

    /** What the row's native gives back, for one that returns an object. */
    public static Object row(String name) throws Exception {
        Method method = Calls.class.getDeclaredMethod(name, Object.class);
        // called directly: reflection would hide a wrong result's type
        switch (name) {
            case "returnsWrongType":
                return returnsWrongType(LOCK);
            case "returnsDeleted":
                return returnsDeleted(LOCK);
            default:
                return method.invoke(null, LOCK);
        }
    }

    public static void nested(Object lock) {
        exitsAnothers(lock);
        nested = true;
    }

    public static void popsDeletedBelow(Object lock) {
        popsDeleted(lock);
    }

    public static void popsNothingBelow(Object lock) {
        popsNothing(lock);
    }

    public static void leavesFrameBelow(Object lock) {
        leavesFrame(lock);
    }

    public static void nestedInCritical(Object lock) {
        waits();
    }

    public static void nestedKeepsCritical(Object lock) {
        keepsCritical(lock);
    }

    public static native void init(Object members, Method method, java.lang.reflect.Field field);
    public static native int uses();
    public static native String useName(int use);
    public static native boolean useBad(int use, int kind, Weak weak);
    public static native long newWeak(Object object);
    public static native void deleteTwice(int kind);
    public static native void wrongArgument(Object lock);
    public static native void wrongConstructorArgument(Object lock);
    public static native Object unconstructed(Object lock);
    public static native void popsDeleted(Object lock);
    public static native String popsDeletedFirst(Object lock);
    public static native String popsAfter(Object lock);
    public static native void popsNothing(Object lock);
    public static native void leavesFrame(Object lock);
    public static native String nestsPop(Object lock);
    public static native String nestsPush(Object lock);
    public static native void exitsDeleted(Object lock);
    public static native String badDescriptor(Object lock);
    public static native boolean nativeService();
    public static native void loopsInCritical();
    public static native int allocated();
    public static native void endLoop();
    public static native void nullReceiver(Object lock);
    public static native void nullNonvirtualReceiver(Object lock);
    public static native void releaseNullArray(Object lock);
    public static native void releaseNullString(Object lock);
    public static native void releaseOfNothing(Object lock);
    public static native void refusedCritical(Object lock);
    public static native void callInCritical(Object lock);
    public static native void nestsInCritical(Object lock);
    public static native void nestsKeptCritical(Object lock);
    public static native void keepsCritical(Object lock);
    public static native void keepsMonitor(Object lock);
    public static native void keepsMonitorOfDeleted(Object lock);
    public static native void exitsAnothers(Object lock);
    public static synchronized native void exitsItsOwn(Object lock);
    public static native void entersAndCalls(Object lock);
    public static native String returnsWrongType(Object lock);
    public static native String returnsDeleted(Object lock);
    public static native void otherThreadsEnv(Object lock);
    public static native void failsLate(Object lock);
    public static native boolean waits();
    public static native void go();
}
