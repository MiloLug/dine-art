// SPDX-License-Identifier: MIT
import java.io.ObjectStreamClass;
import java.io.Serializable;
import java.lang.annotation.Annotation;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.util.concurrent.RecursiveAction;

/** Caches of the boot jars after a use that ended with a full stack. */
public class Main {
    static class A implements Serializable { }
    static class B implements Serializable { }
    static class C implements Serializable { }
    static class D implements Serializable { }

    // A default that takes Java code to make, so that the stack can be full in the middle of it.
    @Retention(RetentionPolicy.RUNTIME) @interface Name { String value(); }
    @Retention(RetentionPolicy.RUNTIME) @interface One { Name value() default @Name("one"); }
    @Retention(RetentionPolicy.RUNTIME) @interface Two { Name value() default @Name("two"); }
    @Retention(RetentionPolicy.RUNTIME) @interface Three { Name value() default @Name("three"); }
    @Retention(RetentionPolicy.RUNTIME) @interface Four { Name value() default @Name("four"); }

    @One @Two @Three @Four static class Annotated { }

    enum Red { X }
    enum Green { X }
    enum Blue { X }
    enum Grey { X }

    interface Use {
        Object of(Class<?> type) throws Exception;
    }

    static int overflows;

    /** Uses it at every depth from where the stack is full, until a use ends well. */
    static boolean deep(Use use, Class<?> type) {
        boolean done = false;
        try {
            done = deep(use, type);
        } catch (StackOverflowError e) {
            // here is the end of the stack
        }
        if (done)
            return true;
        try {
            use.of(type);
            return true;
        } catch (StackOverflowError e) {
            overflows++;
            return false;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    static void check(String what, Use use, Class<?>... types) throws Exception {
        for (Class<?> type : types)
            deep(use, type);
        System.out.print(what + (overflows > types.length ? ":" : ": ONLY " + overflows + " OVERFLOWS"));
        overflows = 0;
        for (Class<?> type : types)
            System.out.print(" " + use.of(type));
        System.out.println();
    }

    static String value(Class<?> type) throws Exception {
        @SuppressWarnings("unchecked") Class<? extends Annotation> annotation = (Class<? extends Annotation>) type;
        return ((Name) type.getDeclaredMethod("value").invoke(Annotated.class.getAnnotation(annotation))).value();
    }

    static class Fails extends RecursiveAction {
        @Override protected void compute() {
            throw new IllegalStateException();
        }
    }

    static String failure() {
        Fails task = new Fails();
        task.quietlyInvoke();
        return task.getException().getClass().getSimpleName();
    }

    public static void main(String[] args) throws Exception {
        // a shared class whose first use has no stack left stays broken without -Xone-process
        ObjectStreamClass.lookup(Integer.class);
        Main.class.getGenericInterfaces();
        new Fails();
        check("descriptors", type -> ObjectStreamClass.lookup(type).forClass().getSimpleName(), A.class, B.class, C.class, D.class);
        check("annotations", Main::value, One.class, Two.class, Three.class, Four.class);
        check("constants", type -> Enum.valueOf((Class) type, "X").getDeclaringClass().getSimpleName(), Red.class, Green.class, Blue.class, Grey.class);
        check("interfaces", type -> ((Class) type.getGenericInterfaces()[0]).getSimpleName(), A.class, B.class, C.class, D.class);
        check("failures", type -> failure(), A.class, B.class);
    }
}
