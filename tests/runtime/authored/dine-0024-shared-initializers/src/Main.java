// SPDX-License-Identifier: MIT
import dalvik.system.PathClassLoader;
import java.io.IOException;
import java.lang.ref.CleanupDomain;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.TreeSet;

public class Main {
    static final String DIR = System.getenv("DEX_LOCATION") + "/";

    static List<String> read(String file) throws IOException {
        return Files.readAllLines(Paths.get(DIR + file));
    }

    static List<String> early() throws ReflectiveOperationException {
        Field names = Class.forName("java.lang.SharedInitializers").getDeclaredField("CLASSES");
        names.setAccessible(true);
        return Arrays.asList((String[]) names.get(null));
    }

    public static void main(String[] args) throws Exception {
        ThreadGroup group = new ThreadGroup("app");
        CleanupDomain domain = new CleanupDomain(group);

        TreeSet<String> unknown = new TreeSet<>(read("candidates.txt"));
        List<String> all = new ArrayList<>(unknown);
        // -Dorder=<n>: another order, since the first class to use shared state hides the others
        Collections.shuffle(all, new Random(Integer.getInteger("order", 0)));
        unknown.removeAll(read("judged.txt"));
        unknown.removeAll(early());
        for (String name : unknown)
            System.out.println("NEW: can the initializer of " + name + " call an app's code? See info.txt");

        ClassLoader loader = new PathClassLoader(DIR + "dine-0024-shared-initializers-ex.jar", Main.class.getClassLoader());
        domain.classLoader = loader; // for the app's LogManager and its configuration
        Runnable app = (Runnable) loader.loadClass("App").getConstructor(String[].class).newInstance((Object) all.toArray(new String[0]));
        Thread thread = new Thread(group, app);
        thread.start();
        thread.join();
        System.out.println(all.size() > 250 ? "initialized" : "the scan found only " + all.size());
    }
}
