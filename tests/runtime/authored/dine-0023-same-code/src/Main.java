// SPDX-License-Identifier: MIT
import android.system.Os;
import dalvik.system.PathClassLoader;
import java.io.FileDescriptor;
import java.io.FileInputStream;
import java.io.InputStream;
import java.lang.ref.CleanupDomain;
import java.util.function.BiConsumer;

public class Main {
    static final String CODE = System.getProperty("java.class.path").replace(".jar", "-ex.jar"); // beside it, on the phone too
    static long lastTag = 0xb0;

    /** What a run and Main tell each other. */
    public static class Probe {
        public volatile int beats, runsOfThisCode;
        public volatile boolean hangs, returned;
        public volatile String finished = "";
    }

    static class Run {
        final ThreadGroup group;
        final long tag = ++lastTag;
        final Probe probe = new Probe();

        /** in: what one thread more of it reads from, or null. */
        Run(InputStream in) throws Exception {
            group = new ThreadGroup(Thread.currentThread().getThreadGroup().getParent(), "same");
            new CleanupDomain(group);
            setTag(group, tag);
            ClassLoader loader = new PathClassLoader(CODE, Main.class.getClassLoader());
            @SuppressWarnings("unchecked")
            BiConsumer<Object, InputStream> app = (BiConsumer<Object, InputStream>) loader.loadClass("App").getDeclaredConstructor().newInstance();
            new Thread(group, () -> app.accept(probe, in)).start();
        }

        boolean beats() throws InterruptedException {
            int before = probe.beats;
            return await(() -> probe.beats > before + 10);
        }
    }

    interface Condition {
        boolean holds();
    }

    static boolean await(Condition condition) throws InterruptedException {
        for (int i = 0; i < 20_000; i++) {
            if (condition.holds())
                return true;
            Thread.sleep(1);
        }
        return false;
    }

    public static void main(String[] args) throws Exception {
        System.loadLibrary("samecode");
        Thread.setDefaultUncaughtExceptionHandler((thread, e) -> System.out.println("UNCAUGHT " + e));
        FileDescriptor[] pipe = Os.pipe();

        Run other = new Run(null);
        Run hung = new Run(new FileInputStream(pipe[0]));
        System.out.println("the reader hangs: " + await(() -> hung.probe.hangs));
        Run run = hung;
        for (int round = 1; round <= 10; round++) {
            boolean ran = run.beats();
            stop(run.group);
            int left = run == hung ? 1 : 0;
            Run stopped = run;
            boolean ended = await(() -> threads(stopped.tag) == left);
            int beats = stopped.probe.beats;
            run = new Run(null);
            System.out.println(round + ": " + (ran ? "ran" : "DID NOT RUN") + ", " + (ended ? "ended" : "STILL THERE")
                    + ", the new one " + (run.beats() ? "runs" : "DOES NOT RUN") + " with statics of its own: " + (run.probe.runsOfThisCode == 1)
                    + ", the other " + (other.beats() ? "goes on" : "STANDS STILL")
                    + ", the old one stands still: " + (stopped.probe.beats == beats));
        }
        System.out.println("the first one's threads: " + threads(hung.tag));
        Os.close(pipe[1]);
        Run last = run;
        stop(last.group);
        stop(other.group);
        System.out.println("all ended: " + await(() -> threads(hung.tag) + threads(last.tag) + threads(other.tag) == 0)
                + ", the reader went on in the app: " + hung.probe.returned);
        System.out.println("finally blocks: '" + other.probe.finished + hung.probe.finished + last.probe.finished + "'");
        System.out.println("monitors that nobody will release: " + ownerlessMonitors());
    }

    static native void setTag(ThreadGroup group, long tag);
    static native boolean stop(ThreadGroup group);
    static native int threads(long tag);
    static native int ownerlessMonitors();
}
