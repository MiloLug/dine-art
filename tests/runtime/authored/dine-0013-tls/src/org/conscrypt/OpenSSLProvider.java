// SPDX-License-Identifier: MIT
package org.conscrypt;

/** An app that bundles Conscrypt gets its own classes, not the platform's. */
public class OpenSSLProvider {
    @Override public String toString() {
        return "the app's";
    }
}
