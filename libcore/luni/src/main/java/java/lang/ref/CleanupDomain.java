// SPDX-License-Identifier: MIT
package java.lang.ref;

import dalvik.system.VMRuntime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicReference;
import javax.net.ssl.HostnameVerifier;

/**
 * libcore's one object per run of an app: whose objects are whose, so that a run's own thread cleans
 * them ({@link CleanupWorker}); the run's own values of VM-wide defaults; and with -Xone-process its
 * own instances of shared services ({@link PerApp}). An object belongs to its class loader's domain
 * ({@link Owner}), else to the domain of its creating thread's run, else to none.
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

    private static volatile boolean any;

    /** The app's HttpsURLConnection.setDefaultHostnameVerifier; null while it set none. */
    public volatile HostnameVerifier defaultHostnameVerifier;

    /** With -Xone-process the run's Thread.setDefaultUncaughtExceptionHandler; null when it set that. */
    public volatile Thread.UncaughtExceptionHandler defaultUncaughtExceptionHandler = AppEnd.LAST_HANDLER;
    /** The exception that a handler of the run is dealing with now. */
    public final AtomicReference<Throwable> uncaught = new AtomicReference<>();
    /** AppEnd's: the last piece of the run's work that was over its limit. */
    public volatile AppEnd.TimedOut timedOut;

    final ThreadGroup group;
    private final CleanupWorker worker;
    volatile boolean unwatched; // a finalizer was over its limit: as on Android nothing watches from then on
    private volatile boolean ended; // set by ART's art_stop_app, never cleared

    private final Object servicesLock = new Object(); // a leaf: only this class's own code runs under it
    private volatile Object[] values = {}; // by PerApp.index; replaced, never written to
    private final ArrayList<PerApp<?>> made = new ArrayList<>(); // those with a value
    private final ArrayList<OpenService> open = new ArrayList<>();
    private boolean servicesClosed;

    /** The domain of group's threads and of the subgroups made after it. */
    public CleanupDomain(ThreadGroup group) {
        this.group = group;
        worker = new CleanupWorker(this);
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

    /**
     * Has a thread of no app clean the objects that the run left, and lets go of the run, which can stay
     * in memory for good without it. The embedder calls it once the run's threads are gone, since one of
     * them may have been the cleanup thread in the middle of its work.
     */
    public void cleanUpEnded() {
        if (!ended)
            throw new IllegalStateException("the run of " + group + " hasn't ended");
        worker.cleanUpEnded();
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

    // null: ART's daemons clean referent
    private static CleanupWorker workerFor(Object referent) {
        CleanupDomain domain = of(referent);
        return domain != null ? domain.worker : CleanupWorker.VM;
    }

    /** FinalizerReference.add's queue for referent; null for FinalizerDaemon's. */
    static ReferenceQueue<Object> finalizerQueueFor(Object referent) {
        CleanupWorker worker = workerFor(referent);
        return worker != null ? worker.finalizers : null;
    }

    /** Cleaner's queue for referent; null: the Cleaner runs where it's enqueued. */
    public static ReferenceQueue<Object> cleanerQueueFor(Object referent) {
        CleanupWorker worker = workerFor(referent);
        return worker != null ? worker.cleaners : null;
    }
}
