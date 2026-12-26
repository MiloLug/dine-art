// SPDX-License-Identifier: MIT
package java.lang.ref;

import dalvik.system.VMRuntime;
import java.util.ArrayList;
import java.util.Arrays;
import javax.net.ssl.HostnameVerifier;
import sun.misc.Cleaner;

/**
 * One app's cleanup thread, in the app's ThreadGroup: it runs the finalizers and Cleaners of the
 * app's objects, so they see the app and a slow one holds up only that app. An object belongs to
 * its class loader's domain ({@link Owner}), else to the domain of its creating thread's run,
 * else to none (ART's daemons clean it). The thread starts with the first object to clean and
 * exits after IDLE_MILLIS without one.
 *
 * It is also libcore's one object per app, so an app's own values of VM-wide defaults live here, and
 * with -Xone-process its own instances of shared services ({@link PerApp}).
 *
 * @hide
 */
public final class CleanupDomain {
    /** A class loader whose classes' objects belong to an app. */
    public interface Owner {
        /** The app's domain; null while the app doesn't run. */
        CleanupDomain cleanupDomain();
    }

    /** Something open whose threads wait in a native call, where no kick of a stop reaches them. */
    public interface OpenService {
        /** The run has ended: its threads leave now. Runs no code of the app, like {@link PerApp#close}. */
        void runEnded();
    }

    /** Whether the VM option -Xone-process is set: the embedder runs several apps in this VM. */
    public static final boolean ONE_PROCESS = VMRuntime.isOneProcess();

    private static final long IDLE_MILLIS = 10_000;
    private static volatile boolean any;

    /** The app's HttpsURLConnection.setDefaultHostnameVerifier; null while it set none. */
    public volatile HostnameVerifier defaultHostnameVerifier;

    final Queue finalizers = new Queue(this);
    final Queue cleaners = new Queue(this);
    private final ThreadGroup group;
    private final Object lock = new Object();
    private Thread thread; // null while idle; guarded by lock
    private boolean signalled; // an enqueue since the thread last found both queues empty
    private volatile boolean ended; // set by ART's art_stop_app, never cleared

    private final Object servicesLock = new Object(); // a leaf: only this class's own code runs under it
    private volatile Object[] values = {}; // by PerApp.index; replaced, never written to
    private final ArrayList<PerApp<?>> made = new ArrayList<>(); // those with a value
    private final ArrayList<OpenService> open = new ArrayList<>();
    private boolean servicesClosed;

    /** The domain of group's threads and of the subgroups made after it. */
    public CleanupDomain(ThreadGroup group) {
        this.group = group;
        any = true;
        group.setCleanupDomain(this);
    }

    /** Whether this VM has loaded apps: a thread without a domain may then be any app's. */
    public static boolean any() {
        return any;
    }

    /** Whether this run of the app has ended: no code of it runs any more. */
    public boolean hasEnded() {
        return ended;
    }

    @SuppressWarnings("unchecked") // values[p.index] comes from p.make()
    <T> T valueOf(PerApp<T> service) {
        Object[] all = values;
        Object value = service.index < all.length ? all[service.index] : null;
        return value != null ? (T) value : makeValue(service);
    }

    @SuppressWarnings("unchecked")
    private <T> T makeValue(PerApp<T> service) {
        T value = service.make();
        boolean closed;
        synchronized (servicesLock) {
            Object[] all = values;
            if (service.index < all.length && all[service.index] != null)
                return (T) all[service.index];
            all = Arrays.copyOf(all, Math.max(all.length, service.index + 1));
            all[service.index] = value;
            values = all;
            made.add(service);
            closed = servicesClosed;
        }
        if (closed)
            service.close(value);
        return value;
    }

    /** False when the run's services are closed: the caller then closes service itself. */
    public boolean addOpen(OpenService service) {
        synchronized (servicesLock) {
            return !servicesClosed && open.add(service);
        }
    }

    public void removeOpen(OpenService service) {
        synchronized (servicesLock) {
            open.remove(service);
        }
    }

    /**
     * Ends the run's pools, timeouts, channel groups and watch services. The embedder calls it right
     * after art_stop_app, beside the kicks, since a thread in epoll_wait leaves only through it. It is
     * meant to wait for nothing of the app; a caller that others depend on still gives it a thread and a
     * deadline.
     */
    public void closeServices() {
        if (!ended)
            throw new IllegalStateException("the run of " + group + " hasn't ended");
        OpenService[] toEnd;
        PerApp<?>[] toClose;
        synchronized (servicesLock) {
            if (servicesClosed)
                return;
            servicesClosed = true;
            toEnd = open.toArray(new OpenService[0]);
            toClose = made.toArray(new PerApp<?>[0]);
        }
        for (OpenService service : toEnd) {
            try {
                service.runEnded();
            } catch (Throwable e) {
                System.logE("CleanupDomain: can't end " + service.getClass().getName(), e);
            }
        }
        for (PerApp<?> service : toClose) {
            try {
                closeValue(service);
            } catch (Throwable e) {
                System.logE("CleanupDomain: can't close " + service.getClass().getName(), e);
            }
        }
    }

    private <T> void closeValue(PerApp<T> service) {
        service.close(valueOf(service));
    }

    static final class Queue extends ReferenceQueue<Object> {
        final CleanupDomain domain;

        Queue(CleanupDomain domain) {
            this.domain = domain;
        }
    }

    private static CleanupDomain of(Object referent) {
        ClassLoader loader = referent.getClass().getClassLoader();
        if (loader instanceof Owner) {
            CleanupDomain domain = ((Owner) loader).cleanupDomain();
            if (domain != null)
                return domain;
        }
        return Thread.currentCleanupDomain();
    }

    /** FinalizerReference.add's queue for referent: its domain's, else null. */
    static ReferenceQueue<Object> finalizerQueueFor(Object referent) {
        CleanupDomain domain = of(referent);
        return domain != null ? domain.finalizers : null;
    }

    /** Cleaner's queue for referent: its domain's, else null (the Cleaner runs where it's enqueued). */
    public static ReferenceQueue<Object> cleanerQueueFor(Object referent) {
        CleanupDomain domain = of(referent);
        return domain != null ? domain.cleaners : null;
    }

    // after the reference is on its queue: run() polls again after each signal, so none is missed
    void enqueued() {
        // Objects of shared classes stay uncleaned with the app's: a present limit (:=MA3::T8=:).
        if (ended)
            return;
        synchronized (lock) {
            signalled = true;
            if (thread != null) {
                lock.notifyAll();
                return;
            }
            // made by whichever thread enqueues (ReferenceQueueDaemon): nothing may come from it
            try {
                Thread started = new Thread(group, this::run, "CleanupDaemon");
                started.setDaemon(true);
                started.setPriority(Thread.NORM_PRIORITY);
                started.start();
                thread = started;
            } catch (Throwable e) { // no thread now (OOM, shutdown): the next enqueue tries again
                System.logE("CleanupDomain: can't start a cleanup thread", e);
            }
        }
    }

    private void run() {
        while (!ended) {
            Reference<?> reference = finalizers.poll();
            if (reference != null) {
                Daemons.finalizeReference((FinalizerReference<?>) reference);
                continue;
            }
            reference = cleaners.poll();
            if (reference != null) {
                ((Cleaner) reference).clean();
                continue;
            }
            synchronized (lock) {
                if (!signalled) {
                    try {
                        lock.wait(IDLE_MILLIS);
                    } catch (InterruptedException ignored) {
                    }
                }
                if (!signalled) {
                    thread = null;
                    return;
                }
                signalled = false;
            }
        }
    }
}
