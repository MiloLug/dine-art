// SPDX-License-Identifier: MIT
/** Implemented by the classes that the test loads in a loader of their own. */
public interface Plugin {
    String run();

    default String twice() {
        return run() + run();
    }
}
