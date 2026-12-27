// SPDX-License-Identifier: MIT
import java.io.ByteArrayInputStream;
import java.io.File;
import java.lang.reflect.Field;
import java.util.logging.FileHandler;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogManager;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import sun.util.logging.PlatformLogger;

public class Apps {
    static class Says extends Handler {
        private final Probe probe;
        private final String of;

        Says(Probe probe, String of) {
            this.probe = probe;
            this.of = of;
        }

        @Override public void publish(LogRecord record) {
            probe.say(of + " got " + record.getLoggerName() + ": " + record.getMessage());
        }

        @Override public void flush() {}

        @Override public void close() {
            probe.say(of + " closed");
        }
    }

    static class Loud extends Level {
        Loud() {
            super("LOUD", 12345);
        }
    }

    static class Logs implements Probe.App {
        static boolean started; // of each loader
        static Logger x; // the manager holds it weakly

        @Override public void run(Probe probe) {
            String of = (String) probe.thing;
            if (!started) {
                started = true;
                LogManager.getLogManager().reset(); // the console handler
                Logger.getLogger("").addHandler(new Says(probe, of));
                x = Logger.getLogger("x");
                if (of.equals("a")) {
                    new Loud();
                    x.setLevel(Level.FINE);
                }
            }
            x.info("info of " + of);
            x.fine("fine of " + of);
            Logger.getGlobal().info("global of " + of);
            SharedLogs.LOG.info("shared for " + of);
            PlatformLogger.getLogger("java.util.prefs").warning("prefs of " + of);
        }
    }

    static volatile Probe configured;

    /** The class that java.util.logging.manager names. */
    public static class Manager extends LogManager {
        public Manager() {
            configured.say("no manager while it is made: " + (LogManager.getLogManager() == null));
        }
    }

    /** The class that java.util.logging.config.class names. */
    public static class Config {
        public Config() throws Exception {
            String text = "handlers=Apps$Own\n.level=WARNING\nx.level=FINER\n";
            LogManager.getLogManager().readConfiguration(new ByteArrayInputStream(text.getBytes()));
        }
    }

    public static class Own extends Says {
        public Own() {
            super(configured, "the configured handler");
        }
    }

    static class Configured implements Probe.App {
        @Override public void run(Probe probe) {
            configured = probe;
            System.setProperty("java.util.logging.manager", "Apps$Manager");
            System.setProperty("java.util.logging.config.class", "Apps$Config");
            Logger x = Logger.getLogger("x"), y = Logger.getLogger("y");
            probe.say(LogManager.getLogManager().getClass().getName() + ", x " + x.getLevel());
            x.finer("finer");
            y.info("NOT TO BE SEEN");
            y.warning("a warning");
            Logger.getGlobal().severe("severe");
        }
    }

    static class WritesFile implements Probe.App {
        static Handler handler;

        @Override public void run(Probe probe) throws Exception {
            Logger root = Logger.getLogger("");
            for (Handler old : root.getHandlers())
                root.removeHandler(old);
            handler = new FileHandler(new File((File) probe.thing, "log%u").getPath());
            root.addHandler(handler);
            root.info("a line");
            Field lock = FileHandler.class.getDeclaredField("lockFileName");
            lock.setAccessible(true);
            probe.say(new File((String) lock.get(handler)).getName());
        }
    }
}
