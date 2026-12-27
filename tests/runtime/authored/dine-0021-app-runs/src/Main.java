// SPDX-License-Identifier: MIT
import dalvik.system.PathClassLoader;
import java.lang.ref.CleanupDomain;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

public class Main {
    static final ThreadGroup OUTSIDE = Thread.currentThread().getThreadGroup();
    static long lastTag = 0xa0;

    /** What an embedder makes for one run of an app. */
    static class Run {
        final ThreadGroup group;
        final CleanupDomain domain;
        final long tag = ++lastTag;

        Run(String name) {
            group = new ThreadGroup(OUTSIDE.getParent(), name);
            domain = new CleanupDomain(group);
            setTag(group, tag);
        }

        // body on a thread of this run, to its end
        void call(Body body) throws Exception {
            callOn(new Thread(group, wrap(body)));
        }
    }

    interface Body {
        void run() throws Exception;
    }

    static class Finalizable {
        static volatile String in;
        static Finalizable kept;

        @Override protected void finalize() {
            in = Thread.currentThread().getThreadGroup().getName();
        }
    }

    /** A package context's loader: the package itself doesn't run, so it has no domain. */
    static class PackageLoader extends PathClassLoader implements CleanupDomain.Owner {
        PackageLoader() {
            super(System.getProperty("java.class.path"), ClassLoader.getSystemClassLoader().getParent());
        }

        @Override public CleanupDomain cleanupDomain() {
            return null;
        }
    }

    public static void main(String[] args) throws Exception {
        System.loadLibrary("appruns");
        Run b = new Run("b");
        members(new Run("a"), b);
        objects(new Run("a"), b);
        ended(new Run("a"), b);
        refusals(b);
        race(b);
        // the same code as a new run
        members(new Run("a"), b);
    }

    static void members(Run a, Run b) throws Exception {
        System.out.println("members");
        ThreadGroup beforeStart = new ThreadGroup(a.group, "sub");
        a.call(() -> {
            tag("a's thread", a);
            callOn(new Thread(wrap(() -> tag("made by it without a group", a))));
            callOn(new Thread(beforeStart, wrap(() -> tag("made in a subgroup", a))));
            ThreadGroup parent = Thread.currentThread().getThreadGroup().getParent();
            callOn(new Thread(parent, wrap(() -> {
                System.out.println(" group: " + Thread.currentThread().getThreadGroup().getName());
                tag("made in the parent group", a);
                callOn(new Thread(wrap(() -> tag("made by that one", a))));
            })));
            callOn(new Thread(new ThreadGroup(parent, "x"), wrap(() -> tag("made in a group beside its own", a))));
            callOn(new Thread(b.group, wrap(() -> tag("made in b's group", b))));
            Runtime.getRuntime().exec("true").waitFor();
        });
        System.out.println(" libcore's own thread is of no app: "
                + (Arrays.asList(threads(0)).contains("process reaper")
                        && !Arrays.asList(threads(a.tag)).contains("process reaper")));
    }

    static void objects(Run a, Run b) throws Exception {
        System.out.println("objects");
        ThreadGroup beforeStart = new ThreadGroup(a.group, "sub");
        callOn(new Thread(beforeStart, Main::makeFinalizable));
        finalized("made in a subgroup");
        a.call(() -> callOn(new Thread(OUTSIDE, Main::makeFinalizable)));
        finalized("made in a group of no app");

        PackageLoader loader = new PackageLoader();
        a.call(() -> makeOwned(loader));
        String[] in = new String[1]; // the properties are a's own
        for (int i = 0; i < 400 && in[0] == null; i++) {
            collect();
            a.call(() -> in[0] = System.getProperty("owned.finalized"));
            Thread.sleep(50);
        }
        System.out.println(" of a package that doesn't run: finalized in " + in[0]);

        // a's cleanup thread is idle now and would go on
        a.call(() -> Finalizable.kept = new Finalizable());
        stop(a.group);
        Finalizable.kept = null;
        finalized("of a shared class and an ended run");
        b.call(Main::makeFinalizable);
        finalized("of the other run");
    }

    static void ended(Run a, Run b) throws Exception {
        System.out.println("ended");
        AtomicInteger ran = new AtomicInteger();
        Thread[] made = new Thread[3];
        a.call(() -> {
            made[0] = new Thread(ran::incrementAndGet);
            made[1] = new Thread(OUTSIDE, ran::incrementAndGet);
            made[2] = new Thread(new ThreadGroup(a.group, "sub"), ran::incrementAndGet);
        });
        while (threads(a.tag).length > 0) // join returns before a thread has left the VM's list
            Thread.sleep(1);
        long attached = memberNew(a.group, false), joined = memberNew(a.group, true), other = memberNew(b.group, false);
        System.out.println(" in: " + memberIsIn(attached) + " " + memberIsIn(joined) + " " + memberIsIn(other));
        System.out.println(" a's threads: " + Arrays.toString(threads(a.tag)));

        System.out.println(" stop: " + stop(a.group) + ", again: " + stop(a.group));
        System.out.println(" a's threads: " + memberEnd(attached, false) + ", " + memberEnd(joined, false));
        System.out.println(" b's thread: " + memberEnd(other, false));
        System.out.println(" a's threads: " + Arrays.toString(threads(a.tag)));
        for (Thread thread : made)
            start(thread);
        start(new Thread(a.group, ran::incrementAndGet));
        System.out.println(" threads that ran: " + ran.get());

        long late = memberNew(a.group, false);
        System.out.println(" attached late: " + memberIsIn(late));
        memberEnd(late, false);
        late = memberNew(a.group, true);
        System.out.println(" joined late: " + memberIsIn(late) + ", tag " + memberTag(late) + ", " + memberEnd(late, false));

        long own = memberNew(b.group, false), beside = memberNew(b.group, false);
        System.out.println(" b's thread that marks itself: " + memberEnd(own, true) + ", one beside it: " + memberEnd(beside, false));
        b.call(() -> tag("b's new thread", b));
    }

    static void refusals(Run b) throws Exception {
        System.out.println("refusals");
        System.out.println(" stop a group of no app: " + stop(OUTSIDE));
        System.out.println(" stop a thread of no app: " + stopCurrent() + " " + isStopping());
        System.out.println(" a default group for attaches: " + setAttachGroup(b.group));
    }

    // a thread that is in a run after its stop has returned must be marked
    static void race(Run b) throws Exception {
        System.out.println("race");
        int escaped = 0, starts = 0, attaches = 0, joins = 0;
        for (int round = 0; round < 200; round++) {
            Run a = new Run("a");
            Starters starters = new Starters();
            raceStart(a.group, OUTSIDE);
            for (int i = 0; i < 3; i++)
                new Thread(a.group, starters).start();
            Thread.sleep(0, round * 10_000 % 999_999);
            stop(a.group);
            raceStopped();
            starters.stopped = true;
            int[] counts = raceEnd();
            while (threads(a.tag).length > 0)
                Thread.sleep(1);
            escaped += counts[0] + starters.escaped.get();
            starts += starters.refused.get();
            attaches += counts[1];
            joins += counts[2];
        }
        System.out.println(" threads that escaped: " + escaped);
        System.out.println(" refused starts, attaches, joins: " + (starts > 0) + " " + (attaches > 0) + " " + (joins > 0));
        b.call(() -> tag("b's new thread", b));
    }

    /** Each thread starts the next one, then stays until the stop has returned. */
    static class Starters implements Runnable {
        volatile boolean stopped;
        final AtomicInteger made = new AtomicInteger(), escaped = new AtomicInteger(), refused = new AtomicInteger();

        @Override public void run() {
            try {
                if (made.incrementAndGet() < 500) // a late stop on a busy machine
                    new Thread(OUTSIDE, this).start();
            } catch (IllegalThreadStateException e) {
                refused.incrementAndGet();
            }
            while (!stopped)
                Thread.yield();
            if (!isStopping())
                escaped.incrementAndGet();
        }
    }

    static void tag(String what, Run want) {
        System.out.println(" " + what + ": " + (currentTag() == want.tag && Thread.currentCleanupDomain() == want.domain));
    }

    static void start(Thread thread) throws InterruptedException {
        try {
            thread.start();
            System.out.println(" started");
        } catch (IllegalThreadStateException e) {
            System.out.println(" " + e.getMessage());
        }
        thread.join();
    }

    static void makeFinalizable() {
        new Finalizable();
    }

    static void makeOwned(ClassLoader loader) throws ReflectiveOperationException {
        loader.loadClass("Owned").newInstance();
    }

    static void finalized(String what) throws InterruptedException {
        await(() -> Finalizable.in != null);
        System.out.println(" " + what + ": finalized in " + Finalizable.in);
        Finalizable.in = null;
    }

    static void collect() {
        Runtime.getRuntime().gc();
        System.runFinalization();
    }

    // collects until then, for 20 s at most
    static void await(BooleanSupplier done) throws InterruptedException {
        for (int i = 0; i < 400 && !done.getAsBoolean(); i++) {
            collect();
            Thread.sleep(50);
        }
    }

    static Runnable wrap(Body body) {
        return () -> {
            try {
                body.run();
            } catch (Exception e) {
                e.printStackTrace(System.out);
            }
        };
    }

    static void callOn(Thread thread) throws InterruptedException {
        thread.start();
        thread.join();
    }

    static native void setTag(ThreadGroup group, long tag);
    static native long currentTag();
    static native boolean stop(ThreadGroup group);
    static native boolean isStopping();
    static native boolean stopCurrent();
    static native boolean setAttachGroup(ThreadGroup group);
    static native String[] threads(long tag);

    // a native thread that attaches to the group, or attaches without one and joins it
    static native long memberNew(ThreadGroup group, boolean join);
    static native boolean memberIsIn(long member);
    static native long memberTag(long member);
    // "goes on", "stops", or "left" for a stopping thread that could join a group of no app; it can mark
    // itself first
    static native String memberEnd(long member, boolean mark);

    static native void raceStart(ThreadGroup group, ThreadGroup outside);
    static native void raceStopped();
    static native int[] raceEnd();
}
