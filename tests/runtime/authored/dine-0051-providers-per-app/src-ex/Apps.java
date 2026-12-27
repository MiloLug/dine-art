// SPDX-License-Identifier: MIT
import java.security.Provider;
import java.security.Signature;

public class Apps {
    /** Each run's loader has a class of this name and of the names it registers. */
    public static class Own extends Provider {
        public static volatile boolean signs;

        public Own(boolean signs) {
            super("own", 1, "of an app");
            Own.signs = signs;
            put("Signature.MINE", Signs.class.getName());
            put("Cipher.MINE", "Main$Sees");
            put("SecureRandom.MINE", "Main$Random");
            put("Alg.Alias.MessageDigest.1.2.3.4", "MINE");
        }
    }

    /** An engine in one app, and in the other a class that can't be made. */
    public static class Signs extends Main.Signs {
        public Signs() {
            if (!Own.signs)
                throw new IllegalStateException("not in this app");
        }
    }
}
