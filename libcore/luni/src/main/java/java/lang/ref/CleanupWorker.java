// SPDX-License-Identifier: MIT
package java.lang.ref;

import java.util.concurrent.TimeoutException;
import sun.misc.Cleaner;

/**
 * Runs the finalizers and Cleaners of one set of objects: those of an app's run
 * ({@link CleanupDomain}) or, with -Xone-process, those of no app ({@link #VM}).
 *
 * A run's thread is in the app's ThreadGroup, starts with the first object to clean and exits after
 * IDLE_MILLIS without one. After the run's end a thread of no app cleans what is left, without the
 * app's code. With -Xone-process a thread that hangs in a piece of work is noticed ({@link Watchdog}):
 * in a living run that is the app's failure, elsewhere another thread goes on in its place.
 *
 * @hide
 */
public final class CleanupWorker {
    private static final long IDLE_MILLIS = 10_000;

    /** For objects of no app; null without -Xone-process, where Daemons cleans them. */
    public static final CleanupWorker VM = CleanupDomain.ONE_PROCESS ? new CleanupWorker(null) : null;

    final Queue finalizers = new Queue(this);
    final Queue cleaners = new Queue(this);
    private final boolean ofVm;
    // Null for the VM's and after the end: the VM's list of FinalizerReferences leads here through each
    // queue, so an object that the run can reach would keep the run, and with it itself, for good.
    private volatile CleanupDomain run;
    private final Object lock = new Object();

    // All guarded by lock. A loop that isn't in its field any more has been replaced and only leaves.
    private Loop loop; // the run's or the VM's; null while idle
    private Loop endedLoop; // after the run's end
    private boolean signalled; // an enqueue since a loop last found both queues empty

    CleanupWorker(CleanupDomain run) {
        this.run = run;
        ofVm = run == null;
    }

    static final class Queue extends ReferenceQueue<Object> {
        final CleanupWorker worker;

        Queue(CleanupWorker worker) {
            this.worker = worker;
        }
    }

    /**
     * Passes both queues, the finalizers' first, behind what is there already: a loop that has it from the
     * second one has cleaned all of that.
     */
    private static final class Marker extends PhantomReference<Object> {
        private final Marker second; // null: this is it
        private boolean reached;

        Marker(Queue queue, Marker second) {
            super(null, queue);
            this.second = second;
            pendingNext = this; // a list of one, for ReferenceQueue.add; without a referent the GC leaves it alone
        }

        void pass() {
            if (second != null) {
                second.enqueue();
            } else {
                reach();
            }
        }

        private synchronized void reach() {
            reached = true;
            notifyAll();
        }

        synchronized boolean await(long millis) throws InterruptedException {
            long end = System.nanoTime() + millis * 1_000_000;
            for (long left; !reached && (left = end - System.nanoTime()) > 0;)
                wait(left / 1_000_000, (int) (left % 1_000_000));
            return reached;
        }
    }

    /**
     * Waits until everything of this worker that the last collection found has been cleaned; false when
     * that takes longer.
     */
    public boolean awaitCleaned(long millis) throws InterruptedException {
        Marker marker = new Marker(cleaners, null);
        ReferenceQueue.add(new Marker(finalizers, marker)); // behind the references that wait to be enqueued
        return marker.await(millis);
    }

    /** Daemons.start, for the VM's: its thread stays. */
    public void start() {
        synchronized (lock) {
            start(new Loop(null));
        }
    }

    /** Daemons.stop: waits for a piece of work that doesn't take too long. */
    public void stop() {
        Thread toStop;
        synchronized (lock) {
            if (loop == null)
                return;
            toStop = loop.thread;
            loop = null;
            lock.notifyAll();
        }
        toStop.interrupt();
        try {
            toStop.join(Watchdog.LIMIT_SECONDS * 1000);
        } catch (InterruptedException ignored) {
        }
    }

    /**
     * After the reference is on its queue: a loop polls again after each signal, so none is missed.
     * Called on ReferenceQueueDaemon, so nothing may come from it.
     */
    void enqueued() {
        try {
            synchronized (lock) {
                if (!hasEnded()) {
                    signalled = true;
                    if (loop != null) {
                        lock.notifyAll();
                    } else {
                        start(new Loop(run));
                    }
                    return;
                }
            }
            cleanUpEnded();
        } catch (Throwable e) { // no thread now (OOM, shutdown): the next enqueue tries again
            if (startAfterEnd())
                return;
            try { // with the text, whose first use allocates
                System.logE("CleanupWorker: can't start a cleanup thread", e);
            } catch (Throwable ignored) {
            }
        }
    }

    // For a run that has ended since the look in enqueued().
    private boolean startAfterEnd() {
        try {
            if (hasEnded()) {
                cleanUpEnded();
                return true;
            }
        } catch (Throwable ignored) { // the caller logs the first one
        }
        return false;
    }

    /** {@link CleanupDomain#cleanUpEnded}. A thread that is left over keeps the run while it lives. */
    void cleanUpEnded() {
        synchronized (lock) {
            run = null;
            loop = null; // it may be one whose thread was born too late to run
            signalled = true;
            if (endedLoop != null) {
                lock.notifyAll();
            } else {
                start(new Loop(null));
            }
        }
    }

    private boolean hasEnded() {
        CleanupDomain run = this.run;
        return run != null ? run.hasEnded() : !ofVm;
    }

    // @GuardedBy("lock")
    private void start(Loop next) {
        next.thread.start();
        if (next.run == null && !ofVm) {
            endedLoop = next;
        } else {
            loop = next;
        }
    }

    private final class Loop extends WatchedWork implements Runnable {
        final CleanupDomain run; // null: a thread of no app
        final Thread thread;
        private Watchdog watchdog; // null: nobody watches

        Loop(CleanupDomain run) {
            this.run = run;
            if (run == null) {
                thread = new Thread(this, ofVm ? "FinalizerDaemon" : "CleanupDaemon", 0);
                watchdog = Watchdog.VM;
            } else {
                thread = new Thread(run.group, this, "CleanupDaemon");
                thread.setPriority(Thread.NORM_PRIORITY);
            }
            thread.setDaemon(true);
        }

        @Override public void run() {
            try {
                if (run == null && !ofVm)
                    AppEnd.runNoAppCode();
                if (run != null && CleanupDomain.ONE_PROCESS && !run.unwatched)
                    startWatchdog();
                if (watchdog != null)
                    watchdog.add(this);
                while (cleanNext()) {
                }
            } finally {
                synchronized (lock) {
                    if (loop == this)
                        loop = null;
                    if (endedLoop == this)
                        endedLoop = null;
                }
                if (watchdog != null) {
                    watchdog.remove(this);
                    if (run != null)
                        watchdog.close();
                }
                if (run != null && run.hasEnded())
                    enqueued();
            }
        }

        // A thread of the run, by the name that apps' handlers know.
        private void startWatchdog() {
            Watchdog own = new Watchdog();
            try {
                Thread watching = new Thread(run.group, own::run, "FinalizerWatchdogDaemon");
                watching.setDaemon(true);
                watching.setPriority(Thread.NORM_PRIORITY);
                watching.start();
                watchdog = own;
            } catch (Throwable e) {
                if (run.hasEnded())
                    return;
                try {
                    System.logE("CleanupWorker: finalizers go unwatched", e);
                } catch (Throwable ignored) {
                }
            }
        }

        // False when the thread has nothing more to do.
        private boolean cleanNext() {
            if (run != null) {
                if (run.hasEnded())
                    return false;
                return clean() || waitForMore();
            }
            try {
                return clean() ? isCurrent() : waitForMore();
            } catch (Throwable e) {
                if (ofVm) {
                    AppEnd.serviceFailed(e);
                } else {
                    // app code that was asked for has thrown ThreadDeath
                    try {
                        if (!(e instanceof ThreadDeath))
                            System.logE("CleanupWorker: after an app's end", e);
                    } catch (Throwable ignored) {
                    }
                }
                return isCurrent();
            }
        }

        // False when both queues are empty.
        private boolean clean() {
            Reference<?> reference = finalizers.poll();
            if (reference instanceof Marker) {
                ((Marker) reference).pass();
                return true;
            }
            if (reference != null) {
                begin(reference.get());
                try {
                    Daemons.finalizeReference((FinalizerReference<?>) reference);
                } finally {
                    end();
                }
                return true;
            }
            reference = cleaners.poll();
            if (reference == null)
                return false;
            if (reference instanceof Marker) {
                ((Marker) reference).pass();
                return true;
            }
            if (run == null) // on Android too nothing watches an app's Cleaners
                begin(reference);
            try {
                ((Cleaner) reference).clean();
            } finally {
                end();
            }
            return true;
        }

        private boolean isCurrent() {
            synchronized (lock) {
                return loop == this || endedLoop == this;
            }
        }

        // False: the time is over, or another thread has this one's place.
        private boolean waitForMore() {
            synchronized (lock) {
                if (!signalled && isCurrent()) {
                    if (watchdog != null)
                        watchdog.remove(this);
                    try {
                        do {
                            lock.wait(ofVm ? 0 : IDLE_MILLIS);
                        } while (ofVm && !signalled);
                    } catch (InterruptedException ignored) {
                    }
                    if (watchdog != null)
                        watchdog.add(this);
                }
                if (!isCurrent())
                    return false;
                if (signalled) {
                    signalled = false;
                    return true;
                }
                if (ofVm)
                    return true;
                if (run == null) {
                    endedLoop = null;
                } else {
                    loop = null;
                }
                return false;
            }
        }

        @Override protected Runnable hangs(Object item) {
            if (run == null && !replace(item))
                return null;
            Throwable late = late(item);
            if (run == null && !ofVm) {
                return () -> {
                    watchdog.remove(this);
                    try {
                        System.logE("CleanupWorker: left behind after an app's end", late);
                    } catch (Throwable ignored) {
                    }
                };
            }
            AppEnd.TimedOut timedOut = new AppEnd.TimedOut(thread, late);
            return () -> {
                if (run != null) {
                    run.unwatched = true;
                    watchdog.close();
                } else {
                    watchdog.remove(this);
                }
                AppEnd.timedOut(timedOut);
            };
        }

        private Throwable late(Object item) {
            boolean cleaner = item instanceof Cleaner;
            Object at = cleaner ? ((Cleaner) item).thunk() : item;
            String what = at.getClass().getName() + (cleaner ? " (Cleaner)" : ".finalize()");
            Throwable late = new TimeoutException(what + " timed out after " + Watchdog.LIMIT_SECONDS + " seconds");
            late.setStackTrace(thread.getStackTrace());
            return late;
        }

        // False when there can't be another thread now.
        private boolean replace(Object item) {
            synchronized (lock) {
                if (!isCurrent())
                    return true;
                try {
                    start(new Loop(null));
                    return true;
                } catch (Throwable e) {
                    if (!ofVm || refusals() < Watchdog.LIMIT_TICKS)
                        return false;
                }
            }
            Throwable late;
            try {
                late = late(item);
            } catch (OutOfMemoryError e) {
                late = e;
            }
            AppEnd.serviceLost(thread, late);
            return false;
        }
    }
}
