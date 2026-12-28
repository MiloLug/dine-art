// SPDX-License-Identifier: MIT
import java.util.function.Consumer;
import java.util.function.Supplier;

/** Its finalizer hands it to back. */
public class Returns implements Supplier<String> {
    private final Consumer<Object> back;

    public Returns(Consumer<Object> back) {
        this.back = back;
    }

    @Override protected void finalize() {
        back.accept(this);
    }

    /** By name: the verifier would load the class of a call with this one. */
    @Override public String get() {
        try {
            return (String) Class.forName("Late").getDeclaredMethod("name").invoke(null);
        } catch (ReflectiveOperationException e) {
            return e.toString();
        }
    }
}
