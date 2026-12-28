// SPDX-License-Identifier: MIT
import java.io.File;
import java.lang.reflect.Constructor;
import java.nio.file.Files;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

public class Main extends Embedder {
    static native String names(long tag); // " a b"
    static native void preload(String library);

    static final File HOLD = new File("hold"), REFUSE = new File("refuse");

    static Thread thread(Run run, String name, Runnable body) {
        Thread thread = new Thread(run.group, body, name);
        thread.setDaemon(true);
        return thread;
    }

    static void held() throws Exception {
        Run run = new Run("held");
        AtomicBoolean ran = new AtomicBoolean();
        HOLD.createNewFile();
        thread(run, "late", () -> ran.set(true)).start();
        System.out.println("a thread that is being made: " + run.threads() + " of the app:" + names(run.tag)
                + ", " + two.threads() + " of another");
        run.stop();
        System.out.println("  the run ends without it: " + run.ends(1));
        HOLD.delete();
        run.finish();
        System.out.println("  then " + run.threads() + ", its code ran: " + ran + ", the group is gone: " + run.group.isDestroyed());
    }

    static void heldForLong() throws Exception {
        Run run = new Run("held for long");
        HOLD.createNewFile();
        thread(run, "late", () -> {}).start();
        run.stop();
        System.out.println("a thread that takes longer than seven seconds to come:");
        await(20, () -> java.util.Arrays.toString(log()).contains(run.name));
        for (String line : log())
            if (line.contains(run.name))
                System.out.println("  " + line);
        HOLD.delete();
        run.finish();
    }

    static void refused() throws Exception {
        Run run = new Run("refused");
        REFUSE.createNewFile();
        try {
            thread(run, "never", () -> {}).start();
            System.out.println("STARTED");
        } catch (OutOfMemoryError e) {
            System.out.println("a thread that can't be made: OutOfMemoryError, " + run.threads() + " of the app");
        }
        REFUSE.delete();
        run.finish();
        System.out.println("  the group is gone: " + run.group.isDestroyed());
    }

    static final File HOLD_STARTER = new File("hold-starter");

    /**
     * run ends while the thread of that name is inside Thread.start for a thread of run. Gives the run's threads
     * but the starter once that start is over: one that it made would still be there.
     */
    static String endDuringStart(Run run, String starter, Body start) throws Exception {
        File written = new File("name");
        Files.write(written.toPath(), starter.substring(0, Math.min(15, starter.length())).getBytes());
        written.renameTo(HOLD_STARTER);
        start.run();
        if (!await(30, () -> startsOne(starter) && run.group.activeCount() > 0))
            System.out.println(starter + ": NOT IN Thread.start");
        run.stop();
        HOLD.createNewFile();
        HOLD_STARTER.delete();
        if (!await(30, () -> !startsOne(starter)))
            System.out.println(starter + ": STILL IN Thread.start");
        if (!await(30, () -> !names(run.tag).contains(starter) && !names(run.tag).contains("(starting or ending)")))
            System.out.println(starter + ": STILL THERE");
        String names = names(run.tag);
        HOLD.delete();
        return "made" + (names.isEmpty() ? " none" : names);
    }

    static boolean startsOne(String starter) {
        for (java.util.Map.Entry<Thread, StackTraceElement[]> entry : Thread.getAllStackTraces().entrySet())
            if (entry.getKey().getName().equals(starter) && entry.getValue().length > 0
                    && entry.getValue()[0].getMethodName().equals("nativeCreate"))
                return true;
        return false;
    }

    static void byAnother() throws Exception {
        Run run = new Run("by another");
        String[] got = {"STARTED"};
        Thread starter = new Thread(OUTSIDE, () -> {
            try {
                thread(run, "after", () -> {}).start();
            } catch (Throwable e) {
                got[0] = e.toString();
            }
        }, "starter");
        String made = endDuringStart(run, "starter", starter::start);
        starter.join();
        System.out.println("the end comes during a start by a thread of no app: " + made + ", " + got[0]);
        run.finish();
        System.out.println("  the group is gone: " + run.group.isDestroyed());
    }

    static void byItself() throws Exception {
        Run run = new Run("by itself");
        Constructor<?> code = run.loader.loadClass("Apps$Starts").getDeclaredConstructor(Probe.class);
        code.setAccessible(true);
        Thread starter = thread(run, "app-starter", (Runnable) code.newInstance(run.probe));
        String made = endDuringStart(run, "app-starter", starter::start);
        run.finish();
        System.out.println("by the app's own thread: " + made + ", it ends" + run.said() + ", the group is gone: " + run.group.isDestroyed());
    }

    static class Finalized {
        final AtomicInteger count;

        Finalized(AtomicInteger count) {
            this.count = count;
        }

        @Override protected void finalize() {
            count.incrementAndGet();
        }
    }

    /** Gives how often its finalizer has run. */
    static AtomicInteger drop(Run run) throws Exception {
        AtomicInteger count = new AtomicInteger();
        run.thread(() -> new Finalized(count)).joined();
        Runtime.getRuntime().gc();
        return count;
    }

    /** ART's own thread starts the one that runs a run's finalizers. */
    static void byTheDaemon() throws Exception {
        Run run = new Run("by the daemon");
        String made = endDuringStart(run, "ReferenceQueueDaemon", () -> {
            drop(run);
            if (!await(30, () -> run.threads() == 0))
                System.out.println("the dropping thread: STILL THERE");
        });
        run.finish();
        Run next = new Run("next");
        AtomicInteger finalized = drop(next);
        System.out.println("by ReferenceQueueDaemon: " + made + ", it goes on: " + await(30, () -> finalized.get() == 1)
                + ", the group is gone: " + run.group.isDestroyed());
        next.finish();
    }

    static void afterEnd() throws Exception {
        Run run = new Run("ended");
        run.stop();
        try {
            thread(run, "after", () -> {}).start();
            System.out.println("STARTED");
        } catch (IllegalThreadStateException e) {
            System.out.println("a thread after the end: IllegalThreadStateException, " + run.threads() + " of the app");
        }
        run.finish();
    }

    public static void main(String[] args) throws Exception {
        System.loadLibrary("births");
        preload(new File("libhold.so").getAbsolutePath());
        begin("births", app -> {});
        byTheDaemon(); // first: an earlier run's garbage would make the daemon start other threads
        byAnother();
        byItself();
        held();
        heldForLong();
        refused();
        afterEnd();
        end();
    }
}
