// SPDX-License-Identifier: MIT
package java.lang;

import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.lang.ref.CleanupDomain;

/**
 * Where an exit or a failure of Java code leaves the VM: through the embedder's hooks
 * (art_set_app_hooks in art_embedder.h) when it set them, else by the end of the process. With
 * -Xone-process a hook ends one app's run, and the calling thread of the run unwinds.
 *
 * @hide
 */
public final class AppEnd {
    // enum art_app_failure
    private static final int UNCAUGHT = 0;
    private static final int TIMED_OUT = 1;
    private static final int SERVICE_LOST = 2;

    private static final int FAILED_STATUS = 10;
    private static final long PAUSE_MILLIS = 250;

    /** The default handler of a VM or a run that set none. */
    public static final Thread.UncaughtExceptionHandler LAST_HANDLER = new LastHandler();

    private static volatile TimedOut timedOut; // the VM's; a run's is in its CleanupDomain

    private AppEnd() {}

    /** The exception that says a piece of work is over its limit, and the thread that hangs in it. */
    public static final class TimedOut {
        final Thread thread;
        final Throwable exception;

        public TimedOut(Thread thread, Throwable exception) {
            this.thread = thread;
            this.exception = exception;
        }
    }

    private static final class LastHandler implements Thread.UncaughtExceptionHandler {
        @Override public void uncaughtException(Thread t, Throwable e) {
            print(t, e);
            failed(t, e);
        }
    }

    /**
     * Prints e to the process's stderr, for a thread that ends below Android's line about it. Not to
     * System.err, which is one for all apps: one that locks it would hold up the others' ends.
     */
    public static void print(Thread thread, Throwable e) {
        try {
            StringWriter text = new StringWriter();
            PrintWriter writer = new PrintWriter(text);
            if (thread != null)
                writer.println("FATAL EXCEPTION: " + thread.getName());
            e.printStackTrace(writer);
            writer.flush();
            new FileOutputStream(FileDescriptor.err).write(text.toString().getBytes());
        } catch (Throwable ignored) { // a full heap: the end matters more than its text
        }
    }

    /** @return whether the embedder set the exit hook */
    public static native boolean handlesExits();

    private static native boolean handlesFailures();

    // Return when the hook does, or at once without one.
    private static native void nativeExit(int status, boolean runHooks, Throwable handled);

    private static native void nativeFailed(int what, Thread thread, Throwable exception);

    /** Stops the calling thread as the end of its run does: it throws a ThreadDeath. */
    private static native void stopThread();

    /** Whether the calling thread is being stopped: art_thread_is_stopping. */
    public static native boolean isStopping();

    /** From here on every app frame on the calling thread, one of no app, ends before its first instruction. */
    public static native void runNoAppCode();

    /** Runtime.exit and halt: returns when the process is to end. */
    static void exit(int status, boolean runHooks) {
        if (!handlesExits())
            return;
        CleanupDomain domain = Thread.currentCleanupDomain();
        if (CleanupDomain.ONE_PROCESS) {
            if (domain == null)
                throw new IllegalStateException("exit(" + status + ") on a thread of no app");
            stopIfEnded(domain);
        }
        nativeExit(status, runHooks, domain != null ? domain.uncaught.get() : null);
        if (CleanupDomain.ONE_PROCESS)
            stopThread();
    }

    /** Ends the calling thread if its run has ended, or is ending it already: neither is a failure or an exit. */
    static void stopIfEnded(CleanupDomain domain) {
        if (isStopping() || (domain != null && domain.hasEnded()))
            stopThread();
    }

    /**
     * An exception that no handler dealt with. Returns only with -Xone-process on a thread of no app,
     * where the VM goes on.
     */
    public static void failed(Thread thread, Throwable exception) {
        CleanupDomain domain = Thread.currentCleanupDomain();
        stopIfEnded(domain);
        if (handlesFailures()) {
            TimedOut late = domain != null ? domain.timedOut : timedOut;
            if (late != null && late.exception == exception) {
                nativeFailed(TIMED_OUT, late.thread, exception);
            } else {
                nativeFailed(UNCAUGHT, thread, exception);
            }
            if (CleanupDomain.ONE_PROCESS) {
                if (domain == null)
                    return;
                stopThread();
            }
        }
        Runtime.getRuntime().haltVm(FAILED_STATUS);
    }

    /**
     * Hands late's exception to the default handler of the calling thread's run or of the VM.
     * {@link #failed} knows it again when it gets there.
     */
    public static void timedOut(TimedOut late) {
        CleanupDomain domain = Thread.currentCleanupDomain();
        Throwable exception = late.exception;
        if (domain != null) {
            domain.timedOut = late;
        } else {
            timedOut = late;
        }
        Thread.UncaughtExceptionHandler handler = Thread.getDefaultUncaughtExceptionHandler();
        if (handler != null) {
            handler.uncaughtException(Thread.currentThread(), exception);
        } else {
            try {
                System.logE("no default handler for this", exception);
            } catch (Throwable ignored) {
            }
            failed(Thread.currentThread(), exception);
        }
    }

    /**
     * The loop of a thread that every app needs has met exception. Returns once it is reported, so that
     * the loop goes on; throws it again on a thread of an app, without -Xone-process and without a hook.
     */
    public static void serviceFailed(Throwable exception) {
        if (!CleanupDomain.ONE_PROCESS || Thread.currentCleanupDomain() != null || !handlesFailures())
            AppEnd.<RuntimeException>rethrow(exception);
        try {
            // an app that fills the heap is no failure of the service
            if (!(exception instanceof OutOfMemoryError || exception instanceof InterruptedException))
                failed(Thread.currentThread(), exception);
            Thread.sleep(PAUSE_MILLIS); // a loop that fails each time doesn't spin
        } catch (OutOfMemoryError | InterruptedException ignored) {
        }
    }

    /** thread, which every app needs, can't go on and nothing can take its place: the process ends. */
    public static void serviceLost(Thread thread, Throwable exception) {
        try {
            System.logE("the VM can't go on without \"" + thread.getName() + "\"", exception);
        } catch (Throwable ignored) {
        }
        if (handlesFailures())
            nativeFailed(SERVICE_LOST, thread, exception);
        Runtime.getRuntime().haltVm(FAILED_STATUS);
    }

    @SuppressWarnings("unchecked")
    private static <T extends Throwable> void rethrow(Throwable e) throws T {
        throw (T) e;
    }
}
