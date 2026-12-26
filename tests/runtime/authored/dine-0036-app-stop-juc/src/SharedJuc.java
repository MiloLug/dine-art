// SPDX-License-Identifier: MIT
import java.util.concurrent.locks.AbstractQueuedLongSynchronizer;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.Lock;

/** Code that all apps use. */
public class SharedJuc {
    /** Its monitor holds an app's thread back. */
    public static final Object MONITOR = new Object();

    /** A mutex on the synchronizer with a long state. */
    public static class LongMutex extends AbstractQueuedLongSynchronizer implements Lock {
        @Override protected boolean tryAcquire(long ignored) {
            if (!compareAndSetState(0, 1))
                return false;
            setExclusiveOwnerThread(Thread.currentThread());
            return true;
        }

        @Override protected boolean tryRelease(long ignored) {
            setExclusiveOwnerThread(null);
            setState(0);
            return true;
        }

        @Override protected long tryAcquireShared(long ignored) {
            return getState() == 0 ? 1 : -1;
        }

        @Override protected boolean tryReleaseShared(long ignored) {
            return true;
        }

        @Override protected boolean isHeldExclusively() {
            return getExclusiveOwnerThread() == Thread.currentThread();
        }

        @Override public void lock() {
            acquire(1);
        }

        @Override public void unlock() {
            release(1);
        }

        @Override public void lockInterruptibly() throws InterruptedException {
            acquireInterruptibly(1);
        }

        @Override public boolean tryLock() {
            return tryAcquire(1);
        }

        @Override public boolean tryLock(long time, java.util.concurrent.TimeUnit unit) throws InterruptedException {
            return tryAcquireNanos(1, unit.toNanos(time));
        }

        @Override public Condition newCondition() {
            return new ConditionObject();
        }

        /** Its lock is an acquire in shared mode. */
        public Lock reader() {
            return new java.util.concurrent.locks.ReentrantLock() {
                @Override public void lock() {
                    acquireShared(1);
                }

                @Override public void unlock() {
                    releaseShared(1);
                }
            };
        }
    }

    /** Takes one, waits until all have theirs, then takes the other. */
    public static void both(Lock one, Lock other, Probe probe, int threads) {
        one.lock();
        try {
            probe.meet(threads);
            other.lock();
            try {
                probe.say("has both");
            } finally {
                other.unlock();
            }
        } finally {
            one.unlock();
        }
    }

    public static void lockThenMonitor(Lock one, Object other, Probe probe) {
        one.lock();
        try {
            probe.meet(2);
            synchronized (other) {
                probe.say("has both");
            }
        } finally {
            one.unlock();
        }
    }

    public static void monitorThenLock(Object one, Lock other, Probe probe) {
        synchronized (one) {
            probe.meet(2);
            other.lock();
            try {
                probe.say("has both");
            } finally {
                other.unlock();
            }
        }
    }

    /** Two threads that want each other's lock again and again, but never while they have one. */
    public static void trade(Lock one, Lock other, Probe probe) {
        probe.ready.incrementAndGet();
        while (!probe.go) {
            one.lock();
            try {
                probe.count++;
            } finally {
                one.unlock();
            }
            other.lock();
            try {
                probe.count++;
            } finally {
                other.unlock();
            }
        }
        probe.say("traded");
    }

    public static void lock(Lock lock, Probe probe) {
        probe.ready.incrementAndGet();
        lock.lock();
        try {
            probe.say("got it");
        } finally {
            lock.unlock();
        }
    }

    public static void await(Lock lock, Condition condition, Probe probe, String then) throws InterruptedException {
        lock.lock();
        try {
            probe.ready.incrementAndGet();
            try {
                condition.await();
            } finally {
                condition.signal(); // throws without the lock
                probe.say(then);
            }
        } finally {
            lock.unlock();
        }
    }

    public static void awaitUninterruptibly(Lock lock, Condition condition, Probe probe) {
        lock.lock();
        try {
            probe.ready.incrementAndGet();
            condition.awaitUninterruptibly();
            probe.count++;
        } finally {
            lock.unlock();
        }
    }

    /** Has first, awaits, and then has both. */
    public static void lockAwait(Lock first, Lock lock, Condition condition, Probe probe) throws InterruptedException {
        first.lock();
        try {
            await(lock, condition, probe, "took it back");
        } finally {
            first.unlock();
        }
    }

    /** Has lock, signals, waits for go and wants the other. */
    public static void signalThenLock(Lock lock, Condition condition, Lock other, Probe probe) {
        lock.lock();
        try {
            condition.signal();
            probe.untilGo();
            other.lock();
            try {
                probe.say("has both");
            } finally {
                other.unlock();
            }
        } finally {
            lock.unlock();
        }
    }
}
