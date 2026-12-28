// SPDX-License-Identifier: MIT
import java.lang.reflect.Field;

public class Main {
    static native void paint();
    static native int used();
    static native int fork(int seconds);
    static native void leave(String line);

    static final int INITIALIZED = 14; // ClassStatus
    static final int MOST = 96 << 10; // of kInitializerStack

    static int need;

    /** Initializes it in each frame on the way back from a full stack, until that ends well or not by an overflow. */
    static boolean deep(Class<?> type) {
        boolean done = false;
        try {
            done = deep(type);
        } catch (StackOverflowError e) {
            // here is the end of the stack
        }
        if (done)
            return true;
        try {
            paint();
            Class.forName(type.getName(), true, null);
            need = used();
            return true;
        } catch (StackOverflowError e) {
            return false;
        } catch (Throwable e) {
            return true; // its status says it
        }
    }

    static void child(Class<?> type, Field status) throws Exception {
        Thread thread = new Thread(() -> deep(type));
        thread.start();
        thread.join();
        String line = status.getInt(type) >>> 28 != INITIALIZED ? "BROKEN: " : need > MOST ? "NEEDS " + need + ": " : "";
        if (line.isEmpty() && System.getProperty("all") != null)
            line = "need " + need + ": ";
        leave(line.isEmpty() ? "" : line + type.getName() + "\n");
    }

    public static void main(String[] args) throws Exception {
        System.loadLibrary("initstack");
        Field status = Class.class.getDeclaredField("status");
        status.setAccessible(true);
        int classes = 0;
        for (String name : Names.ALL) {
            Class<?> type = Class.forName(name, false, null);
            if (status.getInt(type) >>> 28 == INITIALIZED)
                continue;
            classes++;
            // a child hangs at once if another thread of the VM held a lock when it was made
            int child = 3;
            for (int tries = 0; child == 3 && tries < 3; tries++)
                child = fork(20);
            if (child == 0)
                child(type, status);
            if (child != 1)
                System.out.println((child == 2 ? "CRASHES: " : "DOESN'T END: ") + name);
        }
        System.out.println(classes < 1000 ? "ONLY " + classes + " CLASSES" : "over 1000 classes");
    }
}
