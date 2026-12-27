// SPDX-License-Identifier: MIT
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.PrintStream;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogManager;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import java.util.logging.StreamHandler;
import sun.util.logging.PlatformLogger;

public class Main extends Embedder {
    public static void main(String[] args) throws Exception {
        begin("applogging", app -> {});
        Hooks.set(true, false, false);
        console();
        LogManager.getLogManager().reset(); // the console handler
        Probe ofVm = new Probe();
        Logger.getLogger("").addHandler(new Says(ofVm));
        Level.parse("-3"); // the VM's

        Run a = app("a"), b = app("b");
        for (Run run : new Run[] {a, b, a})
            run.start().joined();
        System.out.println("a:" + a.said());
        System.out.println("b:" + b.said());
        SharedLogs.LOG.info("from shared code");
        PlatformLogger.getLogger("java.util.prefs").warning("prefs of the VM");
        System.out.println("the VM: " + ofVm.said());
        System.out.println("global: " + (Logger.getGlobal() == Logger.global) + ", " + differ(a, b, Logger.global));

        System.out.println("levels: a " + level(a, "LOUD") + ", b " + level(b, "LOUD") + ", the VM " + level(null, "LOUD"));
        System.out.println(" a number: a " + level(a, "7") + ", its own " + (parse(a, "7") == parse(a, "7"))
                + ", not b's " + (parse(a, "7") != parse(b, "7")) + ", the VM's " + (parse(a, "-3") == parse(null, "-3")));
        System.out.println(" INFO is the same: " + (parse(a, "INFO") == Level.INFO && parse(b, "INFO") == Level.INFO));

        Run c = new Run("Configured");
        c.domain.classLoader = c.loader;
        c.start().joined();
        System.out.println("configured:" + c.said());

        ofVm.said();
        exit("a's exit", a, 1);
        System.out.println("a:" + a.said());
        b.thread(() -> Logger.getLogger("later").info("b goes on")).joined();
        System.out.println("b:" + b.said());
        System.out.println("the VM: " + ofVm.said());

        files();
        letGo();
        end();
    }

    /** An ended run's levels, handlers and manager. */
    static void letGo() throws Exception {
        List<WeakReference<?>> left = ended();
        await(30, () -> {
            Runtime.getRuntime().gc();
            Thread.sleep(20);
            left.removeIf(value -> value.get() == null);
            return left.isEmpty();
        });
        System.out.println("an ended run is let go: " + left.isEmpty());
    }

    /** The first to ask for the handlers of shared code's loggers is an app with a stream of its own. */
    static void console() throws Exception {
        Run first = new Run("first");
        Handler[][] found = new Handler[1][];
        first.thread(() -> {
            System.setErr(new PrintStream(new ByteArrayOutputStream()));
            found[0] = SharedLogs.LOG.getParent().getHandlers();
        }).joined();
        Field output = StreamHandler.class.getDeclaredField("output");
        output.setAccessible(true);
        System.out.println("shared code logs to the VM's " + found[0].length + ": " + (output.get(found[0][0]) == System.err));
    }

    static List<WeakReference<?>> ended() throws Exception {
        List<WeakReference<?>> refs = new ArrayList<>();
        Run a = app("a").start().joined();
        a.thread(() -> {
            Handler handler = Logger.getLogger("").getHandlers()[0];
            handler.setLevel(Level.parse("LOUD"));
            for (Object of : new Object[] {handler, handler.getLevel(), LogManager.getLogManager(), a.loader, a.domain})
                refs.add(new WeakReference<>(of));
        }).joined();
        a.finish();
        return refs;
    }

    static Run app(String of) {
        Run run = new Run("Logs");
        run.domain.classLoader = run.loader;
        run.probe.thing = of;
        return run;
    }

    static class Says extends Handler {
        private final Probe probe;

        Says(Probe probe) {
            this.probe = probe;
        }

        @Override public void publish(LogRecord record) {
            probe.say(record.getLoggerName() + ": " + record.getMessage());
        }

        @Override public void flush() {}

        @Override public void close() {
            probe.say("closed");
        }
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

    static Object on(Run run, java.util.concurrent.Callable<Object> get) throws Exception {
        Object[] got = new Object[1];
        if (run == null)
            return get.call();
        run.thread(() -> got[0] = get.call()).joined();
        return got[0];
    }

    static boolean differ(Run a, Run b, Logger ofVm) throws Exception {
        Object ofA = on(a, Logger::getGlobal), ofB = on(b, Logger::getGlobal);
        return ofA != ofB && ofA != ofVm && ofB != ofVm && ofA == on(a, () -> LogManager.getLogManager().getLogger("global"));
    }

    static Object parse(Run run, String name) throws Exception {
        return on(run, () -> {
            try {
                return Level.parse(name);
            } catch (IllegalArgumentException e) {
                return null;
            }
        });
    }

    static String level(Run run, String name) throws Exception {
        Object level = parse(run, name);
        return level == null ? "unknown" : level + "=" + ((Level) level).intValue();
    }

    static void files() throws Exception {
        File dir = File.createTempFile("logs", null);
        dir.delete();
        dir.mkdir();
        String[] ends = {"exits", "is stopped", "after that"};
        for (String how : ends) {
            Run a = file("a", dir), beside = file("b", dir);
            System.out.println("a log file, the app " + how + ":" + a.said() + ", another app's" + beside.said());
            System.out.println("  " + files(dir));
            if (how.equals("exits"))
                for (Run run : new Run[] {a, beside})
                    exit("  its exit", run, 0);
            a.finish();
            beside.finish();
            System.out.println("  then " + files(dir));
        }
        for (File file : dir.listFiles())
            file.delete();
        dir.delete();
    }

    static Run file(String name, File dir) throws Exception {
        Run run = new Run("WritesFile");
        run.probe.thing = dir;
        return run.start().joined();
    }

    static String files(File dir) {
        String[] names = dir.list();
        Arrays.sort(names);
        return Arrays.toString(names);
    }
}
