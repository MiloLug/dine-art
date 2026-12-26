// SPDX-License-Identifier: MIT
// Main's own loader defines it a second time, as a package context's loader does with another app's classes.
public class Owned {
    @Override protected void finalize() {
        System.setProperty("owned.finalized", Thread.currentThread().getThreadGroup().getName());
    }
}
