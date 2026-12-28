// SPDX-License-Identifier: MIT
import dalvik.system.VMRuntime;
import java.util.Arrays;

public class Main {
    static final int MB = 1 << 20, TOTAL = 64 * MB, RELEASED = 48 * MB;

    public static void main(String[] args) throws Exception {
        System.loadLibrary("releasedpages");
        check("large arrays", MB);
        check("small arrays", 1000);
    }

    static void check(String what, int size) throws InterruptedException {
        long full = fill(size);
        long freed = 0;
        // the heap's own trim comes some seconds after a collection
        for (long end = System.nanoTime() + 20_000_000_000L; freed < RELEASED && System.nanoTime() < end; Thread.sleep(50)) {
            Runtime.getRuntime().gc();
            VMRuntime.getRuntime().trimHeap();
            freed = full - memory();
        }
        System.out.println(what + (freed >= RELEASED ? ": released" : ": " + freed / MB + " MB of " + TOTAL / MB + " released"));
    }

    /** The memory while the arrays live. */
    static long fill(int size) {
        byte[][] arrays = new byte[TOTAL / size][];
        for (int i = 0; i < arrays.length; i++) {
            arrays[i] = new byte[size];
            Arrays.fill(arrays[i], (byte) 1);
        }
        long full = memory();
        Arrays.fill(arrays, null);
        return full;
    }

    static long memory() {
        long bytes = footprint();
        if (bytes < 0)
            throw new IllegalStateException("the process's memory can't be read");
        return bytes;
    }

    static native long footprint();
}
