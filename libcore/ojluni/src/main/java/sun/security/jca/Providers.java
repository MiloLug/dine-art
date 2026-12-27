/*
 * Copyright (C) 2014 The Android Open Source Project
 * Copyright (c) 2003, 2011, Oracle and/or its affiliates. All rights reserved.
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

package sun.security.jca;

import java.lang.ref.CleanupDomain;
import java.lang.ref.PerApp;
import java.security.Provider;
import java.util.Arrays;

/**
 * Collection of methods to get and set provider list. Also includes
 * special code for the provider list during JAR verification.
 *
 * @author  Andreas Sterbenz
 * @since   1.5
 */
public class Providers {

    private static final ThreadLocal<ProviderList> threadLists =
        new InheritableThreadLocal<>();

    // Whether a thread has ever had a list of its own; never cleared. A count could be brought to 0 by
    // calls without a partner, and a jar verification would then go by the app's list.
    private static volatile boolean threadListsUsed;

    // A run's list, or the VM's.
    private static final class Installed {
        volatile ProviderList list; // immutable
    }

    private static final PerApp<Installed> INSTALLED = new PerApp<Installed>() {
        @Override protected Installed make() {
            Installed installed = new Installed();
            // EMPTY: for the VM, whose list the initializer sets
            installed.list = forApps != null ? forApps.copyLazily(false) : ProviderList.EMPTY;
            return installed;
        }
        @Override protected void close(Installed installed) {}
    };

    // Set before the first run starts, then copied by each; handed out to nobody.
    private static volatile ProviderList forApps;

    static {
        // BEGIN Android-added: Initialize all providers and assert that this succeeds.
        // removeInvalid is specified to try initializing all configured providers
        // and removing those that aren't instantiable. This has the side effect
        // of eagerly initializing all providers.
        Installed ofVm = INSTALLED.getForVm();
        ProviderList providerList = ProviderList.fromSecurityProperties();
        ofVm.list = providerList;
        final int numConfiguredProviders = providerList.size();
        providerList = providerList.removeInvalid();
        ofVm.list = providerList;
        if (numConfiguredProviders != providerList.size()) {
            throw new AssertionError("Unable to configure default providers");
        }
        // END Android-added: Initialize all providers and assert that this succeeds.
    }

    /** Keeps the VM's list for the runs of apps; Security.keepForApps calls it. */
    public static void keepForApps() {
        if (CleanupDomain.any())
            throw new IllegalStateException("an app has started");
        forApps = INSTALLED.getForVm().list.copy();
    }

    private Providers() {
        // empty
    }

    // we need special handling to resolve circularities when loading
    // signed JAR files during startup. The code below is part of that.

    // Basically, before we load data from a signed JAR file, we parse
    // the PKCS#7 file and verify the signature. We need a
    // CertificateFactory, Signatures, etc. to do that. We have to make
    // sure that we do not try to load the implementation from the JAR
    // file we are just verifying.
    //
    // To avoid that, we use different provider settings during JAR
    // verification.  However, we do not want those provider settings to
    // interfere with other parts of the system. Therefore, we make them local
    // to the Thread executing the JAR verification code.
    //
    // The code here is used by sun.security.util.SignatureFileVerifier.
    // See there for details.

    // Hardcoded classnames of providers to use for JAR verification.
    private static final String[] jarVerificationProviders = {
        // BEGIN Android-changed: Use Conscrypt and BC, not the sun.security providers.
        /*
        "sun.security.provider.Sun",
        "sun.security.rsa.SunRsaSign",
        // Note: SunEC *is* in a signed JAR file, but it's not signed
        // by EC itself. So it's still safe to be listed here.
        "sun.security.ec.SunEC",
        */
        "com.android.org.conscrypt.OpenSSLProvider",
        "com.android.org.bouncycastle.jce.provider.BouncyCastleProvider",
        "com.android.org.conscrypt.JSSEProvider",
        // END Android-changed: Use Conscrypt and BC, not the sun.security providers.
    };

    // All that a verification needs of BC, as "type.algorithm"; the rest is Conscrypt's. BC's other
    // code goes by objects that an app can reach, its elliptic curves for one.
    private static final String[] BC_FOR_JARS = {
        "AlgorithmParameters.DSA", "KeyFactory.DSA",
        "Signature.SHA1withDSA", "Signature.SHA224WITHDSA", "Signature.SHA256WITHDSA",
    };

    // The providers of startJarVerification, copied for each verification and handed out to nobody: an app that installs a
    // package runs the verification, and must not choose what checks the signature.
    private static final ProviderList FOR_JARS = forJars();

    private static ProviderList forJars() {
        ProviderList list = INSTALLED.getForVm().list.copyOf(jarVerificationProviders);
        Provider bc = list.getProvider(1); // in copyOf's order; a security property can choose the names
        for (Object key : bc.keySet().toArray()) {
            String service = (String) key;
            if (service.startsWith("Alg.Alias.")) {
                int type = "Alg.Alias.".length();
                service = service.substring(type, service.indexOf('.', type) + 1) + bc.get(key);
            }
            if (!Arrays.asList(BC_FOR_JARS).contains(service)) {
                bc.remove(key);
            }
        }
        return list;
    }

    /** New copies of the providers that verify jars. */
    public static Provider[] newJarProviders() {
        return FOR_JARS.copy().toArray();
    }

    /** Whether the calling thread is between startJarVerification and stopJarVerification. */
    public static boolean inJarVerification() {
        ProviderList list = getThreadProviderList();
        return list != null && list.verifiesJars;
    }

    // A Conscrypt provider of the caller's own, for sun.security.util.ManifestEntryVerifier.
    public static Provider getSunProvider() {
        return FOR_JARS.copyLazily(true).getProvider(0);
    }

    /**
     * Start JAR verification. This sets a special provider list for
     * the current thread. You MUST save the return value from this
     * method and you MUST call stopJarVerification() with that object
     * once you are done.
     */
    public static Object startJarVerification() {
        JarVerification verification = new JarVerification(FOR_JARS.copyLazily(true), threadLists.get());
        threadListsUsed = true;
        threadLists.set(verification.list);
        return verification;
    }

    // An app's code can run inside, a class that it has registered for a certificate's extension for
    // one. It can't end the verification, whose object only the starter has, nor change its list:
    // refuseInJarVerification, and the copies are fixed.
    private static final class JarVerification {
        final ProviderList list;
        final ProviderList before; // null: none

        JarVerification(ProviderList list, ProviderList before) {
            this.list = list;
            this.before = before;
        }
    }

    private static void refuseInJarVerification() {
        if (inJarVerification()) {
            throw new IllegalStateException("in a jar verification");
        }
    }

    /**
     * Stop JAR verification. Call once you have completed JAR verification.
     */
    public static void stopJarVerification(Object obj) {
        JarVerification verification = (JarVerification) obj;
        if (verification == null || verification.list != threadLists.get()) {
            throw new IllegalStateException("not the current jar verification");
        }
        setThreadProviderList(verification.before);
    }

    /**
     * Return the current ProviderList. If the thread-local list is set,
     * it is returned. Otherwise, the system wide list is returned.
     */
    public static ProviderList getProviderList() {
        ProviderList list = getThreadProviderList();
        if (list == null) {
            list = getSystemProviderList();
        }
        return list;
    }

    /**
     * Set the current ProviderList. Affects the thread-local list if set,
     * otherwise the system wide list.
     */
    public static void setProviderList(ProviderList newList) {
        if (getThreadProviderList() == null) {
            setSystemProviderList(newList);
        } else {
            changeThreadProviderList(newList);
        }
    }

    /**
     * Get the full provider list with invalid providers (those that
     * could not be loaded) removed. This is the list we need to
     * present to applications.
     */
    public static ProviderList getFullProviderList() {
        ProviderList list = getThreadProviderList();
        if (list != null) {
            ProviderList newList = list.removeInvalid();
            if (newList != list) {
                changeThreadProviderList(newList);
                list = newList;
            }
            return list;
        }
        list = getSystemProviderList();
        ProviderList newList = list.removeInvalid();
        if (newList != list) {
            setSystemProviderList(newList);
            list = newList;
        }
        return list;
    }

    private static ProviderList getSystemProviderList() {
        return INSTALLED.get().list;
    }

    private static void setSystemProviderList(ProviderList list) {
        INSTALLED.get().list = list;
    }

    public static ProviderList getThreadProviderList() {
        // avoid accessing the threadlocal if none was ever in use
        // (first use of ThreadLocal.get() for a Thread allocates a Map)
        if (!threadListsUsed) {
            return null;
        }
        return threadLists.get();
    }

    // Change the thread local provider list. Use only if the current thread
    // is already using a thread local list and you want to change it in place.
    // In other cases, use the begin/endThreadProviderList() methods.
    private static void changeThreadProviderList(ProviderList list) {
        refuseInJarVerification();
        threadLists.set(list);
    }

    /**
     * Methods to manipulate the thread local provider list. It is for use by
     * JAR verification (see above) and the SunJSSE FIPS mode only.
     *
     * It should be used as follows:
     *
     *   ProviderList list = ...;
     *   ProviderList oldList = Providers.beginThreadProviderList(list);
     *   try {
     *     // code that needs thread local provider list
     *   } finally {
     *     Providers.endThreadProviderList(oldList);
     *   }
     *
     */

    public static ProviderList beginThreadProviderList(ProviderList list) {
        refuseInJarVerification();
        if (ProviderList.debug != null) {
            ProviderList.debug.println("ThreadLocal providers: " + list);
        }
        ProviderList oldList = threadLists.get();
        threadListsUsed = true;
        threadLists.set(list);
        return oldList;
    }

    public static void endThreadProviderList(ProviderList list) {
        refuseInJarVerification();
        setThreadProviderList(list);
    }

    private static void setThreadProviderList(ProviderList list) {
        if (list == null) {
            if (ProviderList.debug != null) {
                ProviderList.debug.println("Disabling ThreadLocal providers");
            }
            threadLists.remove();
        } else {
            if (ProviderList.debug != null) {
                ProviderList.debug.println
                    ("Restoring previous ThreadLocal providers: " + list);
            }
            threadLists.set(list);
        }
    }

}
