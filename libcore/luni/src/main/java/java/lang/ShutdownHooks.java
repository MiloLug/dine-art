// SPDX-License-Identifier: MIT
package java.lang;

import java.util.ArrayList;
import java.util.List;

/** The threads that run at an exit: the VM's or, with -Xone-process, those of one app's run. */
final class ShutdownHooks {
    private final List<Thread> hooks = new ArrayList<>();
    private boolean running;

    void add(Thread hook) {
        if (hook == null)
            throw new NullPointerException("hook == null");
        synchronized (hooks) {
            checkNotRunning();
            if (hook.started)
                throw new IllegalArgumentException("Hook has already been started");
            if (hooks.contains(hook))
                throw new IllegalArgumentException("Hook already registered.");
            hooks.add(hook);
        }
    }

    boolean remove(Thread hook) {
        if (hook == null)
            throw new NullPointerException("hook == null");
        synchronized (hooks) {
            checkNotRunning();
            return hooks.remove(hook);
        }
    }

    private void checkNotRunning() {
        if (running)
            throw new IllegalStateException("VM already shutting down");
    }

    /**
     * Starts the hooks and waits for them. A second call returns at once: a hook that calls
     * System.exit must not wait for itself.
     */
    void run() {
        Thread[] toRun;
        synchronized (hooks) {
            if (running)
                return;
            running = true;
            toRun = hooks.toArray(new Thread[0]);
        }
        for (Thread hook : toRun) {
            try {
                hook.start();
            } catch (Throwable e) { // the end goes on without it
                try {
                    System.logE("can't start an exit hook", e);
                } catch (Throwable ignored) {
                }
            }
        }
        for (Thread hook : toRun) {
            try {
                hook.join();
            } catch (InterruptedException ignored) { // the end goes on
            }
        }
    }
}
