// SPDX-License-Identifier: MIT
import android.system.Os;
import dalvik.system.PathClassLoader;
import java.io.FileDescriptor;
import java.io.FileInputStream;
import java.lang.ref.CleanupDomain;
import java.lang.reflect.Field;
import java.nio.channels.spi.AbstractInterruptibleChannel;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.BrokenBarrierException;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.atomic.AtomicInteger;

public class Main {
    static final ThreadGroup OUTSIDE = Thread.currentThread().getThreadGroup();
    static final String CODE = System.getProperty("java.class.path").replace(".jar", "-ex.jar"); // beside it, on the phone too
    static final AtomicInteger uncaught = new AtomicInteger();
    static long lastTag = 0xa0;
    static volatile boolean racing;
    static Run two; // the app beside all the others

    /** What an embedder makes for one run of an app. */
    static class Run {
        final String name;
        final ThreadGroup group;
        final long tag = ++lastTag;
        final ClassLoader loader = new PathClassLoader(CODE, Main.class.getClassLoader());
        final Probe probe = new Probe();
        long stoppedAt;
        volatile long endedAt;

        Run(String name) {
            this.name = name;
            group = new ThreadGroup(OUTSIDE.getParent(), name);
            new CleanupDomain(group);
            setTag(group, tag);
        }

        Run start() throws Exception {
            Class<?> code = loader.loadClass("Apps$" + name);
            setNatives(loader.loadClass("Apps"), loader.loadClass("Apps$HeldByNative"));
            java.lang.reflect.Constructor<?> made = code.getDeclaredConstructor();
            made.setAccessible(true);
            Probe.App app = (Probe.App) made.newInstance();
            return thread(() -> app.run(probe));
        }

        Run thread(Body body) {
            Thread thread = new Thread(group, () -> {
                try {
                    body.run();
                } catch (Exception e) {
                    probe.say("threw " + e);
                }
            });
            thread.setDaemon(true); // one may be left over at the end
            thread.start();
            return this;
        }

        Run ready(int threads) throws InterruptedException {
            if (!await(30, () -> probe.ready.get() >= threads))
                System.out.println(name + ": NOT READY");
            return this;
        }

        Run stop() {
            stoppedAt = System.nanoTime();
            Main.stop(group);
            return this;
        }

        int threads() {
            return Main.threads(tag);
        }

        boolean ends(int seconds) throws InterruptedException {
            return await(seconds, () -> threads() == 0);
        }

        // stopped, and where it had to get its threads out of, it did
        void report() throws InterruptedException {
            boolean ended = ends(30);
            System.out.println(name + ": " + (ended ? "ended" : "STILL THERE") + said());
        }

        /** Notes when it ends while Main does something else. */
        void watch() {
            Thread watcher = new Thread(() -> {
                try {
                    if (ends(60))
                        endedAt = System.nanoTime();
                } catch (InterruptedException e) {
                    throw new IllegalStateException(e);
                }
            });
            watcher.setDaemon(true);
            watcher.start();
        }

        /** report, with whether the deadline of five seconds had to pass. */
        void report(boolean atDeadline) throws InterruptedException {
            boolean ended = ends(30);
            long ms = ((endedAt == 0 ? System.nanoTime() : endedAt) - stoppedAt) / 1_000_000;
            String when = ms >= 4900 ? "at the deadline" : "before the deadline";
            System.out.println(name + ": " + (ended ? "ended " + when : "STILL THERE") + said()
                    + (ms >= 4900 == atDeadline ? "" : " WRONG: after " + ms + " ms"));
        }

        String said() {
            String said = probe.said();
            return said.isEmpty() ? "" : " [" + said + "]";
        }
    }

    interface Body {
        void run() throws Exception;
    }

    interface Condition {
        boolean holds() throws InterruptedException;
    }

    static boolean await(int seconds, Condition condition) throws InterruptedException {
        for (long end = System.nanoTime() + seconds * 1_000_000_000L; !condition.holds(); Thread.sleep(1))
            if (System.nanoTime() > end)
                return false;
        return true;
    }

    static Run run(String name) {
        return new Run(name);
    }

    /** Whether app two can take the monitor of each object now. */
    static void free(String what, Object... locks) throws InterruptedException {
        AtomicInteger taken = new AtomicInteger();
        two.thread(() -> {
            for (Object lock : locks) {
                synchronized (lock) {
                    taken.incrementAndGet();
                }
            }
        });
        if (!await(10, () -> taken.get() == locks.length))
            System.out.println(what + ": STILL LOCKED after " + taken);
    }

    public static void main(String[] args) throws Exception {
        System.loadLibrary("appstop");
        Thread.setDefaultUncaughtExceptionHandler((thread, e) -> {
            System.out.println("UNCAUGHT " + e);
            uncaught.incrementAndGet();
        });
        two = new Run("two");
        String only = System.getProperty("only");
        if (only != null) {
            Main.class.getDeclaredMethod(only).invoke(null);
        } else {
            running();
            waiting();
            monitors();
            held();
            initializers();
            beyondTheBound();
            untilTheDeadline();
        }
        System.out.println("uncaught: " + uncaught);
        await(10, () -> threads(two.tag) == 0);
        System.out.println("monitors that nobody will release: " + ownerlessMonitors());
    }

    static void running() throws Exception {
        for (String name : new String[] {"LoopGoto", "LoopIf", "LoopSwitch", "LoopCatch", "EntryRunnable", "EntryStream", "EntryIterator",
                "EntryReflection", "EntryProxy", "DeepStack", "AppInit", "Garbage", "PrivateMonitor"}) {
            Run a = run(name).start().ready(1);
            Thread.sleep(20);
            a.stop().report(false);
        }
        Run deep = run("DeepLocks").start();
        if (!await(30, () -> deep.probe.count == 1))
            System.out.println("DeepLocks: NO OVERFLOW");
        deep.stop().report(false);
        run("ManyThreads").start().ready(1000).stop().report(false);

        for (String name : new String[] {"Polymorphic", "Custom"}) {
            Run a = run(name).start().ready(1).stop();
            a.probe.go = true;
            a.ends(30);
            System.out.println(name + ": " + a.probe.count + " " + a.probe.thing + a.said());
        }

        Run attached = run("AttachedCalls").start().ready(100);
        await(10, () -> attached.threads() == 1);
        attached.stop().report(false);

        // others want the lock of the thread list, so an attaching thread waits for it
        int unmarked = 0;
        racing = true;
        for (int n = 0; n < 3; n++)
            new Thread(() -> {
                while (racing)
                    threads(0);
            }).start();
        for (int n = 0; n < 2000; n++)
            unmarked += attachRace(run("AttachRace").group, n % 200 * 2000);
        racing = false;
        System.out.println("AttachRace: " + unmarked + " attached to an ended run");

        // one that reaches no suspend point holds up neither the call nor another run
        Run beside = run("LoopGoto").start().ready(1);
        System.gc(); // one while the thread is in its native would wait for it, and all with it
        Run runnable = run("StaysRunnable").start();
        await(30, Main::isRunnable);
        runnable.stop();
        long ms = (System.nanoTime() - runnable.stoppedAt) / 1_000_000;
        beside.stop().report(false);
        System.out.println("StaysRunnable: " + runnable.threads() + " meanwhile, the call took " + (ms < 5000 ? "no time" : ms + " ms"));
        leaveRunnable();
        runnable.report();

        Run a = run("LoopGoto").start().ready(1), b = run("LoopIf").start().ready(1);
        Thread other = new Thread(a::stop);
        other.start();
        b.stop();
        other.join();
        a.stop();
        a.report(false);
        b.report(false);
    }

    static void waiting() throws Exception {
        for (String name : new String[] {"Wait", "Sleep", "Park", "PoolWorkers", "SleepWithOverride", "ReadChannel", "Select"}) {
            Run a = run(name).start().ready(name.equals("PoolWorkers") ? 3 : 1);
            Thread.sleep(50);
            a.stop().report(false);
        }
        waitForBarrier();
        lateBarrier();
        twoChannels();
    }

    /** Its app frames end two seconds after the stop: the interruptions it gets count from there. */
    static void lateBarrier() throws Exception {
        Run a = run("LateBarrier").start().ready(1);
        two.thread(() -> atBarrier(Shared.LATE_BARRIER));
        await(10, () -> Shared.LATE_BARRIER.getNumberWaiting() == 1);
        a.stop();
        Thread.sleep(2000);
        a.probe.go = true;
        a.report(false);
        if (!await(10, Shared.LATE_BARRIER::isBroken))
            System.out.println("LATE BARRIER NOT BROKEN");
    }

    static void waitForBarrier() throws Exception {
        Run a = run("WaitForBarrier").start().ready(1);
        two.thread(() -> atBarrier(Shared.BARRIER));
        await(10, () -> Shared.BARRIER.getNumberWaiting() == 2);
        a.stop().report(false);
        if (!await(10, Shared.BARRIER::isBroken))
            System.out.println("BARRIER NOT BROKEN");
        Shared.BARRIER.reset();
    }

    static void atBarrier(CyclicBarrier barrier) throws InterruptedException {
        try {
            barrier.await();
        } catch (BrokenBarrierException e) {
            // the other app's part has ended
        }
    }

    /** The helper of the first one hangs on a lock that app two holds. */
    static void twoChannels() throws Exception {
        Run a = run("ReadChannel").start().ready(1).start().ready(2);
        Object[] channels = new Object[2];
        // each thread overwrites the other's; one of the two is enough to hang one helper
        channels[0] = a.probe.thing;
        Field field = AbstractInterruptibleChannel.class.getDeclaredField("closeLock");
        field.setAccessible(true);
        Object closeLock = field.get(channels[0]);
        Thread.sleep(50);
        synchronized (closeLock) {
            a.stop();
            if (!await(4, () -> a.threads() == 2)) // the thread in the first channel, its helper
                System.out.println("two channels: " + a.threads() + " THREADS");
            run("LoopGoto").start().ready(1).stop().report(false);
        }
        a.report();
    }

    static void monitors() throws Exception {
        Run a = run("EnterApp");
        synchronized (Shared.ENTER) {
            a.start().ready(1);
            Thread.sleep(50);
            a.stop().report(false);
        }

        a = run("DeadlockInApp");
        a.start().ready(1).start().ready(2);
        Thread.sleep(50);
        a.stop().report(false);

        stays("WaitReacquire", (app, holding) -> {
            app.start().ready(1);
            synchronized (app.probe.lock) {
                holding.run();
            }
        });
        stays("SyncNative", (app, holding) -> {
            app.start();
            await(10, () -> app.probe.lock != null);
            synchronized (app.probe.lock) {
                app.probe.go = true;
                app.ready(2);
                holding.run();
            }
        });
        stays("JniMonitor", (app, holding) -> {
            app.probe.lock = new Object();
            synchronized (app.probe.lock) {
                app.start().ready(1);
                holding.run();
            }
            free("JniMonitor", app.probe.lock);
        });
        stays("SharedClassLocked", (app, holding) -> {
            synchronized (Class.forName("Inits$Locked", false, Main.class.getClassLoader())) {
                app.start().ready(1);
                holding.run();
            }
        });
        System.out.println("class: " + Inits.Locked.touch());

        int got = 0;
        for (int n = 0; n < 100; n++) {
            Run contender = run("Contender");
            AtomicInteger taken = new AtomicInteger();
            synchronized (Shared.CONTENDED) {
                contender.start().ready(1);
                two.thread(() -> {
                    synchronized (Shared.CONTENDED) {
                        taken.incrementAndGet();
                    }
                });
                Thread.sleep(0, 1 + n * 9999);
                contender.stop();
            }
            if (await(5, () -> taken.get() == 1) && contender.ends(5))
                got++;
        }
        System.out.println("shared contender: " + got + " times");
    }

    interface WhileHeld {
        void run(Run a, Body holding) throws Exception;
    }

    /** A thread that waits for a monitor of ART's own or to go on, and so stays until it has it. */
    static void stays(String name, WhileHeld test) throws Exception {
        Run a = run(name);
        test.run(a, () -> {
            Thread.sleep(50);
            a.stop();
            Thread.sleep(300);
            System.out.println(name + ": " + a.threads() + " while the monitor is held");
        });
        a.report();
    }

    static void held() throws Exception {
        Run a = run("HeldEnds").start().ready(1).stop();
        int count = a.probe.count;
        await(20, () -> a.probe.count > count + 1000);
        a.probe.go = true;
        a.report(false);

        for (String name : new String[] {"HeldWaits", "HeldSleeps"})
            run(name).start().ready(1).stop().report(false);

        Run second = run("HeldSecondMonitor");
        second.probe.lock = new Object();
        synchronized (second.probe.lock) {
            second.start().ready(1);
            Thread.sleep(50);
            second.stop();
            Thread.sleep(300);
        }
        second.report(false);

        Run recursive = run("Recursive").start().ready(1).stop();
        Thread.sleep(200);
        recursive.probe.go = true;
        recursive.report(false);

        Run inNative = run("HeldByNative").start().ready(1).stop();
        Thread.sleep(200);
        System.out.println("HeldByNative: " + inNative.threads() + " in the block");
        inNative.probe.go = true;
        inNative.report(false);
        free("HeldByNative", Shared.anApps);

        Run unbalanced = run("UnbalancedEnds").start().ready(1).stop();
        Thread.sleep(200);
        System.out.println("UnbalancedEnds: " + unbalanced.threads() + " in the block");
        unbalanced.probe.go = true;
        unbalanced.report(false);
        Run endless = run("UnbalancedEndless");
        endless.probe.lock = new Object();
        endless.start().ready(1).stop().report(false);
        free("UnbalancedEndless", endless.probe.lock);

        Run own = run("OwnEndHeld").start().ready(1);
        own.ends(10);
        own.stop().report(false);

        int odd = 0;
        for (int n = 0; n < 20; n++) {
            Run swap = run("SwapLocks").start().ready(100).stop();
            if (!swap.ends(20) || swap.probe.count % 2 != 0)
                odd++;
        }
        for (int n = 0; n < 5; n++) {
            Run enters = run("EntersShared").start().ready(1).stop();
            if (!enters.ends(20) || enters.probe.count % 2 != 0)
                odd++;
        }
        System.out.println("SwapLocks, EntersShared: ended inside the shared block " + odd + " times");

        Run natives = run("NativeThrows").start().ready(1).stop();
        for (int n = 0; n < 20; n++)
            System.gc();
        int caught = natives.probe.count;
        await(20, () -> natives.probe.count > caught + 100);
        natives.probe.go = true;
        natives.report(false);
        free("held", Shared.ENDS, Shared.WAITS, Shared.SLEEPS, Shared.SECOND, Shared.RECURSIVE, Shared.OWN_END, Shared.SWAP,
                Shared.UNBALANCED);
    }

    static void initializers() throws Exception {
        run("InitSleeps").start().ready(1).stop().report(false);
        System.out.println("class: " + Inits.Sleeps.touch());

        Run a = run("InitCallsApp").start().ready(1).stop();
        int ready = a.probe.ready.get();
        await(20, () -> a.probe.ready.get() > ready + 1000);
        a.probe.go = true;
        a.report(false);
        System.out.println("class: " + Inits.CallsApp.touch());

        Run later = run("InitAfterStop").start().ready(1).stop();
        Thread.sleep(300);
        later.probe.go = true;
        later.report(false);
        System.out.println("class: " + Inits.Later.touch());

        Run interrupted = run("InitInterrupted").start().ready(1).stop();
        ((Thread) interrupted.probe.thing).interrupt();
        interrupted.report(false);
        System.out.println("class: " + Inits.Interrupted.touch());

        Inits.slow = two.probe;
        two.thread(() -> Inits.Slow.touch()).ready(1);
        Run waits = run("WaitForInit").start().ready(1);
        Thread.sleep(50);
        waits.stop();
        Run later2 = run("WaitForInitLater").start().ready(1).stop();
        later2.probe.go = true;
        long cpu = cpuMillis();
        Thread.sleep(1500);
        cpu = cpuMillis() - cpu;
        System.out.println("WaitForInit: " + waits.threads() + " while the class initializes, "
                + (cpu < 500 ? "asleep" : "BUSY: " + cpu + " ms"));
        two.probe.go = true;
        waits.report(false);
        later2.report(false);
        System.out.println("class: " + Inits.Slow.touch());
    }

    /** More references than the stop reads: a lock behind them counts as shared, and so does an app's own. */
    static void beyondTheBound() throws Exception {
        Shared.many = new Object[300_000];
        Object last = Shared.many[Shared.many.length - 1] = new Object();
        Run own = run("PrivateMonitor").start().ready(1);
        Run behind = run("HeldBehindMany").start().ready(1);
        int before = searchesCutShort();
        own.stop().watch();
        behind.stop();
        int count = behind.probe.count;
        await(20, () -> behind.probe.count > count + 1000);
        behind.probe.go = true;
        behind.report(false);
        free("HeldBehindMany", last);
        Run later = run("HeldBehindManyLater").start().ready(1).stop();
        later.probe.go = true;
        later.report(false);
        free("HeldBehindManyLater", last);
        own.report(true);
        System.out.println("searches cut short: " + (searchesCutShort() - before));
        Shared.many = null;
    }

    static int searchesCutShort() {
        int lines = 0;
        for (String line : log())
            if (line.contains("the search for shared objects ended"))
                lines++;
        return lines;
    }

    /** Side by side: each needs the five seconds. */
    static void untilTheDeadline() throws Exception {
        List<Run> held = new ArrayList<>();
        for (String name : new String[] {"HeldEndless", "HeldInMap", "HeldClass", "HeldLiteral", "HeldNoHandler", "HeldChannel"})
            held.add(run(name).start().ready(1));
        held.add(run("DeadlockInShared").start().start().ready(2));
        Run vectors = run("DeadlockOfVectors").start().start().ready(2);
        await(30, () -> {
            int before = vectors.probe.ready.get();
            Thread[] threads = new Thread[2];
            vectors.group.enumerate(threads);
            Thread.sleep(200);
            return vectors.probe.ready.get() == before && threads[0].getState() == Thread.State.BLOCKED
                    && threads[1].getState() == Thread.State.BLOCKED;
        });
        held.add(vectors);
        held.add(run("DeadlockOfThree").start().start().start().ready(3));
        held.add(run("DeadlockWithInitializer").start().start().ready(2));

        Object[] locks = {new Object(), new Object(), new Object()};
        Run withOther = run("DeadlockWithOther");
        withOther.probe.thing = locks;
        withOther.start().ready(1);
        two.thread(() -> Shared.both(locks[1], locks[0], withOther.probe, 2));
        withOther.ready(2);
        held.add(withOther);

        Run open = run("EnterInShared");
        open.probe.lock = new Object();
        Run endless = run("InitEndless").start().ready(1);
        Run ownEnd = run("InitOwnEnd").start().ready(1);
        Run read = run("LeftOverRead");
        FileDescriptor[] pipe = Os.pipe();
        read.probe.thing = new FileInputStream(pipe[0]);
        read.start().ready(1);
        Run trade = run("TradeLocks").start().start().ready(2);
        // Has the system's thread group: no new Run while it lives. It is stopped first, so that the
        // thread that wakes the others starts meanwhile.
        held.add(0, run("HeldGroup").start().ready(1));

        synchronized (open.probe.lock) {
            open.start().ready(1);
            synchronized (locks[2]) { // what the cleanup of withOther waits for
                Thread.sleep(50);
                for (Run a : held) {
                    a.stop();
                    a.watch();
                }
                open.stop();
                endless.stop();
                ownEnd.stop();
                read.stop();
                trade.stop();
                withOther.ready(3);
                Thread.sleep(500);
                System.out.println("TradeLocks: " + trade.threads() + " after the deadline");
                trade.probe.go = true;
            }
            await(30, () -> leftOver().size() == 4);
            System.out.println("EnterInShared: " + open.threads() + ", acquired " + open.probe.count);
        }
        for (Run a : held)
            a.report(true);
        open.report();
        trade.report();
        System.out.println("EnterInShared: acquired " + open.probe.count);
        System.out.println("class: " + Inits.InDeadlock.touch());

        System.out.println("left over: InitEndless " + endless.threads() + ", InitOwnEnd " + ownEnd.threads() + ", LeftOverRead " + read.threads());
        endless.probe.go = true;
        endless.report();
        System.out.println("class: " + Inits.Endless.touch());
        Os.close(pipe[1]);
        read.report();
        free("held to the deadline", Shared.ENDLESS, Shared.MAP.get("lock"), Inits.class, Shared.NO_HANDLER, Shared.CHANNEL, Shared.READ, locks[0], locks[1], locks[2]);
        leftOver().forEach(System.out::println);
    }

    static List<String> leftOver() {
        List<String> lines = new ArrayList<>();
        for (String line : log())
            if (line.contains("left over"))
                lines.add(line.replaceAll("Thread-[0-9]+", "a thread")
                        .replaceAll("(of InitEndless is left over: ).*, below", "$1anywhere in its loop, below"));
        lines.sort(null); // in the order of the runs' ends otherwise
        return lines;
    }

    static native int attachRace(ThreadGroup group, int delayNs);
    static native boolean isRunnable();
    static native void leaveRunnable();
    static native void setTag(ThreadGroup group, long tag);
    static native boolean stop(ThreadGroup group);
    static native boolean stopCurrent();
    static native int threads(long tag);
    static native int ownerlessMonitors();
    static native long cpuMillis();
    static native String[] log(); // the stop's log lines so far
    static native void setNatives(Class<?> apps, Class<?> heldByNative);
}
