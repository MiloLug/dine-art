// SPDX-License-Identifier: MIT
/** Shared classes, one for each row, whose initializers use a known amount of stack. */
public class Shared {
    /** Uses about that many bytes of the stack. */
    static int uses(int bytes) {
        return down(Main.left() - bytes);
    }

    private static int down(int left) {
        return Main.left() > left ? down(left) : 1;
    }

    static class Plain { static int value = uses(60_000); }

    static class Super { static int value = uses(30_000); }
    interface Default {
        int VALUE = uses(30_000);
        default void method() {}
    }
    static class Nested extends Super implements Default { static int value = uses(60_000); }

    static class FromNative { static int value = uses(60_000); }
    static class DeepNative { static int value = uses(110_000); }
    static class OnSmall { static int value = uses(10_000); }
    static class WhileStopping { static int value = uses(60_000); }
    static class AfterThrow { static int value = uses(60_000); }

    static class Throws {
        static int value = fails();

        private static int fails() {
            uses(60_000);
            throw new IllegalStateException("on purpose");
        }
    }

    static final Probe slow = new Probe();
    static class Slow {
        static int value;
        static {
            slow.untilGo();
            value = uses(60_000);
        }
    }
}
