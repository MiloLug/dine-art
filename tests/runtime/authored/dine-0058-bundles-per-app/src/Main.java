// SPDX-License-Identifier: MIT
import java.lang.ref.PerApp;
import java.lang.reflect.Field;
import java.util.ListResourceBundle;
import java.util.Locale;
import java.util.Map;
import java.util.MissingResourceException;
import java.util.ResourceBundle;

public class Main extends TwoRuns {
    static final ClassLoader SYSTEM = ClassLoader.getSystemClassLoader();

    static class Own extends ListResourceBundle {
        final String text;

        Own(String text) {
            this.text = text;
        }

        @Override protected Object[][] getContents() {
            return new Object[][] {{"SEVERE", text}};
        }
    }

    static class Makes extends ResourceBundle.Control {
        final String text;

        Makes(String text) {
            this.text = text;
        }

        @Override public ResourceBundle newBundle(String name, Locale locale, String format, ClassLoader loader, boolean reload) {
            return new Own(text);
        }
    }

    static final String PLATFORMS = "sun.util.logging.resources.logging";

    static ResourceBundle own(String name, String text) {
        return ResourceBundle.getBundle(name, Locale.GERMAN, SYSTEM, new Makes(text));
    }

    static String get(String name) {
        try {
            return ResourceBundle.getBundle(name, Locale.GERMAN, SYSTEM).getString("SEVERE");
        } catch (MissingResourceException e) {
            return "none";
        }
    }

    /** The calling run's cache. */
    static Map<?, ?> cache() throws Exception {
        Class<?> type = Class.forName("java.util.ResourceBundle$Cache");
        Field ofApp = type.getDeclaredField("OF_APP"), bundles = type.getDeclaredField("bundles");
        ofApp.setAccessible(true);
        bundles.setAccessible(true);
        return (Map<?, ?>) bundles.get(((PerApp<?>) ofApp.get(null)).get());
    }

    // Not by a weak reference: Runtime.gc() clears soft references here, and those of the cache are soft.
    static void letGo() throws Exception {
        Run run = new Run("c");
        Map<?, ?> cache = on(run, () -> {
            own("held", "by c");
            return cache();
        });
        String before = cache.isEmpty() ? "EMPTY" : "has its bundle";
        run.finish();
        System.out.println("a run's cache " + before + ", after the run " + (cache.isEmpty() ? "nothing" : cache));
    }

    public static void main(String[] args) throws Exception {
        begin("bundles", app -> {});
        twoNew();
        call(a, () -> own(PLATFORMS, "by a"));
        System.out.println("a made a bundle of a platform's name: " + found(() -> get(PLATFORMS))
                + ", a new run " + on(new Run("c"), () -> get(PLATFORMS)));

        call(a, () -> own("shared", "by a"));
        call(b, () -> own("shared", "by b"));
        call(null, () -> own("shared", "by the VM"));
        System.out.println("each made one of the same name: " + found(() -> get("shared"))
                + ", a new run " + on(new Run("c"), () -> get("shared")));
        call(b, () -> ResourceBundle.clearCache(SYSTEM));
        System.out.println("b cleared its cache: " + found(() -> get("shared")));

        letGo();
        end();
    }
}
