// SPDX-License-Identifier: MIT
package sun.security.util;

import java.lang.ref.PerApp;
import java.security.AlgorithmConstraints;
import java.security.AlgorithmParameters;
import java.security.CryptoPrimitive;
import java.security.Key;
import java.util.Set;

/**
 * What the verification of a signed jar permits: jdk.jar.disabledAlgorithms as the platform defines it
 * and as the run of the app has it. An app also runs the check of a package that it installs, so its
 * own property can only refuse more.
 */
public final class JarConstraints implements AlgorithmConstraints {
    public static final JarConstraints INSTANCE = new JarConstraints();

    private static final AlgorithmConstraints PLATFORM = DisabledAlgorithmConstraints.ofPlatform(
            DisabledAlgorithmConstraints.PROPERTY_JAR_DISABLED_ALGS);

    private static final PerApp<AlgorithmConstraints> OF_APP = new PerApp<AlgorithmConstraints>() {
        @Override protected AlgorithmConstraints make() {
            return new DisabledAlgorithmConstraints(
                    DisabledAlgorithmConstraints.PROPERTY_JAR_DISABLED_ALGS);
        }
        @Override protected void close(AlgorithmConstraints constraints) {}
    };

    private JarConstraints() {}

    @Override
    public boolean permits(Set<CryptoPrimitive> primitives, String algorithm,
            AlgorithmParameters parameters) {
        return PLATFORM.permits(primitives, algorithm, parameters)
                && OF_APP.get().permits(primitives, algorithm, parameters);
    }

    @Override
    public boolean permits(Set<CryptoPrimitive> primitives, Key key) {
        return PLATFORM.permits(primitives, key) && OF_APP.get().permits(primitives, key);
    }

    @Override
    public boolean permits(Set<CryptoPrimitive> primitives, String algorithm, Key key,
            AlgorithmParameters parameters) {
        return PLATFORM.permits(primitives, algorithm, key, parameters)
                && OF_APP.get().permits(primitives, algorithm, key, parameters);
    }
}
