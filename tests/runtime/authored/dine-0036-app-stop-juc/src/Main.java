// SPDX-License-Identifier: MIT
import java.io.ObjectStreamClass;
import java.lang.reflect.Field;
import java.util.AbstractList;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.ForkJoinTask;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.LockSupport;
import java.util.concurrent.locks.ReentrantLock;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.concurrent.locks.StampedLock;

public class Main extends Embedder {
    public static void main(String[] args) throws Exception {
        begin("appstopjuc", app -> {});
        String only = System.getProperty("only");
        if (only != null) {
            Main.class.getDeclaredMethod(only).invoke(null);
        } else {
            before();
            races();
            atTheDeadline();
            besideRunnable();
        }
        end();
    }

    /** Reports a stopped run whose idle threads needed longer than the first kicks. */
    static void soon(Run a) throws InterruptedException {
        await(10, () -> a.threads() == 0);
        long ms = (System.nanoTime() - a.stoppedAt) / 1_000_000;
        if (ms >= 900) // what swallows interrupts gets a ThreadDeath after a second
            System.out.println(a.name + ": its threads left after " + ms + " ms");
        a.report(false);
    }

    /** Until n threads of the run are parked at blocker. */
    static void parked(Run a, Object blocker, int n) throws InterruptedException {
        boolean are = await(30, () -> {
            Thread[] threads = new Thread[a.group.activeCount() + 8];
            int there = 0;
            for (int i = a.group.enumerate(threads) - 1; i >= 0; i--)
                if (LockSupport.getBlocker(threads[i]) == blocker && threads[i].getState() == Thread.State.WAITING)
                    there++;
            return there >= n;
        });
        if (!are)
            System.out.println(a.name + ": NOT PARKED");
    }

    /** Whether app two gets each lock now. */
    static void freeLocks(String what, Lock... locks) throws InterruptedException {
        AtomicInteger taken = new AtomicInteger();
        two.thread(() -> {
            for (Lock lock : locks) {
                if (lock.tryLock(10, TimeUnit.SECONDS)) {
                    lock.unlock();
                    taken.incrementAndGet();
                }
            }
        });
        if (!await(30, () -> taken.get() == locks.length))
            System.out.println(what + ": STILL LOCKED after " + taken);
    }

    static Object field(Object object, String name) throws Exception {
        for (Class<?> c = object.getClass(); ; c = c.getSuperclass()) {
            try {
                Field field = c.getDeclaredField(name);
                field.setAccessible(true);
                return field.get(object);
            } catch (NoSuchFieldException e) {
                // of a superclass
            }
        }
    }

    /** Runs whose threads leave long before the deadline. */
    static void before() throws Exception {
        Run a = run("OwnWaits");
        for (int n = 0; n < 21; n++)
            a.start();
        a.ready(21);
        Thread.sleep(200);
        a.stop().report(false);

        a = run("OwnDeadlock").start().start().ready(2);
        Thread.sleep(50);
        a.stop().report(false);

        for (boolean attached : new boolean[] {false, true}) {
            for (Lock lock : new Lock[] {new ReentrantLock(), new SharedJuc.LongMutex(), new ReentrantReadWriteLock().writeLock()}) {
                Run owner = run("Owner");
                owner.probe.lock = lock;
                if (attached)
                    attach(owner.group, () -> {
                        lock.lock();
                        owner.probe.ready.incrementAndGet();
                        endWithoutUnlock(owner.probe);
                    });
                else
                    owner.start();
                owner.ready(1);
                Lock reader = lock instanceof SharedJuc.LongMutex ? ((SharedJuc.LongMutex) lock).reader() : lock;
                owner.thread(() -> SharedJuc.lock(reader, owner.probe)).ready(2);
                Thread.sleep(50);
                owner.stop();
                owner.probe.go = true;
                owner.report(false);
            }
        }

        a = run("IdleExecutor");
        LinkedBlockingQueue<Runnable> queue = new LinkedBlockingQueue<>();
        a.probe.thing = queue;
        a.start().ready(1);
        await(10, () -> threadCount("IdleExecutor") == 8);
        ThreadPoolExecutor twos = new ThreadPoolExecutor(2, 2, 0, TimeUnit.SECONDS, queue, body -> new Thread(two.group, body));
        twos.prestartAllCoreThreads();
        soon(a.stop());
        AtomicInteger ran = new AtomicInteger();
        for (int n = 0; n < 1000; n++)
            twos.execute(ran::incrementAndGet);
        if (!await(10, () -> ran.get() == 1000))
            System.out.println("IdleExecutor: " + ran + " of app two's tasks RAN");
        twos.shutdown();

        a = run("IdleTimers").start().ready(1);
        await(10, () -> threadCount("IdleTimers") == 2);
        soon(a.stop());

        a = run("IdleHttpManager").start().ready(1);
        await(10, () -> threadCount("IdleHttpManager") == 1);
        soon(a.stop());

        a = run("IdleScheduled").start().ready(1);
        await(10, () -> threadCount("IdleScheduled") == 4);
        soon(a.stop());
        ThreadPoolExecutor scheduled = (ThreadPoolExecutor) a.probe.thing;
        Object made = field(scheduled.getThreadFactory(), "threadNumber");
        if (scheduled.getPoolSize() != 0 || ((AtomicInteger) made).get() != 5)
            System.out.println("IdleScheduled: " + scheduled.getPoolSize() + " workers, the next is number " + made);

        a = run("IdlePool").start().ready(1);
        Thread.sleep(100);
        soon(a.stop());
        counts("IdlePool", a.probe.thing, true);

        a = run("BusyPool").start().ready(8);
        Thread.sleep(50);
        a.stop().report(false);
        counts("BusyPool", a.probe.thing, false);

        noSpareWorker();
        noNewWorker();

        a = run("JoinInPool").start().ready(2);
        Thread.sleep(100);
        a.stop();
        Run joins = a;
        if (!await(4, () -> joins.threads() == 1))
            System.out.println("JoinInPool: " + a.threads() + " THREADS");
        a.probe.go = true;
        a.report(false);
        counts("JoinInPool", a.probe.thing, true);
    }

    /** A worker that joins gives its place to a spare one; when that can't be made, the pool counts on as before. */
    static void noSpareWorker() throws Exception {
        AtomicInteger made = new AtomicInteger();
        ForkJoinPool pool = new ForkJoinPool(1, from -> {
            if (made.getAndIncrement() != 0)
                throw new IllegalStateException("no spare");
            return ForkJoinPool.defaultForkJoinWorkerThreadFactory.newThread(from);
        }, null, false);
        Probe slow = new Probe();
        ForkJoinTask<?> task = ForkJoinTask.adapt(slow::untilGo);
        Thread runs = new Thread(task::invoke);
        runs.start();
        slow.meet(2);
        try {
            pool.submit(task::join).get();
        } catch (ExecutionException e) {
            System.out.println("noSpareWorker: " + e.getCause().getMessage());
        }
        slow.go = true;
        runs.join();
        if (!await(5, () -> pool.getActiveThreadCount() == 0))
            System.out.println("noSpareWorker: NOT IDLE");
        int active = (short) ((Long) field(pool, "ctl") >> 48);
        System.out.println("noSpareWorker: " + (active == -1 ? "none active" : "COUNTS " + active + ", not -1"));
        pool.shutdown();
    }

    /** A worker that takes a task calls for another worker before it runs the task; when that can't be made, the task still ends. */
    static void noNewWorker() throws Exception {
        AtomicInteger made = new AtomicInteger();
        AtomicReference<String> left = new AtomicReference<>();
        Probe gate = new Probe();
        ForkJoinPool pool = new ForkJoinPool(2, from -> {
            if (made.getAndIncrement() == 0)
                return ForkJoinPool.defaultForkJoinWorkerThreadFactory.newThread(from);
            if (gate.go)
                throw new IllegalStateException("no worker");
            return null;
        }, (thread, e) -> left.set(e.getMessage()), false);
        pool.execute(gate::untilGo);
        gate.meet(2);
        ForkJoinTask<?> first = pool.submit(() -> {});
        pool.submit(() -> {}); // with one more behind it the worker calls for another
        gate.go = true;
        try {
            first.get(5, TimeUnit.SECONDS);
            System.out.println("noNewWorker: the task it took ran");
        } catch (TimeoutException e) {
            System.out.println("noNewWorker: LOST");
        }
        await(5, () -> left.get() != null);
        System.out.println("noNewWorker: the worker left with: " + left);
        pool.shutdownNow();
    }

    static int threadCount(String run) {
        int count = 0;
        for (Thread thread : Thread.getAllStackTraces().keySet())
            if (thread.getThreadGroup() != null && thread.getThreadGroup().getName().equals(run))
                count++;
        return count;
    }

    static void endWithoutUnlock(Probe probe) {
        probe.untilGo();
    }

    /**
     * The counts of a pool whose workers have all left. A worker that the end of the run kept from its first step stays
     * counted, so only a pool that started none then has to be back at none.
     */
    static void counts(String what, Object pool, boolean none) throws Exception {
        long ctl = (Long) field(pool, "ctl");
        int active = (short) (ctl >> 48), total = (short) (ctl >> 32);
        if (active != total || none && total != -((ForkJoinPool) pool).getParallelism() || (int) ctl != 0)
            System.out.println(what + ": COUNTS " + active + " active, " + total + " total, idle " + (int) ctl);
    }

    static void races() throws Exception {
        // the owners release the lock and end at once: nobody may take them for ones that ended with it
        Run a = run("OwnerReleases");
        ReentrantLock busy = new ReentrantLock();
        AtomicInteger begun = new AtomicInteger();
        Run others = new Run("owners");
        for (int n = 0; n < 4; n++)
            two.thread(() -> {
                while (!a.probe.go) {
                    others.thread(() -> {
                        busy.lock();
                        try {
                            begun.incrementAndGet();
                        } finally {
                            busy.unlock();
                        }
                    });
                    Thread.sleep(0, 200_000);
                }
            });
        await(10, () -> begun.get() > 100);
        busy.lock();
        for (int n = 0; n < 200; n++)
            a.thread(() -> SharedJuc.lock(busy, a.probe));
        a.ready(200);
        busy.unlock();
        a.stop();
        a.ends(30);
        a.probe.go = true;
        System.out.println("OwnerReleases: " + a.probe.said().split("got it", -1).length + " of 201");

        // each signal wakes one of the two, whatever ends the wait of the one that leaves
        int wrong = 0;
        for (int n = 0; n < 200; n++) {
            for (Lock lock : new Lock[] {new ReentrantLock(), new SharedJuc.LongMutex()}) {
                Condition condition = lock.newCondition();
                Probe leaves = new Probe(), stays = new Probe();
                Run b = run("SignalWins");
                Thread[] thread = new Thread[1];
                b.thread(() -> {
                    thread[0] = Thread.currentThread();
                    Embedder.stopCurrent();
                    SharedJuc.awaitUninterruptibly(lock, condition, leaves);
                });
                await(10, () -> leaves.ready.get() == 1);
                Run c = run("waits too");
                c.thread(() -> SharedJuc.awaitUninterruptibly(lock, condition, stays));
                await(10, () -> stays.ready.get() == 1);
                lock.lock(); // both wait
                lock.unlock();
                Thread interrupts = new Thread(thread[0]::interrupt);
                interrupts.start();
                for (int spin = 0; spin < n * 20; spin++)
                    Thread.yield();
                lock.lock();
                condition.signal();
                lock.unlock();
                interrupts.join();
                if (!await(5, () -> leaves.count + stays.count == 1) || !b.ends(5))
                    wrong++;
                lock.lock();
                condition.signal();
                lock.unlock();
                if (!c.ends(5))
                    wrong++;
            }
        }
        System.out.println("SignalWins: " + wrong + " wrong");

        // a lock changes hands all the time while one of two runs ends
        Lock shared = new ReentrantLock();
        Probe go = new Probe();
        for (int n = 0; n < 2; n++)
            two.thread(() -> SharedJuc.trade(shared, shared, go));
        int stuck = 0;
        for (int n = 0; n < 200; n++) {
            Run b = run("Handover");
            for (int i = 0; i < 2; i++)
                b.thread(() -> SharedJuc.trade(shared, shared, b.probe));
            b.ready(2);
            Thread.sleep(0, n * 5000);
            b.stop();
            b.probe.go = true;
            int count = go.count;
            if (!b.ends(10) || !await(10, () -> go.count > count + 10))
                stuck++;
        }
        go.go = true;
        System.out.println("Handover: " + stuck + " stuck");
        freeLocks("Handover", shared);

        List<Run> pools = new ArrayList<>();
        for (int n = 0; n < 60; n++) {
            Run b = run("PoolStarting").start().ready(1);
            Thread.sleep(n % 10, n * 1000);
            pools.add(b.stop());
        }
        int left = 0;
        for (Run b : pools)
            if (!b.ends(20))
                left++;
        System.out.println("PoolStarting: " + left + " stay");
    }

    /** Side by side: each needs the five seconds. */
    static void atTheDeadline() throws Exception {
        List<Run> held = new ArrayList<>();
        List<Lock> locks = new ArrayList<>();
        for (String name : new String[] {"Join", "PhaserWait"})
            held.add(run(name).start().ready(1));
        held.add(run("AwaitUninterruptibly").start().start().ready(2));

        StampedLock stamped = new StampedLock();
        Probe stampedGo = new Probe();
        two.thread(() -> {
            long stamp = stamped.writeLock();
            stampedGo.untilGo();
            stamped.unlock(stamp);
        });
        await(10, () -> stampedGo.ready.get() == 1);
        Run a = run("Stamped");
        a.probe.lock = stamped;
        held.add(a.start().start().start().start().ready(4));

        // a reader that waits behind app two's, which stays
        StampedLock read = new StampedLock();
        long written = read.writeLock();
        Run before = run("two, reads");
        before.thread(() -> read.unlock(read.readLock()));
        parked(before, read, 1);
        Run behind = run("StampedBehind");
        behind.thread(() -> read.unlock(read.readLock()));
        parked(behind, read, 1);
        held.add(behind);

        ReentrantLock twos = new ReentrantLock();
        locks.add(twos);
        Probe twosGo = new Probe();
        two.thread(() -> {
            twos.lock();
            twosGo.untilGo();
            twos.unlock();
        });
        await(10, () -> twosGo.ready.get() == 1);
        Run heldLock = run("HeldLock");
        heldLock.probe.lock = twos;
        held.add(heldLock.start().ready(1));

        held.add(cycle("SharedDeadlock", locks, new ReentrantLock(), new ReentrantLock()));
        held.add(cycle("ThreeLocks", locks, new ReentrantLock(), new ReentrantLock(), new ReentrantLock()));
        held.add(cycle("LongDeadlock", locks, new SharedJuc.LongMutex(), new SharedJuc.LongMutex()));
        held.add(readers("ReadDeadlock", locks, new ReentrantReadWriteLock(), new ReentrantReadWriteLock()));

        Run mixed = run("LockAndMonitor");
        ReentrantLock one = new ReentrantLock();
        locks.add(one);
        Object monitor = new Object();
        mixed.thread(() -> SharedJuc.lockThenMonitor(one, monitor, mixed.probe));
        mixed.thread(() -> SharedJuc.monitorThenLock(monitor, one, mixed.probe));
        held.add(mixed.ready(2));

        Run withTwo = run("CycleWithTwo");
        ReentrantLock[] pair = {new ReentrantLock(), new ReentrantLock()};
        locks.add(pair[0]);
        locks.add(pair[1]);
        withTwo.thread(() -> SharedJuc.both(pair[0], pair[1], withTwo.probe, 2));
        two.thread(() -> SharedJuc.both(pair[1], pair[0], withTwo.probe, 2));
        held.add(withTwo.ready(2));

        Run[] runs = {run("TwoRunsOneCycle"), run("the other of the two")};
        ReentrantLock[] ends = {new ReentrantLock(), new ReentrantLock()};
        runs[0].thread(() -> SharedJuc.both(ends[0], ends[1], runs[0].probe, 2));
        runs[1].thread(() -> SharedJuc.both(ends[1], ends[0], runs[0].probe, 2));
        held.add(runs[0].ready(2));
        held.add(runs[1]);
        locks.add(ends[0]);
        locks.add(ends[1]);

        // the one that takes a condition's lock back keeps it, the other leaves
        Run back = run("ReacquireInCycle");
        ReentrantLock first = new ReentrantLock(), waited = new ReentrantLock();
        locks.add(first);
        locks.add(waited);
        Condition condition = waited.newCondition();
        back.thread(() -> SharedJuc.lockAwait(first, waited, condition, back.probe)).ready(1);
        waited.lock(); // it waits
        waited.unlock();
        back.thread(() -> SharedJuc.signalThenLock(waited, condition, first, back.probe)).ready(2);
        back.probe.go = true;
        parked(back, waited(first), 1);
        held.add(back);

        // an initializer that waits for a lock goes on, and the other one of the cycle leaves
        Run init = run("InitLock");
        InitsJuc.probe = init.probe;
        locks.add(InitsJuc.ONE);
        locks.add(InitsJuc.OTHER);
        init.thread(InitsJuc.Locks::touch);
        init.thread(() -> SharedJuc.both(InitsJuc.OTHER, InitsJuc.ONE, init.probe, 2));
        held.add(init.ready(2));

        Queues[] queues = {new Queues("CycleInQueue", false), new Queues("CycleWithPut", true)};
        for (Queues queue : queues)
            held.add(queue.begin());

        // without an order: these go on when they can
        Run trade = run("TradeLocks");
        ReentrantLock[] traded = {new ReentrantLock(), new ReentrantLock()};
        trade.thread(() -> SharedJuc.trade(traded[0], traded[1], trade.probe));
        trade.thread(() -> SharedJuc.trade(traded[1], traded[0], trade.probe)).ready(2);

        Run plain = run("LockInShared");
        plain.thread(() -> SharedJuc.lock(twos, plain.probe));
        plain.ready(1);

        Run reacquire = run("Reacquire");
        ReentrantReadWriteLock readBy2 = new ReentrantReadWriteLock();
        Condition never = readBy2.writeLock().newCondition();
        reacquire.thread(() -> SharedJuc.await(readBy2.writeLock(), never, reacquire.probe, "took it back")).ready(1);
        Probe reads = new Probe();
        two.thread(() -> {
            readBy2.readLock().lock();
            reads.untilGo();
            readBy2.readLock().unlock();
        });
        await(10, () -> reads.ready.get() == 1);

        WantedByBoth wanted = new WantedByBoth();
        wanted.begin();

        Thread.sleep(200);
        for (Run b : held) {
            b.stop();
            b.watch();
        }
        // somebody else's interruption doesn't end the wait of one that is held
        for (int n = 0; n < 100; n++) {
            heldLock.group.interrupt();
            Thread.sleep(1);
        }
        Run open = run("OpenWithTimed");
        ReentrantLock[] timed = {new ReentrantLock(), new ReentrantLock()};
        Probe timedOut = new Probe();
        Run timing = run("two, for a time");
        timing.thread(() -> {
            timed[1].lock();
            open.probe.meet(2);
            if (!timed[0].tryLock(8, TimeUnit.SECONDS))
                timedOut.say("timed out");
            timed[1].unlock();
        });
        open.thread(() -> SharedJuc.both(timed[0], timed[1], open.probe, 2)).ready(2);
        Run[] others = {open, trade, plain, reacquire, wanted.run};
        for (Run b : others)
            b.stop();
        await(30, () -> System.nanoTime() - open.stoppedAt > 6_500_000_000L);
        for (Run b : others)
            System.out.println(b.name + ": " + b.threads() + " after the deadline" + b.said());
        trade.probe.go = true;
        reads.go = true;
        twosGo.go = true;
        wanted.end();
        for (Run b : others)
            b.report();
        System.out.println("app two " + timedOut.said());
        for (Run b : held)
            b.report(true);
        stampedGo.go = true;
        read.unlock(written);
        two.thread(() -> {
            read.unlock(read.writeLock());
            stamped.unlock(stamped.writeLock());
            stamped.unlock(stamped.readLock());
            stampedGo.say("goes on");
        });
        await(10, () -> !stampedGo.said().isEmpty());
        System.out.println("StampedLock " + stampedGo.said());
        for (Queues queue : queues)
            queue.end();
        locks.add(readBy2.writeLock());
        locks.add(traded[0]);
        locks.add(traded[1]);
        freeLocks("at the deadline", locks.toArray(new Lock[0]));
        System.out.println("class: " + InitsJuc.Locks.touch());
        List<String> broken = new ArrayList<>();
        for (String line : log())
            if (line.contains("deadlock"))
                broken.add(line.replaceAll(", Thread.*", ""));
        broken.sort(null);
        broken.forEach(System.out::println);
    }

    /** What a thread that waits for lock is parked at. */
    static Object waited(ReentrantLock lock) throws Exception {
        return field(lock, "sync");
    }

    /** Each thread has a lock and wants the next one's. */
    static Run cycle(String name, List<Lock> all, Lock... locks) throws Exception {
        Run a = run(name);
        for (int n = 0; n < locks.length; n++) {
            Lock one = locks[n], other = locks[(n + 1) % locks.length];
            all.add(one);
            a.thread(() -> SharedJuc.both(one, other, a.probe, locks.length));
        }
        return a.ready(locks.length);
    }

    /** Each has a write lock and wants to read what the other wrote. */
    static Run readers(String name, List<Lock> all, ReentrantReadWriteLock one, ReentrantReadWriteLock other) throws Exception {
        Run a = run(name);
        all.add(one.writeLock());
        all.add(other.writeLock());
        a.thread(() -> SharedJuc.both(one.writeLock(), other.readLock(), a.probe, 2));
        a.thread(() -> SharedJuc.both(other.writeLock(), one.readLock(), a.probe, 2));
        return a.ready(2);
    }

    /** App two empties a queue into a collection that adds to it, while a stopped thread wants both its locks. */
    static class Queues {
        final Run run;
        final boolean put;
        final LinkedBlockingQueue<Object> queue = new LinkedBlockingQueue<>();
        final Probe inTwo = new Probe();

        Queues(String name, boolean put) {
            run = run(name);
            this.put = put;
            queue.add("first");
        }

        Run begin() throws Exception {
            Collection<Object> into = new AbstractList<Object>() {
                @Override public Object get(int at) {
                    throw new IllegalStateException();
                }

                @Override public int size() {
                    return 0;
                }

                @Override public boolean add(Object element) {
                    inTwo.untilGo();
                    try {
                        if (put)
                            queue.put("second");
                        else
                            queue.offer("second");
                    } catch (InterruptedException e) {
                        inTwo.say("interrupted");
                    }
                    return true;
                }
            };
            two.thread(() -> {
                queue.drainTo(into);
                inTwo.say("drained");
            });
            await(10, () -> inTwo.ready.get() == 1);
            run.thread(() -> queue.remove("none"));
            parked(run, field(field(queue, "takeLock"), "sync"), 1);
            inTwo.go = true;
            return run;
        }

        void end() throws Exception {
            two.thread(() -> inTwo.say("took " + queue.take()));
            await(10, () -> inTwo.said().contains("took"));
            System.out.println(run.name + ": app two " + inTwo.said());
        }
    }

    /** Two stopped threads want both locks of a queue, one of them to signal the element it has put. */
    static class WantedByBoth {
        final Run run = run("QueueBothWant");
        final LinkedBlockingQueue<Object> queue = new LinkedBlockingQueue<>();
        final Probe inTwo = new Probe();

        void begin() throws Exception {
            Lock takeLock = (Lock) field(queue, "takeLock");
            Object sync = field(takeLock, "sync");
            two.thread(() -> inTwo.say("took " + queue.take()));
            parked(two, field(queue, "notEmpty"), 1);
            two.thread(() -> {
                takeLock.lock();
                inTwo.untilGo();
                takeLock.unlock();
            });
            await(10, () -> inTwo.ready.get() == 1);
            run.thread(() -> {
                queue.put("it");
                run.probe.say("done");
            });
            parked(run, sync, 1);
            run.thread(() -> {
                queue.remove("none");
                run.probe.say("done");
            });
            parked(run, sync, 2);
        }

        void end() throws Exception {
            inTwo.go = true;
            await(10, () -> !inTwo.said().isEmpty());
            System.out.println("QueueBothWant: app two " + inTwo.said());
        }
    }

    /** One waits for app two's lock, one is in a cycle that it can't leave, and one reaches no suspend
     * point: to suspend all threads for a deadlock would stop everybody. */
    static void besideRunnable() throws Exception {
        ReentrantLock lock = new ReentrantLock();
        lock.lock();
        Run a = run("WaiterAndRunnable");
        a.thread(() -> SharedJuc.lock(lock, a.probe)).ready(1);
        ReentrantLock mine = new ReentrantLock(), waited = new ReentrantLock();
        Condition condition = waited.newCondition();
        a.thread(() -> SharedJuc.lockAwait(mine, waited, condition, a.probe)).ready(2);
        Thread closes = new Thread(two.group, () -> {
            waited.lock();
            try {
                condition.signal();
                mine.lockInterruptibly();
            } catch (InterruptedException e) {
                // the end of the case
            } finally {
                waited.unlock();
            }
        });
        closes.start();
        await(10, () -> waited.hasQueuedThreads() && mine.hasQueuedThreads());
        do { // again when the VM paused all threads for its own reasons, this one too until its native's end
            int before = begun();
            a.thread(Main::stayRunnable);
            while (begun() == before)
                Thread.sleep(1);
        } while (!isRunnable());
        a.stop();
        long last = System.nanoTime(), longest = 0;
        while (last - a.stoppedAt < 8_000_000_000L) {
            Thread.sleep(1);
            long now = System.nanoTime();
            longest = Math.max(longest, now - last);
            last = now;
        }
        leaveRunnable();
        lock.unlock();
        await(10, () -> !a.said().isEmpty());
        closes.interrupt();
        a.report();
        System.logW("WaiterAndRunnable: the others' longest pause: " + longest / 1_000 + " us");
        System.out.println("WaiterAndRunnable: the others " + (longest < 1_500_000_000L ? "go on" : "stood still for " + longest / 1_000_000 + " ms"));
    }

    @dalvik.annotation.optimization.FastNative
    static native void stayRunnable(); // until leaveRunnable
    static native boolean isRunnable();
    static native int begun(); // calls of stayRunnable so far
    static native void leaveRunnable();
    static native void attach(ThreadGroup group, Runnable body);
}
