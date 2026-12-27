/*
 * Copyright (c) 2005, 2010, Oracle and/or its affiliates. All rights reserved.
 * DO NOT ALTER OR REMOVE COPYRIGHT NOTICES OR THIS FILE HEADER.
 *
 * This code is free software; you can redistribute it and/or modify it
 * under the terms of the GNU General Public License version 2 only, as
 * published by the Free Software Foundation.  Oracle designates this
 * particular file as subject to the "Classpath" exception as provided
 * by Oracle in the LICENSE file that accompanied this code.
 *
 * This code is distributed in the hope that it will be useful, but WITHOUT
 * ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or
 * FITNESS FOR A PARTICULAR PURPOSE.  See the GNU General Public License
 * version 2 for more details (a copy is included in the LICENSE file that
 * accompanied this code).
 *
 * You should have received a copy of the GNU General Public License version
 * 2 along with this work; if not, write to the Free Software Foundation,
 * Inc., 51 Franklin St, Fifth Floor, Boston, MA 02110-1301 USA.
 *
 * Please contact Oracle, 500 Oracle Parkway, Redwood Shores, CA 94065 USA
 * or visit www.oracle.com if you need additional information or have any
 * questions.
 */
package java.io;

import java.lang.ref.CleanupDomain;
import java.lang.ref.PerApp;
import java.util.*;
import java.io.File;

/**
 * This class holds a set of filenames to be deleted on VM exit through a shutdown hook.
 * A set is used both to prevent double-insertion of the same file as well as offer
 * quick removal.
 */

// Android-changed: one per run of an app with -Xone-process, which its own exit runs.
class DeleteOnExitHook {
    private static final PerApp<DeleteOnExitHook> HOOK = new PerApp<DeleteOnExitHook>() {
        @Override protected DeleteOnExitHook make() {
            return new DeleteOnExitHook();
        }

        @Override protected void close(DeleteOnExitHook hook) {}
    };

    private LinkedHashSet<String> files; // guarded by this
    private boolean ran;

    private DeleteOnExitHook() {}

    static void add(String file) {
        // as Runtime.addShutdownHook picks the list
        boolean ofRun = AppEnd.handlesExits() && CleanupDomain.current() != null;
        (ofRun ? HOOK.get() : HOOK.getForVm()).addFile(file, ofRun);
    }

    private synchronized void addFile(String file, boolean ofRun) {
        if (ran) {
            // DeleteOnExitHook is running. Too late to add a file
            throw new IllegalStateException("Shutdown in progress");
        }

        if (files == null) {
            // BEGIN Android-changed: Use Runtime.addShutdownHook() rather than SharedSecrets.
            Runnable hook = new Runnable() {
                public void run() {
                    runHooks();
                }
            };
            // The VM's outlives the run that asks first, so its thread is of no app.
            Runtime.getRuntime().addShutdownHook(
                    ofRun ? new Thread(hook) : new Thread(hook, "DeleteOnExitHook", 0));
            // END Android-changed: Use Runtime.addShutdownHook() rather than SharedSecrets.
            files = new LinkedHashSet<>();
        }
        files.add(file);
    }

    private void runHooks() {
        LinkedHashSet<String> theFiles;

        synchronized (this) {
            theFiles = files;
            files = null;
            ran = true;
        }

        ArrayList<String> toBeDeleted = new ArrayList<>(theFiles);

        // reverse the list to maintain previous jdk deletion order.
        // Last in first deleted.
        Collections.reverse(toBeDeleted);
        for (String filename : toBeDeleted) {
            (new File(filename)).delete();
        }
    }
}
