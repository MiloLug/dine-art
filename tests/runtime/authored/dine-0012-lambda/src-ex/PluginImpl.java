// SPDX-License-Identifier: MIT
import java.util.function.Supplier;

public class PluginImpl implements Supplier<Plugin> {
    interface Local {
        String get(int i);

        default String both() {
            return get(1) + get(2);
        }
    }

    @Override
    public Plugin get() {
        String captured = "plugin ";
        Local local = i -> captured + i + ' ';
        // Main's interface, this loader's implementation.
        return () -> local.both() + local.getClass().getClassLoader().equals(PluginImpl.class.getClassLoader()) + ' ';
    }
}
