// SPDX-License-Identifier: MIT
package java.lang.ref;

/**
 * A value of shared code that each run of an app has for itself with -Xone-process, such as a
 * thread pool. The VM has one too, for threads of no app; without the option it is everybody's.
 *
 * @hide
 */
public abstract class PerApp<T> {
    private static int count;

    final int index; // in CleanupDomain.values
    private volatile T ofVm;

    protected PerApp() {
        synchronized (PerApp.class) {
            index = count++;
        }
    }

    /**
     * Called without a lock, on a thread that asks for the value. It starts no thread and opens
     * nothing: of two values made at the same time one is dropped.
     */
    protected abstract T make();

    /**
     * The run of value has ended. Runs no code of the app and takes no lock that such code can run
     * under: a thread that is left over may hold it for good.
     */
    protected abstract void close(T value);

    /**
     * The value of the calling thread's run, a closed one once CleanupDomain.closeServices() was called;
     * the VM's in the initializer of a shared class, as for {@link AppStatic}.
     */
    public final T get() {
        if (CleanupDomain.ONE_PROCESS) {
            CleanupDomain domain = CleanupDomain.current;
            if (domain != null)
                return domain.valueOf(this);
        }
        return getForVm();
    }

    /** The VM's own value, on any thread. */
    public final T getForVm() {
        T value = ofVm;
        return value != null ? value : makeForVm();
    }

    private T makeForVm() {
        T made = make();
        synchronized (this) {
            if (ofVm == null)
                ofVm = made;
            return ofVm;
        }
    }
}
