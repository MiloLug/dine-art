// SPDX-License-Identifier: MIT
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.LinkedBlockingQueue;

public class Main extends Embedder {
    static final String[] ROWS = {"wrongArgument", "wrongConstructorArgument", "unconstructed", "nullReceiver",
            "nullNonvirtualReceiver", "releaseNullArray", "releaseNullString", "releaseOfNothing", "refusedCritical",
            "callInCritical", "nestsInCritical", "nestsKeptCritical", "keepsCritical", "keepsMonitor",
            "keepsMonitorOfDeleted", "exitsDeleted", "entersAndCalls", "popsDeletedFirst", "popsAfter", "popsNothing",
            "nestsPop", "nestsPush", "badDescriptor", "returnsWrongType", "returnsDeleted", "exitsItsOwn"};
    static final String[] ROWS_WITHOUT = {"nullReceiver", "nullNonvirtualReceiver", "returnsDeleted",
            "popsDeletedFirst", "popsAfter", "popsNothing", "nestsPop", "nestsPush", "badDescriptor", "exitsItsOwn"};

    public static void main(String[] args) throws Exception {
        begin("jnierrors", app -> {});
        System.out.println("hook set: " + Failures.hook());
        Failures.logErrors();
        Calls.init();
        run("Works").start().ready(1).stop().report(); // so that later runs' classes are all loaded and initialized
        for (boolean checkJni : new boolean[] {true, false}) {
            Failures.setCheckJni(checkJni);
            System.out.println("CheckJNI " + (checkJni ? "on" : "off"));
            for (String row : checkJni ? ROWS : ROWS_WITHOUT) {
                ofAnApp(row);
                ofNoApp(row);
            }
            uses(checkJni);
            deletes();
        }
        Failures.setCheckJni(true);
        System.out.println("otherThreadsEnv");
        ofNoApp("otherThreadsEnv");
        late();
        letGo();
        afterTheEnd();
        service();
        System.out.println("a native service: works: " + Calls.nativeService() + ", " + hooks(null));
        loopInCritical();
        two.thread(() -> {}).ends(10);
        end();
    }

    /** An app whose native code never leaves a critical region, beside one that needs collections. */
    static void loopInCritical() throws Exception {
        Run a = run("LoopsInCritical").start().ready(1);
        await(10, () -> Calls.allocated() > 0);
        System.out.println("a loop in a critical region: " + hooks(a));
        a.stop();
        int before = Calls.allocated();
        Run b = run("Collects").start();
        // the time in which a stop has to end
        boolean collects = await(5, () -> b.probe.ready.get() == 1);
        // more than the heap holds
        boolean allocates = await(60, () -> Calls.allocated() - before > 20_000);
        System.out.println(" another app: collections: " + (collects ? b.probe.count + " of 20" : "HELD UP")
                + ", the loop's garbage is collected: " + allocates + ", threads in it: " + a.threads());
        Calls.endLoop();
        System.out.println(" after it: " + (a.ends(10) && b.ends(10) ? "ended" : "STILL THERE") + a.said());
    }

    /** Numbers and addresses differ from run to run. */
    static String constant(String message) {
        return message.replaceAll("0x[0-9a-f]+", "0x..").replaceAll("@[0-9a-f]+", "@..").replaceAll("\\[\\d+,", "[..,")
                .replaceAll("tid( |=)\\d+", "tid$1..").replaceAll("Thread-\\d+", "Thread-..");
    }

    /** The hook's calls since the last look, which the log must have too, whole. */
    static String hooks(Run a) {
        StringBuilder calls = new StringBuilder();
        String errors = String.join("\n", Failures.takeErrors());
        for (Failures.Failure failure : Failures.take()) {
            calls.append(calls.length() == 0 ? "" : "; ").append(failure.kind)
                    .append(a != null && failure.tag == a.tag ? "" : failure.tag == 0 ? " of no app" : " OF TAG " + failure.tag)
                    .append(": ").append(constant(failure.summary));
            if (!errors.contains(failure.details.trim()))
                calls.append(" NOT IN THE LOG: ").append(failure.details);
        }
        return calls.length() == 0 ? "no hook call" : calls.toString();
    }

    static void ofAnApp(String row) throws Exception {
        Run a = run("Row");
        a.probe.thing = row;
        a.start().ready(1);
        long begin = System.nanoTime();
        boolean ended = a.ends(10), late = System.nanoTime() - begin > 4_500_000_000L;
        System.out.println(" " + row + ": " + (ended ? "" : "STILL THERE, ") + (ended && late ? "AT THE DEADLINE, " : "") + (a.said().isEmpty() ? "" : a.said() + ", ") + hooks(a));
        free(row, Calls.LOCK);
    }

    static void ofNoApp(String row) throws Exception {
        Calls.called = Calls.nested = false;
        Object result = Calls.row(row);
        System.out.println("  of no app: " + (result == null ? "" : "GAVE " + result.getClass() + ", ")
                + (Calls.called ? "CALLED IT, " : "") + hooks(null) + (row.equals("entersAndCalls") && !Calls.nested ? " NOT ON" : ""));
        free(row, Calls.LOCK);
        Runtime.getRuntime().gc();
    }

    /** Each function with each kind of bad reference on a thread that goes on, and some on an app's. */
    static void uses(boolean checkJni) throws Exception {
        int right = 0;
        for (int use = 0; use < Calls.uses(); use++) {
            for (int kind = 0; kind < Calls.KINDS.length; kind++) {
                boolean failed = Calls.useBad(use, kind, Calls.weak);
                List<Failures.Failure> failures = Failures.take();
                boolean once = checkJni ? failures.size() >= 1 : failures.size() == 1;
                if (failed && once && failures.get(0).tag == 0) {
                    right++;
                } else {
                    System.out.println(" " + Calls.useName(use) + ", " + Calls.KINDS[kind] + ": " + (failed ? "" : "NOT 0, ")
                            + failures.size() + " HOOK CALLS");
                    for (Failures.Failure failure : failures)
                        System.out.println("    " + constant(failure.summary));
                }
            }
        }
        System.out.println(" bad references: " + right);
        Runtime.getRuntime().gc();
        for (int kind = 0; kind < Calls.KINDS.length; kind++) {
            Run a = run("UsesBad");
            a.probe.count = kind;
            a.start().ready(1);
            a.ends(10);
            System.out.println(" " + Calls.KINDS[kind] + ": " + a.threads() + " left" + a.said() + ", " + hooks(a));
        }
    }

    static void deletes() throws Exception {
        for (int kind = 0; kind < Calls.CLEARED_WEAK; kind++) {
            Calls.deleteTwice(kind);
            System.out.println(" " + Calls.KINDS[kind] + " twice, of no app: " + hooks(null));
            Run a = run("DeletesTwice");
            a.probe.count = kind;
            a.start().ready(1);
            a.ends(10);
            System.out.println("  of an app: " + a.threads() + " left" + a.said() + ", " + hooks(a));
        }
    }

    /** Errors of a run that has ended. */
    static void late() throws Exception {
        Run a = run("FailsLate").start();
        await(10, Calls::waits);
        a.stop();
        Failures.takeErrors();
        Calls.go();
        boolean ended = a.ends(10);
        int ignored = 0;
        for (String error : Failures.takeErrors())
            ignored += error.startsWith("Ignored on thread ") ? 1 : 0;
        System.out.println("after the stop: " + (ended ? "ended" : "STILL THERE") + a.said() + ", ignored " + ignored + ", " + hooks(a));
        free("late", Calls.LOCK);
    }

    /** Neither the report nor what ART keeps for a failed call holds the run that it ended. */
    static void letGo() throws Exception {
        for (String row : new String[] {"wrongArgument", "keepsMonitor", "keepsCritical", "returnsWrongType"}) {
            WeakReference<?>[] of = failed(row);
            boolean gone = await(30, () -> {
                Runtime.getRuntime().gc();
                Thread.sleep(20);
                return of[0].get() == null && of[1].get() == null;
            });
            System.out.println("a run that " + row + " ended is let go: " + gone);
        }
    }

    static WeakReference<?>[] failed(String row) throws Exception {
        Run a = run("Row");
        a.probe.thing = row;
        a.start().ready(1);
        a.ends(10);
        Failures.take();
        a.finish();
        return new WeakReference<?>[] {new WeakReference<>(a.domain), new WeakReference<>(a.loader)};
    }

    /** An object of shared code, made on a thread of the run. */
    static class FailsFinal {
        static Object[] kept;

        @Override protected void finalize() throws Exception {
            Calls.row("wrongArgument");
        }
    }

    /** The thread that cleans up after a run is of no app: its errors are reported, and it goes on. */
    static void afterTheEnd() throws Exception {
        Run a = run("Works");
        a.thread(() -> FailsFinal.kept = new Object[] {new FailsFinal(), new FailsFinal()}).joined();
        a.finish();
        FailsFinal.kept = null;
        List<Failures.Failure> failures = new ArrayList<>();
        await(30, () -> {
            Runtime.getRuntime().gc();
            Thread.sleep(20);
            failures.addAll(Failures.take());
            return failures.size() >= 2;
        });
        String said = "";
        for (Failures.Failure failure : failures)
            said += ", " + (failure.tag == 0 ? "of no app" : "OF TAG " + failure.tag) + " on " + failure.thread;
        System.out.println("two finalizers after the end" + said);
        Failures.takeErrors();
    }

    /** A loop that serves all apps, one of whose items hits an error. */
    static void service() throws Exception {
        LinkedBlockingQueue<Runnable> queue = new LinkedBlockingQueue<>();
        Thread service = new Thread(() -> {
            try {
                while (true)
                    queue.take().run();
            } catch (InterruptedException e) {
                // the end of the test
            }
        });
        service.start();
        Run a = run("Works").start().ready(1), b = run("Works").start().ready(1);
        for (String row : ROWS) {
            queue.add(() -> {
                try {
                    Calls.row(row);
                } catch (Exception e) {
                    System.out.println("THREW " + e);
                }
            });
        }
        queue.add(() -> a.probe.go = true);
        queue.add(() -> b.probe.go = true);
        System.out.println("a service: serves both: " + (a.ends(10) && b.ends(10)) + ", hook calls: " + Failures.take().size());
        service.interrupt();
        service.join();
    }
}
