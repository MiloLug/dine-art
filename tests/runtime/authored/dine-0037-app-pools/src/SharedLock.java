// SPDX-License-Identifier: MIT
import java.util.concurrent.Semaphore;
import java.util.concurrent.locks.ReentrantLock;
import java.util.concurrent.locks.StampedLock;

/** Locks of shared code, as ForkJoinTask's for its exceptions, each with a way of its own to restore an interruption. */
public enum SharedLock {
    REENTRANT {
        private ReentrantLock lock;

        @Override void renew() {
            lock = new ReentrantLock();
        }

        @Override void take() {
            lock.lock();
        }

        @Override void give() {
            lock.unlock();
        }

        @Override boolean isFree() {
            return !lock.isLocked();
        }
    },
    SEMAPHORE {
        private Semaphore lock;

        @Override void renew() {
            lock = new Semaphore(1);
        }

        @Override void take() {
            lock.acquireUninterruptibly();
        }

        @Override void give() {
            lock.release();
        }

        @Override boolean isFree() {
            return lock.availablePermits() == 1;
        }
    },
    STAMPED_WRITE {
        private StampedLock lock;

        @Override void renew() {
            lock = new StampedLock();
        }

        @Override void take() {
            lock.writeLock();
        }

        @Override void give() {
            lock.tryUnlockWrite();
        }

        @Override boolean isFree() {
            return !lock.isWriteLocked();
        }

        @Override boolean hasOwner() {
            return false;
        }
    },
    STAMPED_READ {
        private StampedLock lock;

        @Override void renew() {
            lock = new StampedLock();
        }

        @Override void hold() {
            lock.writeLock();
        }

        @Override void release() {
            lock.tryUnlockWrite();
        }

        @Override void take() {
            lock.readLock();
        }

        @Override void give() {
            lock.tryUnlockRead();
        }

        @Override boolean isFree() {
            return !lock.isReadLocked();
        }

        @Override boolean hasOwner() {
            return false;
        }
    };

    volatile Thread user;

    abstract void renew();

    abstract void take();

    abstract void give();

    abstract boolean isFree();

    /** The stop's next kick ends a wait for a lock without one, maybe before Main has seen it. */
    boolean hasOwner() {
        return true;
    }

    /** Takes it so that take() waits. */
    void hold() {
        take();
    }

    void release() {
        give();
    }

    /** Runs body, then takes the lock, as a pool's worker does whose task threw. */
    public Runnable after(Runnable body) {
        return () -> {
            try {
                body.run();
            } finally {
                user = Thread.currentThread();
                take();
                try {
                    Thread.yield();
                } finally {
                    give();
                }
            }
        };
    }
}
