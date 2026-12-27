// SPDX-License-Identifier: MIT
import java.lang.reflect.Constructor;
import java.util.Arrays;

public class Main extends Embedder {
    public static void main(String[] args) throws Exception {
        begin("references", app -> {});
        System.out.println("hook set: " + Failures.hook());
        two = run("Works").start().ready(1);
        for (boolean checkJni : new boolean[] {true, false}) {
            Failures.setCheckJni(checkJni);
            for (boolean weak : new boolean[] {false, true}) {
                Refs.weak = weak;
                System.out.println((weak ? "weak global" : "global") + " references, CheckJNI " + (checkJni ? "on" : "off"));
                limit();
                twoAtOnce();
                whoseTheyAre();
                ofNoApp();
                nativeLoop();
                if (weak)
                    loadsCode();
            }
            Refs.weak = false;
            collects();
        }
        two.stop().report();
        end();
    }

    /** Runs the code Apps.name on a thread of a. */
    static Probe also(Run a, String name) throws Exception {
        Constructor<?> made = a.loader.loadClass("Apps$" + name).getDeclaredConstructor();
        made.setAccessible(true);
        Probe.App app = (Probe.App) made.newInstance();
        Probe probe = new Probe();
        a.thread(() -> app.run(probe));
        return probe;
    }

    /** How many threads a has, once it has n or after ten seconds. */
    static String left(Run a, int n) throws InterruptedException {
        await(10, () -> a.threads() == n);
        return a.threads() + " threads left";
    }

    /** The hook's calls since the last look. */
    static String hooks(Run a) {
        StringBuilder calls = new StringBuilder();
        for (Failures.Failure failure : Failures.take()) {
            calls.append(calls.length() == 0 ? "" : "; ").append(failure.kind).append(" of ")
                    .append(failure.tag == a.tag ? a.name : "tag " + failure.tag).append(": ").append(failure.summary);
            if (!failure.details.startsWith(failure.summary + "\n") || !failure.details.contains("Summary:")
                    || !failure.details.contains("  at "))
                calls.append(" DETAILS: ").append(failure.details);
        }
        return calls.length() == 0 ? "no hook call" : "hook: " + calls;
    }

    static void works(String who, Probe probe) throws InterruptedException {
        int before = probe.count;
        if (!await(10, () -> probe.count > before + 100))
            System.out.println("  " + who + " STANDS STILL");
    }

    static void limit() throws Exception {
        Run a = run("Leaks").start().ready(1);
        System.out.println("  Leaks:" + a.said() + ", counted " + Refs.count(a.tag, Refs.weak) + ", " + hooks(a));
        Probe worker = also(a, "Computes");
        works("the worker", worker);
        a.probe.go = true;
        System.out.println("  one more: " + left(a, 1) + a.said() + ", " + hooks(a));
        Probe second = also(a, "LeaksToo");
        await(10, () -> second.ready.get() == 1); // until then the run has one thread either way
        System.out.println("  a second one: " + left(a, 1) + " [" + second.said() + "], " + hooks(a));
        works("the worker", worker);
        works("two", two.probe);
        a.stop();
        System.out.println("  stopped: " + left(a, 0) + ", " + hooks(a));
        Refs.delete(Refs.weak, (long[]) a.probe.thing);
    }

    static void twoAtOnce() throws Exception {
        Run a = run("Leaks").start().ready(1);
        Runtime.getRuntime().gc(); // one while the hook is held would wait for it
        Failures.hold(true);
        a.probe.go = true;
        await(10, () -> Failures.inHook() == 1);
        Probe second = also(a, "AddsMeanwhile");
        boolean goesOn = await(5, () -> second.count >= 20);
        System.out.println("  while the hook's call lasts: the second thread goes on: " + goesOn + " [" + second.said() + "], "
                + a.threads() + " threads");
        Failures.hold(false);
        System.out.println("  after it: " + left(a, 0) + ", " + hooks(a));
        Refs.delete(Refs.weak, (long[]) a.probe.thing);
    }

    static void whoseTheyAre() throws Exception {
        Run a = run("FillsAndWaits").start().ready(1);
        two.thread(() -> {
            Refs.delete(Refs.weak, (long[]) a.probe.thing);
            a.probe.go = true;
        });
        System.out.println("  deleted by two: " + left(a, 0) + a.said() + ", counted " + Refs.count(a.tag, Refs.weak) + ", "
                + hooks(a));
        Refs.delete(Refs.weak, (long[]) a.probe.thing);
        System.out.println("  deleted by nobody's thread: " + (Refs.count(a.tag, Refs.weak) < 100));
    }

    static void ofNoApp() {
        long[] low = Refs.add(Refs.weak, Refs.LOCK, 100), high = Refs.add(Refs.weak, Refs.LOCK, Refs.LIMIT + 100);
        System.out.println("  of no app: " + Arrays.stream(high).filter(ref -> ref != 0).count() + ", " + hooks(two));
        Refs.delete(Refs.weak, low);
        long[] again = Refs.add(Refs.weak, Refs.LOCK, 100);
        int top = Arrays.stream(high).mapToInt(Refs::index).max().getAsInt();
        long below = Arrays.stream(again).filter(ref -> Refs.index(ref) < top).count(); // two takes one at times
        System.out.println("  in the holes below: " + (below >= 95));
        Refs.delete(Refs.weak, again);
        Refs.delete(Refs.weak, high);
    }

    static void nativeLoop() throws Exception {
        Run a = run("NativeLoop").start().ready(1);
        Probe other = also(a, "StartsThreads");
        a.probe.go = true;
        boolean ended = await(30, () -> a.threads() == 0);
        int added = Refs.lastAdded() + other.count;
        // the other thread's come and go
        System.out.println("  a native loop: " + (ended ? "ended" : left(a, 0)) + a.said() + ", refused past twice the limit: "
                + (Math.abs(added - 2 * Refs.LIMIT) < 1000 ? "true" : "FALSE: " + added) + ", " + hooks(a));
        works("two", two.probe);
    }

    static void loadsCode() throws Exception {
        Run a = run("LoadsCode").start().ready(1);
        System.out.println("  loads code at the limit: " + left(a, 0) + a.said() + ", " + hooks(a));
    }

    static void collects() throws Exception {
        Run a = run("Collects").start().ready(1);
        System.out.println("a GC at the limit: " + left(a, 0) + a.said() + ", " + hooks(a));
    }
}
