// SPDX-License-Identifier: MIT
import java.io.PrintWriter;
import java.io.Writer;
import java.sql.Connection;
import java.sql.Driver;
import java.sql.DriverManager;
import java.sql.DriverPropertyInfo;
import java.sql.SQLException;
import java.util.Collections;
import java.util.Map;
import java.util.Properties;
import java.util.TreeMap;
import java.util.logging.LogManager;
import java.util.logging.Logger;
import java.util.prefs.AbstractPreferences;
import java.util.prefs.Preferences;
import java.util.prefs.PreferencesFactory;

public class Apps {
    static volatile String of = "nobody"; // of each loader

    static class Accepts implements Driver {
        @Override public Connection connect(String url, Properties info) throws SQLException {
            throw new SQLException("no connection for " + of);
        }

        @Override public boolean acceptsURL(String url) {
            return url.equals("test:" + getClass().getSimpleName());
        }

        @Override public DriverPropertyInfo[] getPropertyInfo(String url, Properties info) {
            return new DriverPropertyInfo[0];
        }

        @Override public int getMajorVersion() {
            return 1;
        }

        @Override public int getMinorVersion() {
            return 0;
        }

        @Override public boolean jdbcCompliant() {
            return false;
        }

        public Logger getParentLogger() {
            return null;
        }
    }

    static void register(Driver driver) {
        try {
            DriverManager.registerDriver(driver);
        } catch (SQLException e) {
            throw new AssertionError(e);
        }
    }

    public static class Found extends Accepts {
        static {
            register(new Found());
        }
    }

    public static class ByProperty extends Accepts {
        static {
            register(new ByProperty());
        }
    }

    static class Drivers implements Probe.App {
        @Override public void run(Probe probe) throws Exception {
            if (of.equals("nobody")) {
                of = (String) probe.thing;
                System.setProperty("jdbc.drivers", "Apps$ByProperty");
                DriverManager.setLoginTimeout(of.charAt(0));
                DriverManager.setLogWriter(new PrintWriter(new Writer() {
                    @Override public void write(char[] text, int from, int count) {
                        if (new String(text, from, count).startsWith("getDriver returning"))
                            probe.say(of + "'s log");
                    }

                    @Override public void flush() {}
                    @Override public void close() {}
                }));
            }
            int all = 0;
            for (Driver driver : Collections.list(DriverManager.getDrivers()))
                if (driver.getClass().getClassLoader() == Apps.class.getClassLoader())
                    all++;
                else
                    probe.say("ANOTHER'S " + driver);
            probe.say(all + " drivers");
            for (Class<?> driver : new Class<?>[] {Found.class, ByProperty.class})
                if (DriverManager.getDriver("test:" + driver.getSimpleName()).getClass() == driver)
                    probe.say(driver.getSimpleName());
            try {
                DriverManager.getConnection("test:any");
            } catch (SQLException e) {
                probe.say(e.getMessage());
            }
            probe.say("timeout " + (char) DriverManager.getLoginTimeout());
        }
    }

    static volatile Thread loads;

    public static class Slow extends Accepts {
        static {
            // the other thread now waits for this initializer
            while (loads != null && loads.getState() != Thread.State.WAITING)
                Thread.yield();
            register(new Slow());
        }
    }

    static class SlowDriver implements Probe.App {
        @Override public void run(Probe probe) throws Exception {
            Thread thread = new Thread(() -> {
                Collections.list(DriverManager.getDrivers());
                probe.say("loaded");
            });
            thread.setDaemon(true);
            loads = thread;
            Thread initializes = new Thread(() -> {
                try {
                    Class.forName("Apps$Slow");
                } catch (ClassNotFoundException e) {
                    probe.say("threw " + e);
                }
            });
            initializes.setDaemon(true);
            initializes.start();
            while (initializes.getState() == Thread.State.NEW || !inInitializer(initializes))
                Thread.yield();
            thread.start();
            thread.join(20_000);
            if (thread.isAlive())
                probe.say("DEADLOCK");
        }

        static boolean inInitializer(Thread thread) {
            for (StackTraceElement frame : thread.getStackTrace())
                if (frame.getMethodName().equals("<clinit>"))
                    return true;
            return false;
        }
    }

    static class HangingWriter implements Probe.App {
        @Override public void run(Probe probe) {
            DriverManager.setLogWriter(new PrintWriter(new Writer() {
                @Override public void write(char[] text, int from, int count) {
                    probe.ready.incrementAndGet();
                    while (true)
                        of = "the one that hangs";
                }

                @Override public void flush() {}
                @Override public void close() {}
            }));
            DriverManager.println("hangs");
        }
    }

    /** Preferences in memory. */
    static class Memory extends AbstractPreferences {
        private final Map<String, String> values = new TreeMap<>();

        Memory(Memory parent, String name) {
            super(parent, name);
        }

        @Override protected void putSpi(String key, String value) {
            values.put(key, value);
        }

        @Override protected String getSpi(String key) {
            return values.get(key);
        }

        @Override protected void removeSpi(String key) {
            values.remove(key);
        }

        @Override protected void removeNodeSpi() {}

        @Override protected String[] keysSpi() {
            return values.keySet().toArray(new String[0]);
        }

        @Override protected String[] childrenNamesSpi() {
            return new String[0];
        }

        @Override protected AbstractPreferences childSpi(String name) {
            return new Memory(this, name);
        }

        @Override protected void syncSpi() {}
        @Override protected void flushSpi() {}
    }

    public static class Factory implements PreferencesFactory {
        final Memory root = new Memory(null, "");

        @Override public Preferences userRoot() {
            return root;
        }

        @Override public Preferences systemRoot() {
            return root;
        }
    }

    public static class Other extends Factory {
        public Other() {
            root.put("made by", "the other factory");
        }
    }

    static class Prefs implements Probe.App {
        @Override public void run(Probe probe) {
            if (probe.thing.equals("by property"))
                System.setProperty("java.util.prefs.PreferencesFactory", "Apps$Other");
            Preferences root = Preferences.userRoot();
            probe.say(root.getClass() == Memory.class ? "its own" : "NOT ITS OWN: " + root.getClass());
            probe.say(root.get("made by", "nothing there"));
            root.put("made by", (String) probe.thing);
        }
    }

    static class Events implements Probe.App {
        @Override public void run(Probe probe) {
            Preferences node = Preferences.userRoot().node("node");
            node.addPreferenceChangeListener(change -> {
                probe.say(change.getKey() + "=" + change.getNewValue());
                probe.count++;
            });
            node.put("one", (String) probe.thing);
            node.put("two", (String) probe.thing);
        }
    }

    static class Files implements Probe.App {
        @Override public void run(Probe probe) {
            LogManager.getLogManager().reset(); // it logs the directory it makes to the console
            System.setProperty("java.util.prefs.userRoot", (String) probe.thing);
            Preferences node = Preferences.userRoot().node("node");
            String name = ((String) probe.thing).replaceFirst(".*/", "");
            probe.say(node.get("key", "nothing") + " there");
            node.put("key", "of " + name);
        }
    }
}
