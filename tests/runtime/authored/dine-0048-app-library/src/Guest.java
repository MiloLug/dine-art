// SPDX-License-Identifier: MIT
// loaded by Main's second loader
public class Guest {
    public static void run() {
        System.loadLibrary("applibrary");
        startThread();
    }

    private static native void startThread();
}
