// SPDX-License-Identifier: MIT
package java.lang.ref;

import dalvik.system.VMRuntime;
import java.security.Security;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicReference;

/**
 * libcore's one object per run of an app: whose objects are whose, so that a run's own thread cleans
 * them ({@link CleanupWorker}); the run's own values of VM-wide defaults; and with -Xone-process its
 * own instances of shared services ({@link PerApp}). An object belongs to the domain of its class
 * loader or the nearest parent with one ({@link Owner}), else to that of its creating thread's run, else to none.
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

    private static final Object anyLock = new Object();
    private static volatile boolean any;

    @AppStatic static CleanupDomain current; // of the VM: null for good

    // ART's, from the first run on: what threads of no app set from then, so that no run finds it. No run.
    private static volatile CleanupDomain outside;

    private static final int STATICS_SIZE = 128; // app_static.cc's kMaxFields
    // ART's: the run's values of the fields marked with AppStatic, and the bits of primitive ones
    private final Object[] statics = ONE_PROCESS ? new Object[STATICS_SIZE] : null;
    private final long[] primitives = ONE_PROCESS ? new long[STATICS_SIZE] : null;

    /** The app's class loader, set by the embedder; null: shared code uses the context class loader. */
    public volatile ClassLoader classLoader;

    // art_set_app_info's and VMRuntime's setters'; not set, ART and VMRuntime use the VM's
    public volatile int targetSdkVersion;
    private volatile String packageName;
    private volatile String dataDirectory;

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
        synchronized (anyLock) {
            if (ONE_PROCESS && !any) {
                Security.keepForApps();
                keepValuesForApps();
            }
            any = true;
        }
        if (ONE_PROCESS)
            setStatics();
        group.setCleanupDomain(this);
    }

    private CleanupDomain() {
        group = null;
        worker = null;
    }

    // The table of the properties that code of no app may already have stays theirs.
    private static void keepValuesForApps() {
        publishOutside(new CleanupDomain(), System.class, "props");
        setVmStatic(System.class, "props", ((Properties) vmStatic(System.class, "props")).clone());
    }

    /**
     * The run whose values the calling thread uses; null on a thread of no app, in the initializer of a
     * shared class, and always without -Xone-process. {@link Thread#currentCleanupDomain} says whose the
     * thread is.
     */
    public static CleanupDomain current() {
        return current;
    }

    /** The loader with the calling app's services and classes named by a property; other without one. */
    public static ClassLoader classLoaderOr(ClassLoader other) {
        CleanupDomain domain = current;
        ClassLoader loader = domain != null ? domain.classLoader : null;
        return loader != null ? loader : other;
    }

    /**
     * Whether the calling thread gets the platform's own trust defaults, whatever was set: a thread of no
     * app beside apps can be the native one of any of them, so what it sets must not count for others.
     */
    public static boolean usesPlatformTrust() {
        return !setsForAll() && current == null;
    }

    /** Whether a default that the calling thread sets is everybody's: without -Xone-process, else before the first run. */
    public static boolean setsForAll() {
        return !ONE_PROCESS || !any;
    }

    // A run has none of these at first, whatever the VM's is, and makes or sets its own.
    private static final String[][] TRUST_DEFAULTS = {
        {"javax.net.SocketFactory", "theFactory"},
        {"javax.net.ssl.SSLContext", "defaultContext"},
        {"javax.net.ssl.SSLSocketFactory", "defaultSocketFactory"},
        {"javax.net.ssl.SSLServerSocketFactory", "defaultServerSocketFactory"},
        {"javax.net.ssl.HttpsURLConnection", "defaultSSLSocketFactory"},
        {"javax.net.ssl.HttpsURLConnection$NoPreloadHolder", "defaultHostnameVerifier"},
        {"libcore.net.NetworkSecurityPolicy", "instance"},
        {"com.android.org.conscrypt.ConscryptEngine", "defaultBufferAllocator"},
    };

    // Values that a run doesn't share with the VM from the start.
    private void setStatics() {
        setStatic(CleanupDomain.class, "current", this);
        Properties ofVm = (Properties) vmStatic(System.class, "props");
        setStatic(System.class, "props", ofVm.clone());
        setStatic(System.class, "in", System.newStandardIn());
        setStatic(System.class, "out", System.newStandardOut(ofVm));
        setStatic(System.class, "err", System.newStandardErr(ofVm));
        try {
            for (String[] field : TRUST_DEFAULTS)
                setStatic(Class.forName(field[0], true, null), field[1], null);
        } catch (ClassNotFoundException e) {
            throw new AssertionError(e);
        }
    }

    /** Sets this run's value of the field of holder, an initialized class, which AppStatic marks. */
    private native void setStatic(Class<?> holder, String field, Object value);

    /** The VM's value of such a field, on any thread. */
    private static native Object vmStatic(Class<?> holder, String field);
    private static native void setVmStatic(Class<?> holder, String field, Object value);

    /** Sets outside, which gets the VM's value of the field, while no other thread is between a look at it and the use. */
    private static native void publishOutside(CleanupDomain made, Class<?> holder, String field);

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

    /**
     * What cleans up after the run; from {@link #cleanUpEnded} on it doesn't keep the run. After a collection
     * {@link CleanupWorker#awaitCleaned} waits for what the run had open to close.
     */
    public CleanupWorker worker() {
        return worker;
    }

    /** The run that type's class loader belongs to, or the nearest parent that is an Owner; null for none. */
    static CleanupDomain ofClass(Class<?> type) {
        for (ClassLoader loader = type.getClassLoader(); loader != null; loader = loader.getParent())
            if (loader instanceof Owner)
                return ((Owner) loader).cleanupDomain();
        return null;
    }

    private static CleanupDomain of(Object referent) {
        CleanupDomain domain = ofClass(referent.getClass());
        return domain != null ? domain : Thread.currentCleanupDomain();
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
