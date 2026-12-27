// SPDX-License-Identifier: MIT
package sun.security.provider;

import java.security.Provider;

/** The JDK's name for a provider of the jar verification, which the platform doesn't have. */
public class VerificationProvider extends Provider {
    public VerificationProvider() {
        super("backup", 1, "of an app");
        put("Signature.MINE", "Main$Signs");
    }
}
