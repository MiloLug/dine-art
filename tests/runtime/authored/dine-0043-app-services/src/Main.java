// SPDX-License-Identifier: MIT
import java.io.File;
import java.lang.ref.CleanupDomain;
import java.sql.Driver;
import java.sql.DriverManager;
import java.util.Enumeration;

public class Main extends Embedder {
    public static void main(String[] args) throws Exception {
        begin("appservices", app -> {});
        Hooks.set(true, false, false);
        drivers();
        slowDriver();
        hangingWriter();
        factories();
        events();
        files();
        end();
    }

    /** With its own loader, as ATL sets it. */
    static Run app(String name, Object thing) {
        Run run = new Run(name);
        run.domain.classLoader = run.loader;
        run.probe.thing = thing;
        return run;
    }

    static void drivers() throws Exception {
        Run a = app("Drivers", "a").start().joined();
        Run b = app("Drivers", "b").start().joined();
        System.out.println("a:" + a.said());
        System.out.println("b:" + b.said());
        a.start().joined();
        System.out.println("a again:" + a.said());
        Enumeration<Driver> ofVm = DriverManager.getDrivers();
        System.out.println("the VM: " + ofVm.hasMoreElements() + ", " + DriverManager.getLoginTimeout() + ", "
                + DriverManager.getLogWriter());
    }

    /** One thread is in a driver's initializer, which registers it, while the other loads the drivers. */
    static void slowDriver() throws Exception {
        Run a = app("SlowDriver", null).start().joined();
        System.out.println("a driver that is slow:" + a.said());
    }

    static void hangingWriter() throws Exception {
        Run a = app("HangingWriter", null).start().ready(1);
        Run b = app("Drivers", "b").start().joined();
        System.out.println("beside a log writer that hangs:" + b.said());
        a.finish();
    }

    static void factories() throws Exception {
        Run a = app("Prefs", "a").start().joined();
        Run b = app("Prefs", "b").start().joined();
        System.out.println("preferences of a:" + a.said() + ", of b:" + b.said());
        Run c = app("Prefs", "by property").start().joined();
        System.out.println("by property:" + c.said());
    }

    /** The second app gets its events after the first one, which started its thread first, has ended. */
    static void events() throws Exception {
        for (String name : new String[] {"a", "b"}) {
            Run run = app("Events", name).start().joined();
            await(30, () -> run.probe.count == 2);
            System.out.println("events of " + name + ":" + run.said());
            run.finish();
        }
    }

    /** Java's own preferences: no loader, so no service. */
    static void files() throws Exception {
        File dir = File.createTempFile("prefs", null);
        dir.delete();
        Run a = new Run("Files"), b = new Run("Files");
        a.probe.thing = new File(dir, "a").getPath();
        b.probe.thing = new File(dir, "b").getPath();
        a.start().joined();
        b.start().joined();
        System.out.println("before the exit: " + written(dir, "a") + ", " + written(dir, "b"));
        exit("a's exit", a, 3);
        System.out.println("after it: " + written(dir, "a") + ", " + written(dir, "b"));
        b.start().joined();
        System.out.println("b goes on:" + b.said());
        exit("b's exit", b, 4);
        System.out.println("after it: " + written(dir, "a") + ", " + written(dir, "b"));
        Run next = new Run("Files");
        next.probe.thing = a.probe.thing;
        next.start().joined();
        System.out.println("a's next run:" + next.said());
        delete(dir);
    }

    /** What ATL does for System.exit: the hooks run on a thread of the app. */
    static void exit(String what, Run run, int status) throws Exception {
        run.thread(() -> {
            Thread.currentThread().setName("exits");
            System.exit(status);
        }).joined();
        Hooks.next(what, run);
        run.thread(Runtime.getRuntime()::runShutdownHooks).joined();
    }

    static boolean written(File dir, String name) {
        return new File(dir, name + "/.java/.userPrefs/node/prefs.xml").exists();
    }

    static void delete(File file) {
        File[] files = file.listFiles();
        if (files != null)
            for (File inside : files)
                delete(inside);
        file.delete();
    }
}
