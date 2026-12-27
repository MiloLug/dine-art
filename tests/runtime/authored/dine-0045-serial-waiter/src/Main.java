// SPDX-License-Identifier: MIT
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.io.ObjectStreamClass;
import java.io.ObjectStreamField;
import java.io.Serializable;
import java.lang.ref.ReferenceQueue;
import java.lang.ref.SoftReference;
import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CyclicBarrier;

public class Main {
    static class ForLookup implements Serializable {
        private static final long serialVersionUID = 1;
        int i = 1;
    }

    static class ForReflector implements Serializable {
        private static final long serialVersionUID = 1;
        int i = 2;
    }

    static class Failing implements Serializable {
        private static final long serialVersionUID = 1;
        private static final ObjectStreamField[] serialPersistentFields = {
            new ObjectStreamField("i", int.class), new ObjectStreamField("i", int.class),
        };
        int i;
    }

    static class Ends implements Serializable {
        private static final long serialVersionUID = end();

        private static long end() {
            throw new ThreadDeath();
        }
    }

    static class A0 implements Serializable { int i; }
    static class A1 implements Serializable { long i; }
    static class A2 implements Serializable { String i; }
    static class A3 implements Serializable { int i; A2 a; }
    static class A4 extends A3 { int i; }
    static class A5 extends A4 { double d; }
    static class A6 implements Serializable { A5[] all; }
    static class A7 implements Serializable { char c; }

    static final String STREAM = "java.io.ObjectStreamClass$";

    static Object make(String name, Object... args) throws Exception {
        for (Constructor<?> made : Class.forName(STREAM + name).getDeclaredConstructors()) {
            if (made.getParameterCount() == args.length) {
                made.setAccessible(true);
                return made.newInstance(args);
            }
        }
        throw new NoSuchMethodException(name);
    }

    @SuppressWarnings("unchecked")
    static Map<Object, Object> cache(String name) throws Exception {
        java.lang.reflect.Field field = Class.forName(STREAM + "Caches").getDeclaredField(name);
        field.setAccessible(true);
        return (Map<Object, Object>) field.get(null);
    }

    static Object goneThreads; // held here: the cache has it in a SoftReference

    static void putGone(String cache, Object key) throws Exception {
        Thread thread = new Thread(() -> {
            try {
                goneThreads = make("EntryFuture");
            } catch (Exception e) {
                e.printStackTrace(System.out);
            }
        });
        thread.start();
        thread.join();
        System.out.println(cache + " had one: " + (cache(cache).put(key, new SoftReference<>(goneThreads)) != null));
    }

    interface Body {
        void run() throws Exception;
    }

    /** Says where body waits when it doesn't end. */
    static void watched(String what, Body body) throws Exception {
        Thread thread = new Thread(() -> {
            try {
                body.run();
            } catch (Throwable e) {
                System.out.println(what + " threw " + e);
            }
        });
        thread.setDaemon(true);
        thread.start();
        thread.join(20_000);
        if (thread.isAlive()) {
            System.out.println(what + " WAITS");
            for (StackTraceElement frame : thread.getStackTrace())
                System.out.println("  " + frame);
        }
    }

    static Object copy(Object object) throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        new ObjectOutputStream(bytes).writeObject(object);
        return new ObjectInputStream(new ByteArrayInputStream(bytes.toByteArray())).readObject();
    }

    public static void main(String[] args) throws Exception {
        ReferenceQueue<Class<?>> queue = new ReferenceQueue<>();
        putGone("localDescs", make("WeakClassKey", ForLookup.class, queue));
        watched("lookup", () -> {
            System.out.println("lookup: " + ObjectStreamClass.lookup(ForLookup.class).getName() + ", "
                    + (ObjectStreamClass.lookup(ForLookup.class) == ObjectStreamClass.lookup(ForLookup.class))
                    + ", " + ((ForLookup) copy(new ForLookup())).i);
        });

        ObjectStreamField[] fields = ObjectStreamClass.lookup(ForReflector.class).getFields();
        putGone("reflectors", make("FieldReflectorKey", ForReflector.class, fields, queue));
        watched("getReflector", () -> System.out.println("getReflector: " + ((ForReflector) copy(new ForReflector())).i));

        Method check = ObjectStreamClass.class.getDeclaredMethod("checkSerialize");
        check.setAccessible(true);
        for (int i = 0; i < 2; i++) {
            try {
                check.invoke(ObjectStreamClass.lookup(Failing.class));
                System.out.println("NO FAILURE");
            } catch (InvocationTargetException e) {
                System.out.println("a class that fails: " + e.getCause().getMessage());
            }
        }

        // what ends a thread is not the class's failure
        for (int i = 0; i < 2; i++) {
            try {
                ObjectStreamClass.lookup(Ends.class);
                System.out.println("NO FAILURE");
            } catch (ThreadDeath | NoClassDefFoundError e) {
                System.out.println("a lookup whose thread ends: " + e.getClass().getName());
            }
        }

        Class<?>[] classes = {A0.class, A1.class, A2.class, A3.class, A4.class, A5.class, A6.class, A7.class};
        Set<Object> found = Collections.synchronizedSet(Collections.newSetFromMap(new IdentityHashMap<>()));
        CyclicBarrier together = new CyclicBarrier(16);
        Thread[] threads = new Thread[16];
        for (int i = 0; i < threads.length; i++) {
            threads[i] = new Thread(() -> {
                try {
                    for (Class<?> c : classes) {
                        together.await();
                        found.add(ObjectStreamClass.lookup(c));
                    }
                } catch (Exception e) {
                    e.printStackTrace(System.out);
                }
            });
            threads[i].start();
        }
        for (Thread thread : threads)
            thread.join();
        System.out.println("16 threads found " + found.size() + " descriptors of " + classes.length + " classes");
    }
}
