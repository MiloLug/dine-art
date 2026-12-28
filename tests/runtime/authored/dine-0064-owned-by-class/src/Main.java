// SPDX-License-Identifier: MIT
import dalvik.system.PathClassLoader;
import java.lang.ref.CleanupDomain;
import java.lang.ref.WeakReference;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ForkJoinTask;
import java.util.concurrent.RecursiveAction;
import java.util.function.Supplier;

public class Main extends TwoRuns {
    static class OwnerLoader extends PathClassLoader implements CleanupDomain.Owner {
        private final CleanupDomain domain;

        OwnerLoader(String path, CleanupDomain domain) {
            super(path, Main.class.getClassLoader());
            this.domain = domain;
        }

        @Override public CleanupDomain cleanupDomain() {
            return domain;
        }
    }

    /** A run's class is used on a thread of no app; then the run ends. */
    static WeakReference<ClassLoader> used(boolean ownLoader) throws Exception {
        Run run = new Run("c");
        ClassLoader loader = ownLoader ? new PathClassLoader(CODE, new OwnerLoader("", run.domain)) : new OwnerLoader(CODE, run.domain);
        System.out.println("on a thread of no app: "
                + on(null, () -> ((Supplier<?>) loader.loadClass("Owned").newInstance()).get()));
        run.finish();
        return new WeakReference<>(loader);
    }

    static void leaves(String what, WeakReference<ClassLoader> loader) {
        for (int i = 0; i < 100 && loader.get() != null; i++) {
            Runtime.getRuntime().gc();
            Runtime.getRuntime().runFinalization();
        }
        System.out.println("after the run " + what + (loader.get() == null ? " goes" : " STAYS"));
    }

    static class Fails extends RecursiveAction {
        @Override protected void compute() {
            throw new IllegalStateException("by the task");
        }
    }

    static Object join(ForkJoinTask<?> task) {
        try {
            return task.get();
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            while (cause != null && cause.getCause() != null) // each thread gets one of its own around it
                cause = cause.getCause();
            return "failed " + cause;
        } catch (InterruptedException e) {
            return e;
        }
    }

    static void failsAndJoins(String what, Run failing, Run joining) throws Exception {
        ForkJoinTask<?> task = new Fails();
        call(failing, task::quietlyInvoke);
        System.out.println(what + ": " + on(joining, () -> join(task)));
        call(joining, () -> {
            task.reinitialize();
            task.quietlyInvoke();
        });
        System.out.println("  again, the other way: " + on(failing, () -> join(task)));
    }

    public static void main(String[] args) throws Exception {
        begin("owned", app -> {});
        leaves("the app's loader", used(false));
        leaves("a loader that the app made", used(true));

        twoNew();
        failsAndJoins("fails in a, joined in b", a, b);
        failsAndJoins("fails in a, joined by no app", a, null);
        end();
    }
}
