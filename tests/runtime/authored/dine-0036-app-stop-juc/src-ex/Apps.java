// SPDX-License-Identifier: MIT
import java.util.Timer;
import java.util.TimerTask;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Exchanger;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.ForkJoinTask;
import java.util.concurrent.FutureTask;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.LinkedTransferQueue;
import java.util.concurrent.Phaser;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.Semaphore;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantLock;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.concurrent.locks.StampedLock;

/** One class per case. A frame that should have ended says so when it goes on. */
public class Apps {
    static int i;
    static volatile boolean yes = true;
    static final AtomicInteger turn = new AtomicInteger(); // each run loads its own

    static void ready(Probe probe) {
        probe.ready.incrementAndGet();
    }

    static void forever(Probe probe) {
        ready(probe);
        while (yes)
            i++;
    }

    interface Wait {
        void run() throws Exception;
    }

    /** What an app may write that wants to go on whatever happens. */
    static void insist(Probe probe, Wait wait) {
        ready(probe);
        while (true) {
            try {
                wait.run();
                probe.say("went on");
            } catch (Throwable e) {
                probe.say("caught " + e);
            } finally {
                probe.say("finally");
            }
        }
    }

    /** Many kinds of waits for what threads of the same run keep. */
    static class OwnWaits implements Probe.App {
        static final int THREADS = 21;
        static final ReentrantLock held = new ReentrantLock(), waited = new ReentrantLock(), taken = new ReentrantLock();
        static final ReentrantReadWriteLock written = new ReentrantReadWriteLock(), read = new ReentrantReadWriteLock(true);
        static final SharedJuc.LongMutex mutex = new SharedJuc.LongMutex();
        static final Semaphore none = new Semaphore(0);
        static final Condition never = waited.newCondition(), back = taken.newCondition();
        static volatile boolean locked;

        @Override public void run(Probe probe) throws Exception {
            int which = turn.getAndIncrement();
            while (which != 0 && !locked)
                Thread.yield();
            switch (which) {
                case 0:
                    held.lock();
                    written.writeLock().lock();
                    read.readLock().lock();
                    mutex.lock();
                    locked = true;
                    try {
                        forever(probe);
                    } finally {
                        probe.say("finally");
                        held.unlock();
                    }
                    break;
                case 1:
                    taken.lock();
                    ready(probe);
                    back.awaitUninterruptibly();
                    probe.say("took it back");
                    break;
                case 2:
                    while (true) {
                        taken.lock();
                        if (taken.hasWaiters(back))
                            break;
                        taken.unlock();
                    }
                    back.signal();
                    forever(probe);
                    break;
                case 3: insist(probe, () -> held.lock()); break;
                case 4: insist(probe, () -> held.lockInterruptibly()); break;
                case 5: insist(probe, () -> held.tryLock(1000, TimeUnit.SECONDS)); break;
                case 6: insist(probe, () -> written.readLock().lock()); break;
                case 7: insist(probe, () -> written.writeLock().lock()); break;
                case 8: insist(probe, () -> read.writeLock().lock()); break;
                case 9: insist(probe, () -> mutex.lock()); break;
                case 10: insist(probe, () -> mutex.reader().lock()); break;
                case 11: insist(probe, () -> none.acquireUninterruptibly()); break;
                case 12: insist(probe, () -> none.tryAcquire(1000, TimeUnit.SECONDS)); break;
                case 13:
                    waited.lock();
                    insist(probe, () -> never.await());
                    break;
                case 14: insist(probe, () -> new Exchanger<Object>().exchange(this)); break;
                case 15: insist(probe, () -> new SynchronousQueue<Object>().take()); break;
                case 16: insist(probe, () -> new LinkedTransferQueue<Object>().transfer(this)); break;
                case 17: insist(probe, () -> new CountDownLatch(1).await()); break;
                case 18: insist(probe, () -> new FutureTask<Object>(() -> null).get()); break;
                case 19: insist(probe, () -> new LinkedBlockingQueue<Object>().take()); break;
                case 20: insist(probe, () -> new CompletableFuture<Object>().get()); break;
            }
        }
    }

    static class OwnDeadlock implements Probe.App {
        static final Lock[] locks = {new ReentrantLock(), new ReentrantLock()};

        @Override public void run(Probe probe) {
            int first = turn.getAndIncrement();
            locks[first].lock();
            try {
                probe.meet(2);
                locks[1 - first].lock();
                probe.say("has both");
            } finally {
                locks[first].unlock();
            }
        }
    }

    // waits that no owner ends

    static class Join implements Probe.App {
        @Override public void run(Probe probe) {
            insist(probe, () -> new CompletableFuture<Object>().join());
        }
    }

    static class PhaserWait implements Probe.App {
        @Override public void run(Probe probe) {
            insist(probe, () -> new Phaser(2).arriveAndAwaitAdvance());
        }
    }

    static class AwaitUninterruptibly implements Probe.App {
        @Override public void run(Probe probe) {
            Lock lock = turn.getAndIncrement() == 0 ? new ReentrantLock() : new SharedJuc.LongMutex();
            lock.lock();
            insist(probe, () -> lock.newCondition().awaitUninterruptibly());
        }
    }

    static class Stamped implements Probe.App {
        @Override public void run(Probe probe) {
            StampedLock lock = (StampedLock) probe.lock;
            boolean write = turn.getAndIncrement() == 0;
            insist(probe, () -> {
                if (write)
                    lock.writeLock();
                else
                    lock.readLock();
            });
        }
    }

    /** Of a shared monitor's block, so free only at the deadline. */
    static class HeldLock implements Probe.App {
        @Override public void run(Probe probe) {
            synchronized (SharedJuc.MONITOR) {
                insist(probe, () -> ((Lock) probe.lock).lock());
            }
        }
    }

    /** Takes a lock that shared code of its run wants, and never gives it back. */
    static class Owner implements Probe.App {
        @Override public void run(Probe probe) {
            ((Lock) probe.lock).lock();
            forever(probe);
        }
    }

    // pools

    static class IdleExecutor implements Probe.App {
        @Override public void run(Probe probe) {
            @SuppressWarnings("unchecked") BlockingQueue<Runnable> queue = (BlockingQueue<Runnable>) probe.thing;
            new ThreadPoolExecutor(8, 8, 0, TimeUnit.SECONDS, queue).prestartAllCoreThreads();
            ready(probe);
        }
    }

    static class IdleTimers implements Probe.App {
        @Override public void run(Probe probe) {
            new Timer();
            new Timer().schedule(new TimerTask() {
                @Override public void run() {}
            }, 3_600_000);
            ready(probe);
        }
    }

    /** The thread that collects lost connections. */
    static class IdleHttpManager implements Probe.App {
        @Override public void run(Probe probe) throws Exception {
            Class<?> params = Class.forName("org.apache.http.params.HttpParams");
            Class<?> schemes = Class.forName("org.apache.http.conn.scheme.SchemeRegistry");
            probe.thing = Class.forName("org.apache.http.impl.conn.tsccm.ThreadSafeClientConnManager").getConstructor(params, schemes)
                    .newInstance(Class.forName("org.apache.http.params.BasicHttpParams").newInstance(), schemes.newInstance());
            ready(probe);
        }
    }

    static class IdleScheduled implements Probe.App {
        @Override public void run(Probe probe) {
            ScheduledThreadPoolExecutor pool = new ScheduledThreadPoolExecutor(4);
            probe.thing = pool;
            pool.prestartAllCoreThreads();
            pool.schedule(() -> {}, 1, TimeUnit.HOURS);
            ready(probe);
        }
    }

    static class IdlePool implements Probe.App {
        @Override public void run(Probe probe) {
            ForkJoinPool pool = new ForkJoinPool(8);
            probe.thing = pool;
            Probe meeting = new Probe();
            for (int n = 0; n < 8; n++)
                pool.execute(() -> meeting.meet(8));
            meeting.meet(8);
            ready(probe);
        }
    }

    /** One worker joins the task that the other one is in, in a shared monitor's block. */
    static class JoinInPool implements Probe.App {
        @Override public void run(Probe probe) {
            ForkJoinPool pool = new ForkJoinPool(2);
            probe.thing = pool;
            Probe begun = new Probe();
            ForkJoinTask<?> held = pool.submit(() -> {
                synchronized (SharedJuc.MONITOR) {
                    ready(begun);
                    probe.untilGo();
                }
            });
            begun.meet(2);
            pool.execute(() -> {
                ready(probe);
                held.join();
                probe.say("joined");
            });
        }
    }

    /** Eight workers, all of them in joins of joins. */
    static class BusyPool implements Probe.App {
        static void split() {
            while (yes) {
                ForkJoinTask<?>[] parts = new ForkJoinTask<?>[4];
                for (int n = 0; n < 4; n++)
                    parts[n] = ForkJoinTask.adapt(() -> ForkJoinTask.adapt(() -> i++).fork().join()).fork();
                for (int n = 0; n < 4; n++) // the oldest first, so that others have it
                    parts[n].join();
            }
        }

        @Override public void run(Probe probe) {
            ForkJoinPool pool = new ForkJoinPool(8, ForkJoinPool.defaultForkJoinWorkerThreadFactory, NONE, false);
            probe.thing = pool;
            for (int n = 0; n < 8; n++)
                pool.execute(() -> {
                    ready(probe);
                    split();
                });
        }
    }

    // The end of a worker crosses over to the threads that join its task, also to one that isn't stopped yet.
    static final Thread.UncaughtExceptionHandler NONE = (thread, e) -> {};

    /** Workers start, join and wait for quiescence all the time. */
    static class PoolStarting implements Probe.App {
        static void split(int depth) {
            if (depth == 0 || !ForkJoinTask.inForkJoinPool()) // of a thread that helps, a fork goes to the common pool
                return;
            ForkJoinTask<?> one = ForkJoinTask.adapt(() -> split(depth - 1)).fork();
            split(depth - 1);
            one.join();
        }

        @Override public void run(Probe probe) {
            Thread.currentThread().setUncaughtExceptionHandler(NONE);
            ready(probe);
            while (true) {
                ForkJoinPool pool = new ForkJoinPool(4, ForkJoinPool.defaultForkJoinWorkerThreadFactory, NONE, false);
                for (int n = 0; n < 4; n++)
                    pool.execute(() -> {
                        split(4);
                        if (yes)
                            ForkJoinTask.helpQuiesce();
                    });
                pool.awaitQuiescence(1000, TimeUnit.SECONDS);
                pool.shutdown();
            }
        }
    }
}
