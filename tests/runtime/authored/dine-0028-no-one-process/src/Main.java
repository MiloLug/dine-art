// SPDX-License-Identifier: MIT
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.lang.ref.WeakReference;

public class Main extends Embedder {
    public static void main(String[] args) throws Exception {
        if (args[0].equals("child")) {
            begin("references", app -> {});
            Main.class.getDeclaredMethod(args[1]).invoke(null);
            Runtime.getRuntime().halt(0);
        }
        System.out.println("without the option");
        String without = "";
        child(without, "asks");
        child(without, "holes");
        child(without, "weakHoles");
        child(without, "overflows");
        child(without, "errs");
        child(without + " -Xcheck:jni", "errs");
        System.out.println("with the option and no hook");
        String with = " -Xone-process";
        child(with, "leaks");
        child(with, "errs");
        child(with + " -Xcheck:jni", "errs");
        System.out.println("with both");
        child(with + " -Xcheck:jni", "unattached");
        child(with + " -Xgc:SS", "criticalOfEnded");
        child(with + " -Xgc:SS -Xcheck:jni", "criticalOfLiving");
        child(with + " -Xgc:SS", "criticalReleasedWrong");
        child(with, "monitorOfLiving");
    }

    static void asks() {
        System.out.println("hook set: " + Failures.hook() + ", counted: " + Refs.count(two.tag, false));
    }

    static void holes() {
        Refs.add(false, Refs.LOCK, 1000);
        fillHoles(false);
    }

    static void weakHoles() {
        fillHoles(true);
    }

    /** Fills the table to its last entry, makes holes below and uses them. */
    static void fillHoles(boolean weak) {
        long[] low = Refs.add(weak, Refs.LOCK, 100);
        while (Refs.index(Refs.add(weak, Refs.LOCK, 1)[0]) < Refs.LIMIT - 1) {
        }
        Refs.delete(weak, low);
        long[] again = Refs.add(weak, Refs.LOCK, 100);
        int below = 0;
        for (long ref : again)
            below += Refs.index(ref) < Refs.LIMIT - 1 ? 1 : 0;
        System.out.println(below + " in the holes of a full table");
    }

    static void overflows() {
        Refs.add(false, Refs.LOCK, Refs.LIMIT + 1);
        System.out.println("WENT ON");
    }

    static void leaks() throws Exception {
        two.thread(() -> {
            two.probe.ready.incrementAndGet();
            Refs.add(false, Refs.LOCK, Refs.LIMIT + 1);
        }).ready(1).ends(10);
        System.out.println("WENT ON");
    }

    static void errs() {
        Refs.nullObject();
        System.out.println("WENT ON");
    }

    static void unattached() {
        Failures.hook();
        Refs.unattached();
        System.out.println("WENT ON");
    }

    /** A critical array that a thread's end leaves behind, with a collector that moves objects. */
    static void criticalOfEnded() throws Exception {
        two.thread(() -> {
            two.probe.ready.incrementAndGet();
            Refs.keepCritical(new int[8]);
        }).ready(1).ends(10);
        System.out.println("a GC collects: " + collects());
    }

    /** The same after the native method of a thread that lives on. */
    static void criticalOfLiving() throws Exception {
        Failures.hook();
        Refs.keepCritical(new int[8]);
        System.out.println("a GC collects: " + collects());
    }

    static void criticalReleasedWrong() throws Exception {
        Failures.hook();
        Refs.releaseWrong(new int[8], new int[8]);
        System.out.println("hook calls: " + Failures.take().size() + ", a GC collects: " + collects());
    }

    /** Nothing would exit it, and every app may need it. */
    static void monitorOfLiving() throws Exception {
        Failures.hook();
        Refs.exitWrong(Refs.LOCK);
        System.out.println("WENT ON");
    }

    private static boolean collects() {
        WeakReference<Object> gone = garbage();
        Runtime.getRuntime().gc();
        return gone.get() == null;
    }

    // a frame of its own: the caller's registers would keep the object
    private static WeakReference<Object> garbage() {
        return new WeakReference<>(new Object());
    }

    /** Prints what the child says, up to its fatal error: the dump that follows takes long. */
    static void child(String options, String method) throws Exception {
        ProcessBuilder builder = new ProcessBuilder("sh", "-c", "exec dalvikvm" + options + " -Xint -Xusejit:false -Xnorelocate"
                + " -Djava.library.path=\"$LIBRARIES\" -cp \"$CLASSES\" Main child " + method);
        builder.environment().put("CLASSES", System.getProperty("java.class.path"));
        builder.environment().put("LIBRARIES", System.getProperty("java.library.path"));
        builder.environment().put("ANDROID_LOG_TAGS", "*:f");
        builder.redirectErrorStream(true);
        Process process = builder.start();
        System.out.println(" " + method + (options.contains("check") ? ", CheckJNI on" : ""));
        BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream()));
        for (String line; (line = reader.readLine()) != null; ) {
            boolean fatal = line.matches("JNI .*(ERROR|reference table|unattached).*");
            System.out.println((fatal ? "  fatal: " : "  ") + line);
            if (fatal) {
                process.destroyForcibly();
                return;
            }
        }
        System.out.println("  exit " + process.waitFor());
    }
}
