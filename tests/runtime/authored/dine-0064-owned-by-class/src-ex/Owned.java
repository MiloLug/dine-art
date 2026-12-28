// SPDX-License-Identifier: MIT
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.util.concurrent.ForkJoinTask;
import java.util.function.Supplier;

public class Owned implements Supplier<String> {
    public enum Kind { KEPT }

    @Retention(RetentionPolicy.RUNTIME)
    public @interface Marked {
        Kind value();
    }

    public static class Failed extends RuntimeException {}

    /** What shared code may keep something about. */
    @Marked(Kind.KEPT)
    @Override public String get() {
        ForkJoinTask<?> task = ForkJoinTask.adapt((Runnable) () -> {
            throw new Failed();
        });
        task.quietlyInvoke();
        if (!(task.getException() instanceof Failed))
            return "no failure";
        try {
            Marked marked = Owned.class.getMethod("get").getAnnotation(Marked.class);
            return marked.value() == Kind.valueOf("KEPT") ? Owned.class.getGenericInterfaces()[0].toString() : "another";
        } catch (NoSuchMethodException e) {
            return e.toString();
        }
    }
}
