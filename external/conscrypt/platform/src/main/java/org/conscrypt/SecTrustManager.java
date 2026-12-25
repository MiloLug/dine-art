// SPDX-License-Identifier: MIT

package org.conscrypt;

import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import javax.net.ssl.SSLEngine;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSession;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.X509ExtendedTrustManager;

/**
 * iOS's own trust decision, through SecTrust. It has no state. A known host is part of a server's check even
 * without endpoint identification.
 */
@Internal
@SuppressWarnings("CustomX509TrustManager")
public final class SecTrustManager
        extends X509ExtendedTrustManager implements ConscryptX509TrustManager {
    @Override
    public void checkClientTrusted(X509Certificate[] chain, String authType)
            throws CertificateException {
        check(chain, authType, () -> null, false);
    }

    @Override
    public void checkClientTrusted(X509Certificate[] chain, String authType, Socket socket)
            throws CertificateException {
        check(chain, authType, () -> Peer.of(socket), false);
    }

    @Override
    public void checkClientTrusted(X509Certificate[] chain, String authType, SSLEngine engine)
            throws CertificateException {
        check(chain, authType, () -> Peer.of(engine), false);
    }

    @Override
    public void checkServerTrusted(X509Certificate[] chain, String authType)
            throws CertificateException {
        check(chain, authType, () -> null, true);
    }

    @Override
    public void checkServerTrusted(X509Certificate[] chain, String authType, Socket socket)
            throws CertificateException {
        check(chain, authType, () -> Peer.of(socket), true);
    }

    @Override
    public void checkServerTrusted(X509Certificate[] chain, String authType, SSLEngine engine)
            throws CertificateException {
        check(chain, authType, () -> Peer.of(engine), true);
    }

    @Override
    public List<X509Certificate> checkServerTrusted(X509Certificate[] chain, String authType,
                                                    String hostname) throws CertificateException {
        return check(chain, authType, () -> new Peer(hostname, hostname, false), true);
    }

    /** The OCSP and SCT data are not looked at. */
    @Override
    public List<X509Certificate> checkServerTrusted(X509Certificate[] chain, byte[] ocspData,
                                                    byte[] tlsSctData, String authType,
                                                    String hostname) throws CertificateException {
        return checkServerTrusted(chain, authType, hostname);
    }

    /** Empty: iOS doesn't list its roots. */
    @Override
    public X509Certificate[] getAcceptedIssuers() {
        return new X509Certificate[0];
    }

    /** What the connection says about the other side. */
    private static final class Peer {
        final String connectedHost;
        final String certificateHost;
        final boolean identify;

        Peer(String connectedHost, String certificateHost, boolean identify) {
            this.connectedHost = connectedHost;
            this.certificateHost = certificateHost;
            this.identify = identify;
        }

        static Peer of(Socket socket) throws CertificateException {
            if (!(socket instanceof SSLSocket)) {
                return null;
            }
            SSLSocket sslSocket = (SSLSocket) socket;
            return of(sslSocket.getHandshakeSession(), sslSocket.getSSLParameters());
        }

        static Peer of(SSLEngine engine) throws CertificateException {
            if (engine == null) {
                throw new CertificateException("No engine");
            }
            return of(engine.getHandshakeSession(), engine.getSSLParameters());
        }

        private static Peer of(SSLSession session, SSLParameters parameters)
                throws CertificateException {
            if (session == null) {
                throw new CertificateException("Not in handshake; no session available");
            }
            String connected = session.getPeerHost();
            // After a refused ECH the certificate has to be for the ECH config's public name (RFC 9849, 6.1.7).
            String override = session instanceof ConscryptSession
                    ? ((ConscryptSession) session).getEchNameOverride() : null;
            return new Peer(connected, override != null ? override : connected,
                            "HTTPS".equalsIgnoreCase(parameters.getEndpointIdentificationAlgorithm()));
        }
    }

    private interface PeerSource {
        Peer get() throws CertificateException;
    }

    private static List<X509Certificate> check(X509Certificate[] chain, String authType,
                                               PeerSource source, boolean server)
            throws CertificateException {
        if (chain == null || chain.length == 0 || authType == null || authType.isEmpty()) {
            throw new IllegalArgumentException("null or zero-length parameter");
        }
        try {
            byte[][] encoded = encode(chain);
            Peer peer = source.get();
            String host = hostToCheck(peer, server);
            if (server && peer != null) {
                checkTransparency(peer.connectedHost);
            }
            NativeCrypto.checkAvailability();
            return verifiedChain(evaluate(encoded, host, server), encoded[0]);
        } catch (CertificateException e) {
            throw e;
        } catch (Exception | Error e) {
            // Callers catch nothing else, and an Error (no native method, no memory) is no answer either.
            throw new CertificateException("The certificate chain could not be checked", e);
        }
    }

    private static byte[][] encode(X509Certificate[] chain) throws CertificateException {
        byte[][] encoded = new byte[chain.length][];
        for (int i = 0; i < encoded.length; i++) {
            X509Certificate certificate = chain[i];
            byte[] der = certificate != null ? certificate.getEncoded() : null;
            if (der == null || der.length == 0) {
                throw new CertificateException("No certificate at " + i + " in the chain");
            }
            encoded[i] = der.clone();
        }
        return encoded;
    }

    /** Null means that nobody asks for a host check. */
    private static String hostToCheck(Peer peer, boolean server) throws CertificateException {
        if (peer == null || (!server && !peer.identify)) {
            return null;
        }
        String host = peer.certificateHost;
        if (host == null || host.isEmpty()) {
            if (peer.identify) {
                throw new CertificateException("Endpoint identification without a host");
            }
            return null;
        }
        boolean onlyDots = true;
        for (int i = 0; i < host.length(); i++) {
            onlyDots &= host.charAt(i) == '.';
        }
        // An unpaired surrogate has no UTF-8 form, in which the name may travel on.
        if (onlyDots || host.indexOf('\0') >= 0
            || !StandardCharsets.UTF_8.newEncoder().canEncode(host)) {
            throw new CertificateException("Not a host name");
        }
        return host;
    }

    /** As TrustManagerImpl: there is no list of logs, so a policy that demands transparency rejects. */
    private static void checkTransparency(String host) throws CertificateException {
        if (host != null
            && ConscryptNetworkSecurityPolicy.getDefault()
                       .isCertificateTransparencyVerificationRequired(host)) {
            throw new CertificateException("Certificate transparency is required for " + host
                                           + ", but there is no list of logs");
        }
    }

    private static List<X509Certificate> verifiedChain(byte[][] evaluated, byte[] leaf)
            throws CertificateException {
        if (evaluated == null || evaluated.length == 0 || !Arrays.equals(evaluated[0], leaf)) {
            throw new CertificateException("SecTrust gave no chain for this certificate");
        }
        List<X509Certificate> verified = new ArrayList<>(evaluated.length);
        for (byte[] der : evaluated) {
            if (der == null) {
                throw new CertificateException("SecTrust gave an incomplete chain");
            }
            verified.add(OpenSSLX509Certificate.fromX509Der(der));
        }
        return Collections.unmodifiableList(verified);
    }

    /**
     * Returns the chain that SecTrust verified, leaf first. Every other outcome is an exception or null.
     *
     * @param host null for no host check
     */
    private static native byte[][] evaluate(byte[][] chain, String host, boolean server)
            throws CertificateException;
}
