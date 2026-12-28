// SPDX-License-Identifier: MIT
import java.lang.ref.CleanupDomain;
import java.lang.ref.PerApp;
import java.lang.reflect.Field;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;

public class Main {
    static final String[][] SERVICES = {
        {"java.util.concurrent.ForkJoinPool", "COMMON"},
        {"java.util.concurrent.CompletableFuture$Delayer", "DELAYER"},
        {"sun.nio.ch.SimpleAsynchronousFileChannelImpl", "DEFAULT_EXECUTOR"},
        {"sun.nio.ch.LinuxAsynchronousChannelProvider", "DEFAULT_PORT"},
        {"com.android.okhttp.okio.AsyncTimeout", "QUEUE"},
        {"com.android.okhttp.ConnectionPool", "DEFAULT"},
        {"com.android.okhttp.ConfigAwareConnectionPool", "INSTANCE"},
        {"java.util.ResourceBundle$Cache", "OF_APP"},
    };

    public static void main(String[] args) throws Exception {
        ThreadGroup[] groups = {new ThreadGroup("a"), new ThreadGroup("b"), Thread.currentThread().getThreadGroup()};
        new CleanupDomain(groups[0]);
        new CleanupDomain(groups[1]);
        for (String[] service : SERVICES) {
            Field field = Class.forName(service[0]).getDeclaredField(service[1]);
            field.setAccessible(true);
            PerApp<?> perApp = (PerApp<?>) field.get(null);
            Set<Object> instances = Collections.synchronizedSet(Collections.newSetFromMap(new IdentityHashMap<>()));
            for (ThreadGroup group : groups) {
                Thread thread = new Thread(group, () -> instances.add(perApp.get()));
                thread.start();
                thread.join();
            }
            System.out.println(service[0] + ": " + instances.size());
        }
    }
}
