// SPDX-License-Identifier: MIT
import java.io.File;
import java.lang.ref.CleanupDomain;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;

public class Main extends Embedder {
    public static void main(String[] args) throws Exception {
        countsUncaught = false;
        begin("appexit", app -> {});
        if (args.length == 2) {
            child(args[1]);
            return;
        }
        Hooks.Child[] children = {
            new Hooks.Child("fullHeap", "-Xone-process", "-Xmx16m"),
            new Hooks.Child("noHookFailure", "-Xone-process"),
            new Hooks.Child("onlyFailedHook", "-Xone-process"),
            new Hooks.Child("exitVm", "-Xone-process"),
        };
        Hooks.set(true, true, false);
        Hooks.keepErrors();
        exits();
        noApp();
        fromHandler();
        mayWait();
        uncaught();
        lockedStream();
        endedRuns();
        perRun();
        Hooks.none("at the end");
        for (Hooks.Child child : children)
            child.report();
        end();
    }

    static Run exit(String name, String how) throws Exception {
        Run a = run(name);
        a.probe.thing = how;
        return a.start();
    }

    /** The calling thread ends, not one instruction further; the run's others go on. */
    static void exits() throws Exception {
        for (String how : new String[] {"System.exit", "Runtime.exit", "Runtime.halt", "in a finally"}) {
            Run a = exit("Exits", how);
            Hooks.next(how, a);
            a.report();
            a.thread(() -> a.probe.say("another thread runs")).joined();
            System.out.println(a.name + ":" + a.said());
        }
        Hooks.nextThrows();
        Run a = exit("Exits", "System.exit");
        Hooks.next("a hook that throws", a);
        a.report();
    }

    static void noApp() throws Exception {
        for (int i = 0; i < 2; i++) {
            try {
                if (i == 0)
                    System.exit(1);
                else
                    Runtime.getRuntime().halt(1);
                System.out.println("no app: WENT ON");
            } catch (IllegalStateException e) {
                System.out.println("no app: " + e.getMessage());
            }
        }
        Hooks.none("no app");
    }

    static void fromHandler() throws Exception {
        Run a = run("ExitInHandler").start();
        Hooks.next("in a handler", a);
        a.report();
        a = run("ExitBesideHandler").start();
        Hooks.next("beside a handler", a);
        a.report();
        Hooks.next("after it returned", a);
    }

    static void mayWait() throws Exception {
        String[] cases = {"shared monitor", "own monitor", "shared monitor, halt", "below a shared method"};
        for (String how : cases) {
            Run a = run("MayWait");
            a.probe.thing = how;
            a.probe.lock = new ConcurrentHashMap<Object, Object>();
            a.start();
            Hooks.next(how, a);
            a.report();
            free(how, Integer.class);
        }
    }

    static void uncaught() throws Exception {
        for (String how : new String[] {"no handler", "default handler", "passes on", "thread's handler", "null", "unprintable"}) {
            Run a = run("Uncaught");
            a.probe.thing = how;
            a.start();
            if (how.equals("no handler") || how.equals("passes on") || how.equals("unprintable"))
                Hooks.next(how, a);
            a.joined();
            Hooks.none(how);
            a.thread(() -> a.probe.say("another thread runs")).joined();
            System.out.println(how + ":" + a.said());
            Hooks.printErrors();
        }

        Thread thread = new Thread(() -> {
            throw new IllegalStateException("of no app");
        }, "service");
        thread.start();
        thread.join();
        Hooks.next("no app", null);
        Hooks.printErrors();
        two.thread(() -> two.probe.say("goes on")).joined();
        System.out.println("two:" + two.said());
    }

    /** An app has the stream that all print to. */
    static void lockedStream() throws Exception {
        Run a = run("LocksErr").start().ready(1);
        Run b = run("Uncaught");
        b.probe.thing = "no handler";
        b.start();
        Hooks.next("System.err is locked", b);
        a.probe.go = true;
        a.joined();
        b.joined();
        Hooks.printErrors();
    }

    /** Threads that the stop hasn't marked, and one that its own hook marks. */
    static void endedRuns() throws Exception {
        Field ended = CleanupDomain.class.getDeclaredField("ended");
        ended.setAccessible(true);
        for (String how : new String[] {"throws", "exits"}) {
            Run a = run("InEndedRun");
            a.probe.thing = how;
            a.start().ready(1);
            ended.setBoolean(a.domain, true);
            a.probe.go = true;
            a.report();
            Hooks.none(how + " after the end");
            Hooks.printErrors();
        }

        Run a = run("Uncaught");
        a.probe.thing = "no handler";
        Hooks.nextStops(a.group, true);
        a.start();
        Hooks.next("its hook ends the run", a);
        a.report();
        System.out.println("nothing keeps what it waited for: " + await(10, () -> {
            Runtime.getRuntime().gc();
            return Hooks.channel.get() == null;
        }));
        Hooks.printErrors();
    }

    static void perRun() throws Exception {
        List<Run> runs = new ArrayList<>();
        for (int i = 0; i < 2; i++) {
            Run a = run("Own");
            a.probe.count = i;
            a.probe.thing = File.createTempFile("own", null);
            runs.add(a.start().ready(1));
        }
        System.out.println("the VM's handler: " + (Thread.getDefaultUncaughtExceptionHandler() == AppEnd.LAST_HANDLER));
        for (Run a : runs)
            a.probe.go = true;
        for (Run a : runs) {
            a.joined();
            System.out.println("own handler " + a.probe.count + ":" + a.said());
        }
        for (Run a : runs) {
            for (int i = 0; i < 2; i++)
                a.thread(Runtime.getRuntime()::runShutdownHooks).joined();
            System.out.println("hooks run " + a.probe.count + ":" + a.said());
            for (Run other : runs)
                System.out.println("  file " + other.probe.count + ": " + ((File) other.probe.thing).exists());
            a.thread(() -> Runtime.getRuntime().addShutdownHook(new Thread())).joined();
            System.out.println("one more:" + a.said());
        }
    }

    static void child(String name) throws Exception {
        Runtime.getRuntime().addShutdownHook(new Thread(() -> System.out.println("the VM's hook")));
        switch (name) {
            case "fullHeap":
                Hooks.set(true, true, true);
                Hooks.keepErrors(); // which may get lines or not
                run("FullHeap").start().joined();
                two.thread(() -> System.out.println("two goes on")).joined();
                Runtime.getRuntime().exitVm(5);
                break;
            case "noHookFailure":
                new Thread(() -> {
                    throw new IllegalStateException("of no app");
                }, "service").start();
                break;
            case "onlyFailedHook":
                Hooks.set(false, true, true);
                System.exit(6);
                break;
            case "exitVm":
                Hooks.set(true, true, true);
                two.thread(() -> Runtime.getRuntime().exitVm(7));
                break;
        }
        Thread.sleep(20_000);
        System.out.println("STILL THERE");
        Runtime.getRuntime().haltVm(98);
    }
}
