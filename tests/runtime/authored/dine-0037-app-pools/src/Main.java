// SPDX-License-Identifier: MIT
import android.system.Os;
import com.android.okhttp.ConfigAwareConnectionPool;
import com.android.okhttp.ConnectionPool;
import com.android.okhttp.okio.AsyncTimeout;
import java.io.FileDescriptor;
import java.lang.ref.CleanupDomain;
import java.lang.ref.WeakReference;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.ForkJoinWorkerThread;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

public class Main extends Embedder {
    static final String PARALLELISM = "java.util.concurrent.ForkJoinPool.common.parallelism";

    public static void main(String[] args) throws Exception {
        begin("apppools", app -> {});
        String only = System.getProperty("only");
        if (only != null) {
            Main.class.getDeclaredMethod(only).invoke(null);
        } else {
            eachItsOwn();
            parallelism();
            appShutsDown();
            otherThreadExits();
            connections();
            busyRunEnds();
            sharedLock();
            closed();
            noAppCode();
            hangingSocket();
            firstSubmission();
            letGo();
        }
        end();
    }

    /** body on a thread of the run, or of no app; its exception is printed. */
    static void call(Run run, Body body) throws InterruptedException {
        Thread thread = new Thread(run == null ? OUTSIDE : run.group, () -> {
            try {
                body.run();
            } catch (Exception e) {
                System.out.println("threw " + e);
            }
        });
        thread.setDaemon(true);
        thread.start();
        thread.join(20_000);
        if (thread.isAlive())
            System.out.println("DOESN'T END: " + String.join("\n", stack(thread)));
    }

    static List<String> stack(Thread thread) {
        List<String> lines = new ArrayList<>();
        for (StackTraceElement frame : thread.getStackTrace())
            lines.add(frame.toString());
        return lines;
    }

    static CleanupDomain domain(Run run) {
        return run == null ? null : run.domain;
    }

    /** Runs a task in each service: how many of its calls were on a thread of the run, or of no app for null. */
    static void use(String what, Run run) throws Exception {
        for (Services service : Services.values()) {
            AtomicInteger calls = new AtomicInteger(), wrong = new AtomicInteger();
            call(run, () -> service.run(() -> {
                if (Thread.currentCleanupDomain() != domain(run))
                    wrong.incrementAndGet();
                calls.incrementAndGet();
            }));
            int expected = service == Services.PARALLEL_STREAM ? 64 : 1;
            if (!await(20, () -> calls.get() == expected) || wrong.get() != 0)
                System.out.println(what + ", " + service + ": " + calls + " CALLS, " + wrong + " on another's thread");
        }
    }

    static Set<Object> identitySet() {
        return Collections.newSetFromMap(new IdentityHashMap<>());
    }

    /** The first user of a service is another each time. */
    static void eachItsOwn() throws Exception {
        List<Set<Object>> instances = new ArrayList<>();
        for (Services ignored : Services.values())
            instances.add(identitySet());
        Set<Object> pools = identitySet(), defaults = identitySet();
        for (int first = 0; first < 3; first++) {
            Run[] users = {null, new Run("a"), new Run("b")};
            for (int n = 0; n < 3; n++) {
                Run user = users[(first + n) % 3];
                use("eachItsOwn", user);
                call(user, () -> {
                    for (Services service : Services.values())
                        instances.get(service.ordinal()).add(service.instance());
                    pools.add(ConfigAwareConnectionPool.getInstance());
                    defaults.add(ConnectionPool.getDefault());
                });
            }
        }
        for (Services service : Services.values())
            System.out.println(service + ": " + instances.get(service.ordinal()).size() + " for 6 runs and the VM");
        System.out.println("ConfigAwareConnectionPool: " + pools.size());
        System.out.println("ConnectionPool: " + defaults.size());
    }

    /** The properties count when a run's pool is made, and each run asks its own pool. */
    static void parallelism() throws Exception {
        for (String value : new String[] {"0", "1"}) {
            Run a = run("Tasks"), b = new Run("b");
            call(a, () -> System.setProperty(PARALLELISM, value));
            call(b, () -> System.setProperty(PARALLELISM, "4"));
            call(a, ForkJoinPool::commonPool);
            call(b, ForkJoinPool::commonPool);
            for (Run run : new Run[] {a, b}) {
                CompletableFuture<Thread> thread = new CompletableFuture<>();
                call(run, () -> {
                    int all = ForkJoinPool.getCommonPoolParallelism();
                    CompletableFuture.supplyAsync(() -> thread.complete(Thread.currentThread()));
                    boolean worker = thread.get(10, TimeUnit.SECONDS) instanceof ForkJoinWorkerThread;
                    System.out.println("parallelism " + (all > 1 ? "above 1" : "1") + ", " + (worker ? "a worker" : "a thread per task"));
                });
            }
            a.probe.thing = value.equals("0") ? null : value;
            a.start(); // with 0, only the thread that waits for a task can run it
            if (!await(20, () -> a.probe.count == 1))
                System.out.println("Tasks: STUCK");
            System.out.println("Tasks: " + a.probe.said());
        }
    }

    static void appShutsDown() throws Exception {
        Run a = new Run("a");
        call(a, () -> {
            ForkJoinPool pool = ForkJoinPool.commonPool();
            pool.shutdown();
            pool.shutdownNow();
            System.out.println("an app's shutdown: " + (pool.isShutdown() ? "SHUT DOWN" : "without effect")
                    + ", terminated: " + pool.awaitTermination(1, TimeUnit.MILLISECONDS));
        });
        use("appShutsDown", a);
    }

    /** exit() finds the queue that enter() took, whoever calls it. */
    static void otherThreadExits() throws Exception {
        Run a = new Run("a");
        AtomicInteger fired = new AtomicInteger();
        AsyncTimeout timeout = Services.timeout(2000, fired::incrementAndGet);
        call(a, timeout::enter);
        boolean late = timeout.exit();
        Thread.sleep(2500);
        System.out.println("a timeout left on another thread: " + (late ? "LATE" : "in time") + ", fired " + fired);
    }

    /** A run that has used everything here and ended is garbage, with its app's code. */
    static void letGo() throws Exception {
        List<WeakReference<?>> of = ended();
        boolean gone = await(30, () -> {
            Runtime.getRuntime().gc();
            Thread.sleep(20);
            return of.get(0).get() == null && of.get(1).get() == null;
        });
        System.out.println("an ended run is let go: " + gone);
    }

    static List<WeakReference<?>> ended() throws Exception {
        Run a = new Run("KeepsItself").start().joined();
        use("letGo", a);
        Server server = new Server();
        call(a, server::get);
        unborn(a);
        a.finish();
        return Arrays.asList(new WeakReference<>(a.domain), new WeakReference<>(a.loader));
    }

    /** A cleanup thread that ART never let run, since the run ended while it was born. */
    static void unborn(Run run) throws Exception {
        Field field = CleanupDomain.class.getDeclaredField("worker");
        field.setAccessible(true);
        Object worker = field.get(run.domain);
        Field loop = worker.getClass().getDeclaredField("loop");
        loop.setAccessible(true);
        Constructor<?> made = loop.getType().getDeclaredConstructor(worker.getClass(), CleanupDomain.class);
        made.setAccessible(true);
        loop.set(worker, made.newInstance(worker, run.domain));
    }

    static int listeners() throws Exception {
        Object dispatcher = Class.forName("libcore.net.event.NetworkEventDispatcher").getMethod("getInstance").invoke(null);
        Field listeners = dispatcher.getClass().getDeclaredField("listeners");
        listeners.setAccessible(true);
        return ((Collection<?>) listeners.get(dispatcher)).size();
    }

    static void connections() throws Exception {
        Server server = new Server();
        Run a = new Run("a"), b = new Run("b");
        int before = listeners();
        String made = "";
        for (Run run : new Run[] {a, a, b, b, a}) {
            call(run, server::get);
            made += " " + server.connections;
        }
        System.out.println("connections of a a b b a:" + made);
        a.stop().domain.closeServices();
        b.stop().domain.closeServices();
        System.out.println("listeners left: " + (listeners() - before));
        a.report();
        b.report();
    }

    /** A run whose threads work and wait in every pool ends; two other users don't notice. */
    static void busyRunEnds() throws Exception {
        System.setProperty(PARALLELISM, "8"); // a worker for each task, whatever the machine has
        Run a = run("Busy");
        call(a, ForkJoinPool::commonPool);
        System.clearProperty(PARALLELISM);
        a.start();
        if (!await(20, () -> a.probe.go && a.probe.ready.get() >= a.probe.count))
            System.out.println("Busy: ONLY " + a.probe.ready + " tasks run");
        Run b = new Run("b");
        AtomicInteger ran = new AtomicInteger();
        Probe held = new Probe();
        List<Run> users = new ArrayList<>();
        users.add(b);
        users.add(null);
        for (Run user : users)
            for (Services service : Services.values())
                if (service != Services.PARALLEL_STREAM)
                    call(user, () -> service.run(() -> {
                        held.untilGo();
                        ran.incrementAndGet();
                    }));
        a.stop().domain.closeServices();
        a.watch();
        for (Run user : users)
            for (Services service : Services.values())
                if (service != Services.PARALLEL_STREAM)
                    call(user, () -> service.run(ran::incrementAndGet));
        a.report(false);
        held.go = true;
        int all = 4 * (Services.values().length - 1);
        await(20, () -> ran.get() == all);
        System.out.println("Busy: the others ran " + ran + " of " + all);
        use("after Busy, b", b);
        use("after Busy, the VM", null);
    }

    /** An interruption that shared code restores right after an acquire never ends lock() with the lock taken. */
    static void sharedLock() throws Exception {
        Method interrupt0 = Thread.class.getDeclaredMethod("interrupt0");
        interrupt0.setAccessible(true);
        for (SharedLock lock : SharedLock.values()) {
            String state = "";
            for (String name : new String[] {"LeavesSelector", "OwnInterrupt", "OwnInterrupt throws"}) {
                Run a = run(name.split(" ")[0]);
                a.probe.thing = lock;
                a.probe.count = name.endsWith("throws") ? 1 : 0;
                lock.user = null;
                lock.renew();
                lock.hold();
                a.start();
                if (name.equals("LeavesSelector"))
                    a.ready(1).stop().domain.closeServices();
                boolean stopped = name.equals("LeavesSelector");
                if (!await(10, () -> lock.user != null && (lock.user.getState() == Thread.State.WAITING
                        || stopped && !lock.hasOwner() && !lock.user.isAlive())))
                    System.out.println(name + ": ISN'T WAITING");
                interrupt0.invoke(lock.user); // interrupt() would run the app's code here
                lock.release();
                if (!name.equals("LeavesSelector"))
                    a.ready(1).stop().domain.closeServices();
                if (!a.ends(4))
                    System.out.println(name + ": STILL THERE");
                state += (lock.isFree() ? " free" : " HELD") + a.said();
            }
            System.out.println(lock + ":" + state);
        }
    }

    static void rejected(String what, Body body) throws Exception {
        try {
            body.run();
            System.out.println(what + ": TAKEN");
        } catch (RejectedExecutionException e) {
            // as it should be
        }
    }

    static void closed() throws Exception {
        Run a = new Run("a");
        try {
            a.domain.closeServices();
            System.out.println("closed a run that goes on");
        } catch (IllegalStateException e) {
            System.out.println("a run that goes on isn't closed");
        }
        use("closed", a);

        List<Object> held = new ArrayList<>();
        call(a, () -> {
            for (Services service : Services.values())
                held.add(service.instance());
        });
        Run unused = new Run("unused");
        List<Run> runs = new ArrayList<>();
        runs.add(a);
        runs.add(unused);
        for (Run run : runs) {
            run.thread(() -> {
                run.probe.untilGo(); // marked, in a frame of shared code
                for (Services service : Services.values()) {
                    if (service == Services.OKIO_TIMEOUT) {
                        AsyncTimeout timeout = Services.timeout(1, () -> run.probe.say("TIMED OUT"));
                        timeout.enter();
                        if (timeout.exit())
                            run.probe.say("LATE");
                        continue;
                    }
                    try {
                        service.run(() -> run.probe.say("RAN"));
                        run.probe.say(service + " TAKEN");
                    } catch (RejectedExecutionException e) {
                        // as it should be
                    } catch (Throwable e) {
                        run.probe.say(service + " THREW " + e);
                    }
                }
                run.probe.count = 1;
            });
            run.ready(1).stop().domain.closeServices();
            run.domain.closeServices();
            run.probe.go = true;
            run.report(false);
            if (run.probe.count != 1)
                System.out.println(run.name + ": LEFT EARLY");
        }
        for (Object service : held)
            if (service instanceof ExecutorService)
                rejected("closed " + service, () -> ((Executor) service).execute(() -> {}));
    }

    /** What the app left in the services has methods of its own: none is called once it has ended. */
    static void noAppCode() throws Exception {
        Server server = new Server();
        System.setProperty(PARALLELISM, "0");
        Run a = run("Leaves");
        a.probe.thing = server.url;
        call(a, ForkJoinPool::commonPool);
        System.clearProperty(PARALLELISM);
        a.start().ready(1);
        ForkJoinPool[] pool = new ForkJoinPool[1];
        call(a, () -> pool[0] = ForkJoinPool.commonPool());
        System.out.println("Leaves: " + pool[0].getQueuedSubmissionCount() + " task, " + a.probe.count + " connection");
        a.stop().domain.closeServices();
        rejected("Leaves", () -> pool[0].execute(() -> {}));
        a.report(false);
    }

    /** A thread stays in the app's socket, below ConnectionPool's lock. */
    static void hangingSocket() throws Exception {
        Server server = new Server();
        FileDescriptor[] pipe = Os.pipe();
        Run a = run("Hangs"), b = new Run("b");
        call(b, server::get);
        a.probe.thing = server.url;
        a.probe.lock = pipe[0];
        a.start().ready(1);
        use("hangingSocket", a);
        List<Object> held = new ArrayList<>();
        call(a, () -> {
            for (Services service : Services.values())
                held.add(service.instance());
        });
        Thread.sleep(100);
        a.stop();
        Thread closes = new Thread(a.domain::closeServices);
        closes.setDaemon(true);
        closes.start();
        closes.join(3000);
        System.out.println("Hangs: " + (closes.isAlive() ? "NOT CLOSED" : "closed"));
        await(20, () -> a.threads() <= 2); // and the pool's cleaner, which waits for the lock
        System.out.println("Hangs: " + a.threads() + " threads left");
        for (Object service : held)
            if (service instanceof ExecutorService)
                rejected("Hangs " + service, () -> ((Executor) service).execute(() -> {}));
        b.stop().domain.closeServices();
        b.report(false);
        Os.write(pipe[1], new byte[1], 0, 1);
        a.report();
    }

    static void firstSubmission() throws Exception {
        int open = 0, stay = 0;
        List<Run> runs = new ArrayList<>();
        for (int n = 0; n < 200; n++) {
            Run a = new Run("a");
            ForkJoinPool[] pool = new ForkJoinPool[1];
            for (int i = 0; i < 2; i++)
                a.thread(() -> {
                    pool[0] = ForkJoinPool.commonPool();
                    a.probe.meet(3);
                    try {
                        pool[0].execute(() -> {});
                    } catch (RejectedExecutionException | IllegalThreadStateException e) {
                        // the run has ended
                    }
                });
            a.probe.meet(3);
            a.stop().domain.closeServices();
            if (pool[0] != null && !pool[0].isShutdown())
                open++;
            runs.add(a);
        }
        for (Run a : runs)
            if (!a.ends(20))
                stay++;
        System.out.println("firstSubmission: " + open + " pools open, " + stay + " runs stay");
    }
}
