// SPDX-License-Identifier: MIT

package org.conscrypt;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.PublicKey;
import java.security.cert.Certificate;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.Date;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

import javax.security.auth.x500.X500Principal;

/** The root certificates of a Linux host, from the first of its bundles that exists. An object never changes. */
@Internal
public final class HostRootStore implements ConscryptCertStore {
    private static final String BEGIN = "-----BEGIN CERTIFICATE-----";
    private static final String END = "-----END CERTIFICATE-----";

    // iOS has no such file, and nothing there may bring one.
    private static final String[] DEFAULT_PATHS = Platform.isDarwin()
            ? new String[0]
            : new String[] {"/etc/ca-certificates/extracted/tls-ca-bundle.pem",
                            "/etc/ssl/certs/ca-certificates.crt",
                            "/etc/pki/tls/certs/ca-bundle.crt"};

    private static volatile HostRootStore defaultStore;

    private final String paths;
    private final Date lastModified;
    private final Map<String, X509Certificate> roots;

    static HostRootStore getDefault() {
        HostRootStore store = defaultStore;
        if (store == null) {
            store = new HostRootStore(DEFAULT_PATHS);
            // A failed read, for want of file descriptors say, must not last for the process.
            if (!store.roots.isEmpty()) {
                defaultStore = store;
            }
        }
        return store;
    }

    public HostRootStore(String... paths) {
        this.paths = Arrays.toString(paths);
        Map<String, X509Certificate> read = Collections.emptyMap();
        long modified = 0;
        for (String path : paths) {
            File file = new File(path);
            if (file.exists()) {
                modified = file.lastModified();
                read = read(file);
                break;
            }
        }
        lastModified = new Date(modified);
        roots = Collections.unmodifiableMap(read);
    }

    private static Map<String, X509Certificate> read(File file) {
        Map<String, X509Certificate> roots = new LinkedHashMap<>();
        String text;
        try {
            text = new String(Files.readAllBytes(file.toPath()), StandardCharsets.ISO_8859_1);
        } catch (IOException | RuntimeException e) {
            return roots;
        }
        Set<X509Certificate> seen = new HashSet<>();
        String[] entries = text.split(BEGIN, -1);
        for (int i = 1; i < entries.length; i++) {
            X509Certificate root;
            try {
                root = parse(entries[i]);
            } catch (CertificateException | RuntimeException e) {
                continue; // a broken entry doesn't hide the rest
            }
            if (seen.add(root)) {
                // Not Android's hash of the subject: its MD5 comes from the provider list, which any app can change.
                roots.put("system:" + roots.size(), root);
            }
        }
        return roots;
    }

    private static X509Certificate parse(String entry) throws CertificateException {
        int end = entry.indexOf(END);
        if (end < 0) {
            throw new CertificateException("No end");
        }
        String body = entry.substring(0, end).replaceAll("\\s", "");
        return OpenSSLX509Certificate.fromX509Der(Base64.getDecoder().decode(body));
    }

    /** Returns this store, or throws with the paths in the message when it has no root. */
    public HostRootStore requireRoots() {
        if (roots.isEmpty()) {
            throw new IllegalStateException("No root certificates in the first that exists of " + paths);
        }
        return this;
    }

    Set<String> aliases() {
        return roots.keySet();
    }

    X509Certificate getCertificate(String alias) {
        if (alias == null) {
            throw new NullPointerException("alias == null");
        }
        return roots.get(alias);
    }

    Date getCreationDate(String alias) {
        return getCertificate(alias) != null ? (Date) lastModified.clone() : null;
    }

    String getCertificateAlias(Certificate certificate) {
        for (Map.Entry<String, X509Certificate> root : roots.entrySet()) {
            if (root.getValue().equals(certificate)) {
                return root.getKey();
            }
        }
        return null;
    }

    // Both lookups ask a copy: an app's own certificate class could answer for itself what it likes.

    @Override
    public X509Certificate getTrustAnchor(X509Certificate certificate) {
        X509Certificate c;
        try {
            c = OpenSSLX509Certificate.fromCertificate(certificate);
        } catch (CertificateException e) {
            return null;
        }
        X500Principal subject = c.getSubjectX500Principal();
        PublicKey key = c.getPublicKey();
        byte[] encodedKey = key != null ? key.getEncoded() : null;
        if (encodedKey == null) {
            return null;
        }
        for (X509Certificate root : roots.values()) {
            if (root.getSubjectX500Principal().equals(subject)
                && Arrays.equals(root.getPublicKey().getEncoded(), encodedKey)) {
                return root;
            }
        }
        return null;
    }

    @Override
    public Set<X509Certificate> findAllIssuers(X509Certificate certificate) {
        Set<X509Certificate> issuers = new HashSet<>();
        X509Certificate c;
        try {
            c = OpenSSLX509Certificate.fromCertificate(certificate);
        } catch (CertificateException e) {
            return issuers;
        }
        X500Principal issuer = c.getIssuerX500Principal();
        for (X509Certificate root : roots.values()) {
            if (!root.getSubjectX500Principal().equals(issuer)) {
                continue;
            }
            try {
                c.verify(root.getPublicKey());
                issuers.add(root);
            } catch (Exception e) {
                // Not signed by this one.
            }
        }
        return issuers;
    }
}
