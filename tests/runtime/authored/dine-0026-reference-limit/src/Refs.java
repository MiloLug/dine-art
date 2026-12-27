// SPDX-License-Identifier: MIT
import dalvik.system.PathClassLoader;

/** JNI references as numbers. Apps call these too: a shared class. */
public class Refs {
    public static final int LIMIT = 51200;
    public static final Object LOCK = new Object();
    public static volatile boolean weak; // the kind that the case is about
    public static volatile int spare; // how many fill leaves out

    /** n more for the calling thread's app, 0 for a NULL. */
    public static native long[] add(boolean weak, Object object, int n);
    /** The same without the array: how many weren't NULL. */
    public static native int addMany(boolean weak, Object object, int n);
    public static native int lastAdded(); // what addMany counted, also when its caller has ended
    public static native void delete(boolean weak, long[] refs);
    public static native int index(long ref);
    public static native long count(long tag, boolean weak);
    public static native boolean stopping();
    public static native long tag();
    public static native void nullObject(); // a JNI error
    public static native void keepCritical(int[] array); // doesn't release it
    public static native void releaseWrong(int[] array, int[] other);
    public static native void exitWrong(Object lock); // enters its monitor and fails to exit it
    public static native void unattached(); // a JNI call on a thread that the VM doesn't know

    /** Up to the limit of the calling thread's app. */
    public static long[] fill() {
        return add(weak, LOCK, (int) (LIMIT - spare - count(tag(), weak)));
    }

    public static void load() throws Exception {
        new PathClassLoader(Embedder.CODE, Refs.class.getClassLoader()).loadClass("Apps$Works");
    }
}
