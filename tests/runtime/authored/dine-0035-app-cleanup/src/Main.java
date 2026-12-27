// SPDX-License-Identifier: MIT
import com.android.okhttp.ConnectionPool;
import com.android.okhttp.okio.AsyncTimeout;
import java.io.File;
import java.io.FileInputStream;
import java.lang.ref.CleanupDomain;
import java.lang.ref.CleanupWorker;
import java.lang.ref.PhantomReference;
import java.lang.ref.Reference;
import java.lang.ref.ReferenceQueue;
import java.lang.ref.WatchedWork;
import java.lang.ref.Watchdog;
import java.lang.ref.WeakReference;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.Socket;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import sun.misc.Cleaner;

public class Main extends Embedder {
    private static final String[] CHILDREN = {"failures", "daemonFails", "okhttp", "groupLocks", "fullHeap", "hangsInFullHeap", "natives",
            "afterEnd", "hangsAfterEnd", "oneKicker", "runTimeouts", "slowInTime",
            "noThreadForRun", "hangs with the VM's handler", "hangs, the handler throws", "hangs without a handler", "a Cleaner hangs",
            "daemonHangs", "noMoreThreads"};

    public static void main(String[] args) throws Exception {
        countsUncaught = false;
        begin("appcleanup", app -> bind(app.loadClass("Apps$Natives"), app.loadClass("Apps$NativeFinalizer"),
                app.loadClass("Apps$HangsInNative")));
        if (args.length == 2) {
            boolean ends = args[1].equals("daemonHangs") || args[1].equals("noMoreThreads");
            Hooks.set(true, true, ends);
            two.thread(() -> {}).joined();
            if (args[1].contains(" "))
                hangs(args[1]);
            else
                Main.class.getDeclaredMethod(args[1]).invoke(null);
            Hooks.none("at the end");
            // not the end of main: a daemon whose wait is over during DestroyJavaVM crashes
            Runtime.getRuntime().haltVm(0);
        }
        String only = System.getProperty("only");
        String[] names = only != null ? new String[] {only} : CHILDREN;
        Hooks.Child[] children = new Hooks.Child[names.length];
        for (int i = 0; i < names.length; i++)
            children[i] = names[i].endsWith("ullHeap") ? new Hooks.Child(names[i], "-Xone-process", "-Xmx32m")
                    : new Hooks.Child(names[i], "-Xone-process");
        for (Hooks.Child child : children)
            child.report();
    }

    static native void bind(Class<?> natives, Class<?> finalizer, Class<?> sleeper);
    static native int nativesRan();
    static native boolean limitThreads(boolean limit); // to those there are

    // what the shared threads do for a run, or for no app

    static class Cleaned {
        final AtomicInteger finalized = new AtomicInteger(), cleaned = new AtomicInteger();
        final ReferenceQueue<Object> queue = new ReferenceQueue<>();
        Reference<Object> weak;
        boolean enqueued;

        // The objects are in no frame that goes on.
        void make() {
            new Shared.Finalized(finalized::incrementAndGet);
            Cleaner.create(new Object(), cleaned::incrementAndGet);
            weak = new WeakReference<>(new Object(), queue);
        }

        boolean done() {
            enqueued |= queue.poll() != null;
            return finalized.get() == 1 && cleaned.get() == 1 && enqueued;
        }
    }

    static boolean collectUntil(int seconds, Check done) throws InterruptedException {
        return await(seconds, () -> {
            if (done.holds())
                return true;
            Runtime.getRuntime().gc();
            Thread.sleep(20);
            return done.holds();
        });
    }

    /** Each of the runs, two and no app still get their references, Cleaners and finalizers. */
    static void works(String what, Run... runs) throws Exception {
        Cleaned[] all = new Cleaned[runs.length + 2];
        for (int i = 0; i < all.length; i++) {
            Cleaned objects = all[i] = new Cleaned();
            if (i == 0) {
                Thread thread = new Thread(OUTSIDE.getParent(), objects::make);
                thread.start();
                thread.join();
            } else {
                (i == 1 ? two : runs[i - 2]).thread(objects::make).joined();
            }
        }
        collectUntil(20, () -> {
            boolean done = true;
            for (Cleaned objects : all)
                done &= objects.done();
            return done;
        });
        StringBuilder said = new StringBuilder(what).append(": the rest goes on");
        for (int i = 0; i < all.length; i++)
            if (!all[i].done())
                said.append(", NOT IN ").append(i == 0 ? "no app" : i == 1 ? "two" : runs[i - 2].name).append(": ")
                        .append(all[i].finalized).append(all[i].cleaned).append(all[i].enqueued);
        System.out.println(said);
    }

    static void make(Runnable body) throws InterruptedException {
        Thread thread = new Thread(body);
        thread.start();
        thread.join();
        Runtime.getRuntime().gc();
    }

    /** Starts the app and collects until it is ready. */
    static Run collected(String name) throws Exception {
        Run a = run(name).start().joined();
        if (!collectUntil(20, () -> a.probe.ready.get() > 0))
            System.out.println(name + ": NOT READY");
        return a;
    }

    static void failures() throws Exception {
        Run a = run("CleanerThrows").start().joined();
        Runtime.getRuntime().gc();
        Hooks.next("an app's Cleaner throws", a);
        works("after it", a);

        a = collected("CleanerLoops");
        AtomicInteger behind = new AtomicInteger();
        a.thread(() -> Cleaner.create(new Object(), behind::incrementAndGet)).joined();
        Runtime.getRuntime().gc();
        Thread.sleep(200);
        a.stop().report();
        Hooks.none("a stop in a Cleaner");
        System.out.println("behind it: " + await(10, () -> behind.get() == 1));
        works("after it");

        make(() -> Cleaner.create(new Object(), () -> {
            throw new IllegalStateException("of no app");
        }));
        Hooks.next("no app's Cleaner throws", null);
        works("after it");
        make(() -> new Shared.Finalized(() -> {
            throw new Error() {
                @Override public String toString() {
                    throw new IllegalStateException("in toString");
                }
            };
        }));
        works("no app's finalizer throws");
        // no finalizer reference: the loop itself fails
        ReferenceQueue<Object> finalizers = (ReferenceQueue<Object>) get(CleanupWorker.class, CleanupWorker.VM, "finalizers");
        WeakReference[] wrong = new WeakReference[1];
        make(() -> wrong[0] = new WeakReference<>(new Object(), finalizers));
        Hooks.next("no app's cleanup thread", null);
        works("after it");
    }

    static Object get(Class<?> c, Object object, String name) throws Exception {
        Field field = c.getDeclaredField(name);
        field.setAccessible(true);
        return field.get(object);
    }

    /** A list of cleared references whose end is missing. */
    static void daemonFails() throws Exception {
        WeakReference<Object> broken = new WeakReference<>(new Object());
        Field next = Reference.class.getDeclaredField("pendingNext");
        next.setAccessible(true);
        next.set(broken, null);
        Method add = ReferenceQueue.class.getDeclaredMethod("add", Reference.class);
        add.setAccessible(true);
        for (boolean added = false; !added; Thread.sleep(1)) {
            synchronized (ReferenceQueue.PENDING_LOCK) {
                // behind another pending reference it would fail here and not in the daemon
                if (added = ReferenceQueue.unenqueued == null)
                    add.invoke(null, broken);
            }
        }
        Hooks.next("ReferenceQueueDaemon", null);
        works("after it");
    }

    static void okhttp() throws Exception {
        AtomicInteger fired = new AtomicInteger();
        for (int i = 0; i < 2; i++) {
            boolean fails = i == 0;
            AsyncTimeout timeout = new AsyncTimeout() {
                @Override protected void timedOut() {
                    fired.incrementAndGet();
                    if (fails)
                        throw new IllegalStateException("of a timeout");
                }
            };
            timeout.timeout(50, TimeUnit.MILLISECONDS);
            timeout.enter();
            if (fails)
                Hooks.next("okio", null);
        }
        System.out.println("fired: " + await(10, () -> fired.get() == 2));

        ConnectionPool pool = new ConnectionPool(5, 1);
        AtomicInteger closed = new AtomicInteger();
        Object[] connections = new Object[3];
        for (int i = 0; i < 3; i++)
            connections[i] = connection(pool, i, closed);
        Method add = ConnectionPool.class.getDeclaredMethod("addConnection", connections[0].getClass());
        add.setAccessible(true);
        synchronized (pool) {
            add.invoke(pool, connections[0]);
            add.invoke(pool, connections[1]);
        }
        Hooks.next("ConnectionPool", null);
        System.out.println("the other is closed: " + await(10, () -> closed.get() == 1));
        synchronized (pool) {
            add.invoke(pool, connections[2]);
        }
        System.out.println("a later one: " + await(10, () -> closed.get() == 2));

        // none is evicted, so that the round itself fails
        ConnectionPool lasting = new ConnectionPool(5, TimeUnit.DAYS.toMillis(1000));
        synchronized (lasting) {
            add.invoke(lasting, connection(lasting, 3, closed));
        }
        Hooks.next("a round of ConnectionPool", null);
        System.out.println("the next round: " + await(10, () -> closed.get() == 3));
    }

    private static Object connection(ConnectionPool pool, int number, AtomicInteger closed) throws Exception {
        Class<?> c = Class.forName("com.android.okhttp.Connection");
        Constructor<?> constructor = c.getDeclaredConstructors()[0];
        constructor.setAccessible(true);
        Object connection = constructor.newInstance(pool, null);
        Field socket = c.getDeclaredField("socket");
        socket.setAccessible(true);
        AtomicInteger asked = new AtomicInteger();
        socket.set(connection, new Socket() {
            @Override public boolean isClosed() {
                if (number == 3 && asked.getAndIncrement() == 0)
                    throw new IllegalStateException("of isClosed");
                return true;
            }

            @Override public void close() {
                if (number == 0)
                    throw new IllegalStateException("of a socket");
                closed.incrementAndGet();
            }
        });
        return connection;
    }

    static void groupLocks() throws Exception {
        Run a = run("HoldsGroups");
        ThreadGroup service = new ThreadGroup(OUTSIDE.getParent(), "service");
        a.probe.thing = service;
        a.start().ready(1);
        long start = System.nanoTime();
        Thread only = new Thread(service, () -> {});
        only.start();
        only.join(10_000);
        System.out.println("the last thread of a group of no app: " + (only.isAlive() ? "HANGS" : "ended"));
        works("its groups locked");
        while (System.nanoTime() - start < 11_000_000_000L)
            Thread.sleep(100);
        works("for long");
        a.probe.go = true;
        a.joined();

        Run b = run("InterruptHangs").start().ready(1);
        works("a hanging interrupt()", b);
        b.stop().report();

        a = run("WaitsForGroup").start().joined();
        System.out.println("waits for a group:" + a.said());
    }

    static void fullHeap() throws Exception {
        Run a = run("FillsHeap");
        a.probe.count = 3_000;
        a.start().joined(); // this thread has to allocate nothing meanwhile
        System.out.println("full:" + a.said());
        works("a full heap");
    }

    /** Work that can't tell at once that it hangs. */
    static class Full extends WatchedWork {
        private int calls;
        volatile int told;

        Full(Watchdog watchdog) {
            begin(this);
            watchdog.add(this);
        }

        @Override protected Runnable hangs(Object item) {
            if (++calls <= 3)
                throw new OutOfMemoryError();
            return () -> told++;
        }

        @Override public String toString() {
            return "told " + told;
        }
    }

    /** No app's finalizer is over the limit while an app, one of whose finalizers takes long, fills the heap. */
    static void hangsInFullHeap() throws Exception {
        Hooks.keepErrors(); // which may get lines or not
        AtomicInteger hang = new AtomicInteger();
        make(() -> new Shared.Finalized(new Shared.Hangs(hang, 60_000)));
        Run a = run("Slow").start().joined();
        Runtime.getRuntime().gc();
        await(10, () -> hang.get() == 1);
        Object worker = get(CleanupDomain.class, a.domain, "worker");
        Object loop, own = null;
        while ((loop = get(CleanupWorker.class, worker, "loop")) == null
                || (own = get(loop.getClass(), loop, "watchdog")) == null)
            Thread.sleep(10);
        Full[] works = {new Full(Watchdog.VM), new Full((Watchdog) own)};
        a.probe.thing = a.loader.loadClass("Apps$FillsHeap").getDeclaredConstructors()[0];
        a.probe.count = 12_000;
        a.thread(() -> {
            java.lang.reflect.Constructor<?> made = (java.lang.reflect.Constructor<?>) a.probe.thing;
            made.setAccessible(true);
            ((Probe.App) made.newInstance()).run(a.probe);
        }).joined();
        System.out.println("full:" + a.said());
        Hooks.next("the hang", null);
        await(20, () -> works[0].told + works[1].told >= 2);
        System.out.println("no app: " + works[0] + "; the run: " + works[1]);
        works("a full heap", a);
    }

    static void natives() throws Exception {
        Run a = run("CallsNatives").start().ready(1);
        int before = nativesRan();
        a.stop().report();
        System.out.println("natives before: " + before + ", after: " + (nativesRan() - before) + ", stopped: "
                + Shared.stopped);
        free("a synchronized native's object", a.probe.lock);
    }

    static boolean open(File file) {
        for (File link : new File("/proc/self/fd").listFiles()) {
            try {
                if (Files.readSymbolicLink(link.toPath()).toString().equals(file.getPath()))
                    return true;
            } catch (java.io.IOException e) {
                // the listing's own
            }
        }
        return false;
    }

    /** What the run leaves behind, by which code would clean it. */
    static void afterEnd() throws Exception {
        Run a = run("Leaves");
        File[] files = {File.createTempFile("left", null).getCanonicalFile(), File.createTempFile("left", null).getCanonicalFile()};
        AtomicInteger cleaned = new AtomicInteger(), reached = new AtomicInteger();
        a.probe.thing = files;
        a.start().joined();
        a.thread(() -> {
            Object[] kept = (Object[]) a.probe.lock;
            Object own = new Object();
            Cleaner.create(own, cleaned::incrementAndGet);
            Runnable app = (Runnable) kept[0];
            a.probe.lock = new Object[] {kept, own, new FileInputStream(files[0]), new Shared.Finalized(() -> {
                try {
                    app.run();
                } catch (ThreadDeath e) {
                    reached.incrementAndGet();
                    throw e;
                }
            })};
        }).joined();
        Runtime.getRuntime().gc();
        a.stop().report();
        System.out.println("open: " + open(files[0]) + " " + open(files[1]));
        a.probe.lock = null;
        System.out.println("closed: " + collectUntil(20, () -> !open(files[0])) + ", the app's subclass "
                + collectUntil(20, () -> !open(files[1])));
        System.out.println("a Cleaner: " + collectUntil(20, () -> cleaned.get() == 1));
        System.out.println("a finalizer that calls the app: " + collectUntil(20, () -> reached.get() == 1));
        System.out.println("the app's code:" + a.said() + ", natives " + nativesRan() + ", threads " + a.threads());
        works("after it");

        // behind a finalizer that the stop finds in the app's code, and behind one that never comes back
        for (String name : new String[] {"FinalizerLoops", "HangsInNative"}) {
            Run b = collected(name);
            AtomicInteger behind = new AtomicInteger();
            b.thread(() -> new Shared.Finalized(behind::incrementAndGet)).joined();
            Runtime.getRuntime().gc();
            Thread.sleep(300);
            b.stop();
            if (name.equals("HangsInNative")) {
                Thread.sleep(300);
                b.domain.cleanUpEnded();
            }
            System.out.println(name + ", behind it: " + await(10, () -> behind.get() == 1) + b.said());
        }

        Run b = collected("HangsInNative");
        AtomicInteger later = new AtomicInteger();
        b.thread(() -> b.probe.lock = new Shared.Finalized(later::incrementAndGet)).joined();
        b.stop();
        b.probe.lock = null;
        System.out.println("collected after the end: " + collectUntil(20, () -> later.get() == 1));
    }

    static List<String> threadsNamed(String name, java.util.function.Predicate<Thread> which) {
        Thread[] all = new Thread[100];
        int count = OUTSIDE.getParent().enumerate(all);
        List<String> names = new ArrayList<>();
        for (int i = 0; i < count; i++)
            if ((name == null || all[i].getName().equals(name)) && which.test(all[i]))
                names.add(all[i].getName());
        return names;
    }

    static void printNoDaemons() {
        System.out.println("what the VM waits for: " + threadsNamed(null, thread -> !thread.isDaemon()));
    }

    /** One that the end finds waiting, of a shared class: after ten seconds another thread does the rest. */
    static void hangsAfterEnd() throws Exception {
        Hooks.keepLog(); // it comes while the rest goes on
        Run a = run("a");
        AtomicInteger hangs = new AtomicInteger(), behind = new AtomicInteger();
        a.thread(() -> a.probe.lock = new Shared.Finalized(new Shared.Hangs(hangs, 60_000))).joined();
        a.thread(() -> a.probe.thing = new Shared.Finalized(behind::incrementAndGet)).joined();
        a.stop().report();
        a.probe.lock = null;
        System.out.println("hangs: " + collectUntil(20, () -> hangs.get() == 1));
        a.probe.thing = null;
        Runtime.getRuntime().gc();
        works("meanwhile");
        printNoDaemons();
        System.out.println("behind it: " + collectUntil(20, () -> behind.get() == 1) + ", threads " + a.threads());
        Hooks.passLog("timed out after 10 seconds");
    }

    static String kickers() throws Exception {
        StringBuilder ids = new StringBuilder();
        for (File task : new File("/proc/self/task").listFiles()) {
            try {
                if (new String(Files.readAllBytes(new File(task, "comm").toPath())).trim().equals("App stop"))
                    ids.append(task.getName()).append(' ');
            } catch (java.io.IOException e) {
                // it has ended meanwhile
            }
        }
        return ids.toString();
    }

    static void oneKicker() throws Exception {
        String first = kickers();
        System.out.println("a thread for the kicks: " + first.matches("\\d+ "));
        for (int i = 0; i < 2; i++)
            run("Loops").start().ready(1).stop().report();
        System.out.println("the same: " + first.equals(kickers()));
    }

    static void runTimeouts() throws Exception {
        Hooks.keepErrors(); // of three threads at a time
        String[] handlers = {"no handler", "passes on", "null", "deals with it"};
        Run[] runs = new Run[handlers.length];
        for (int i = 0; i < runs.length; i++) {
            runs[i] = run("Hangs");
            runs[i].probe.thing = handlers[i];
            runs[i].start().joined();
        }
        Runtime.getRuntime().gc();
        Hooks.await(3);
        printNoDaemons();
        for (int i = 0; i < runs.length; i++) {
            Run a = runs[i];
            if (i < 3)
                Hooks.next(handlers[i], a);
            else
                await(20, () -> !a.said().isEmpty());
            System.out.println(handlers[i] + ":" + a.said());
        }
        works("after them");
    }

    static void slowInTime() throws Exception {
        Run a = run("Slow");
        Run b = run("ManySlow");
        for (Run slow : new Run[] {a, b})
            slow.start().joined();
        System.out.println("done: " + collectUntil(40, () -> a.probe.ready.get() == 1 && b.probe.ready.get() == 12));
    }

    static void hangs(String how) throws Exception {
        if (how.contains("throws"))
            Thread.setDefaultUncaughtExceptionHandler((thread, e) -> {
                System.out.println("handler: " + e.getMessage());
                throw new IllegalStateException("of the handler");
            });
        else if (how.contains("without"))
            Thread.setDefaultUncaughtExceptionHandler(null);
        AtomicInteger hang = new AtomicInteger();
        make(() -> {
            Runnable body = new Shared.Hangs(hang, 20_000);
            if (how.contains("Cleaner"))
                Cleaner.create(new Object(), body);
            else
                new Shared.Finalized(body);
        });
        await(10, () -> hang.get() == 1);
        Hooks.next(how, null);
        works("after it");
        System.out.println("it still hangs: " + (hang.get() == 1));
        await(20, () -> hang.get() == 2);
        Hooks.none("a second report");
        await(10, () -> threadsNamed("FinalizerDaemon", thread -> true).size() == 1);
        System.out.println("cleanup threads: " + threadsNamed("FinalizerDaemon", thread -> true));
    }

    /** Nothing can take its place: the process ends though the hook returns. */
    static void daemonHangs() throws Exception {
        ReferenceQueue<Object> queue = new ReferenceQueue<>();
        PhantomReference<Object>[] kept = new PhantomReference[1];
        make(() -> kept[0] = new PhantomReference<>(new Object(), queue));
        synchronized (get(ReferenceQueue.class, queue, "lock")) {
            make(() -> kept[0] = new PhantomReference<>(new Object(), queue));
            Thread.sleep(30_000);
        }
        System.out.println("STILL THERE");
    }

    /** A run's objects lie before others of the same collection. */
    static void noThreadForRun() throws Exception {
        Run a = run("a");
        AtomicInteger finalized = new AtomicInteger();
        ReferenceQueue<Object> queue = new ReferenceQueue<>();
        Object[] kept = new Object[4], referents = new Object[4];
        a.thread(() -> kept[0] = new Shared.Finalized(finalized::incrementAndGet)).joined();
        make(() -> {
            for (int i = 1; i < kept.length; i++) {
                referents[i] = new Object();
                kept[i] = new PhantomReference<>(referents[i], queue);
            }
        });
        limitThreads(true);
        kept[0] = null;
        java.util.Arrays.fill(referents, null);
        AtomicInteger enqueued = new AtomicInteger();
        System.out.println("behind it: " + collectUntil(10, () -> {
            while (queue.poll() != null)
                enqueued.incrementAndGet();
            return enqueued.get() == 3;
        }));
        limitThreads(false);
        works("threads again", a);
        System.out.println("finalized: " + finalized);
    }

    static void noMoreThreads() throws Exception {
        AtomicInteger hang = new AtomicInteger();
        make(() -> new Shared.Finalized(new Shared.Hangs(hang, 60_000)));
        await(10, () -> hang.get() == 1);
        if (!limitThreads(true))
            System.out.println("NO LIMIT");
        Thread.sleep(35_000);
        System.out.println("STILL THERE");
    }
}
