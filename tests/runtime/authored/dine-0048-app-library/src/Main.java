// SPDX-License-Identifier: MIT
import dalvik.system.PathClassLoader;
import java.lang.ref.WeakReference;

public class Main {
    static native int unloads();
    static native int beats();

    private static WeakReference<ClassLoader> loadGuest() throws Exception {
        // no parent with Guest: the second loader has its own
        ClassLoader loader = new PathClassLoader(System.getProperty("java.class.path"),
                                                 System.getProperty("java.library.path"), null);
        loader.loadClass("Guest").getMethod("run").invoke(null);
        return new WeakReference<>(loader);
    }

    public static void main(String[] args) throws Exception {
        System.loadLibrary("applibrary");
        WeakReference<ClassLoader> loader = loadGuest();
        for (int i = 0; loader.get() != null && i < 50; i++) {
            Runtime.getRuntime().gc();
            Thread.sleep(20);
        }
        System.out.println("loader is garbage: " + (loader.get() == null));
        Runtime.getRuntime().gc();   // the collection that cleared the reference unloads after it
        System.out.println("JNI_OnUnload calls: " + unloads());
        int before = beats();
        Thread.sleep(200);
        System.out.println("its thread runs: " + (beats() > before));
    }
}
