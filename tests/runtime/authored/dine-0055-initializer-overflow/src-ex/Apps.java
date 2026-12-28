// SPDX-License-Identifier: MIT
/** Classes of an app: each run has its own. */
public class Apps {
    public static class Own {
        static int value = down(1000);

        private static int down(int n) {
            return n == 0 ? 1 : down(n - 1);
        }
    }
}
