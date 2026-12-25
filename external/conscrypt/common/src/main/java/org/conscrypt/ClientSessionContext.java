/*
 * Copyright (C) 2009 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.conscrypt;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Caches client sessions. Indexes by host and port. Users are typically
 * looking to reuse any session for a given host and port.
 */
@Internal
public final class ClientSessionContext extends AbstractSessionContext {
    /**
     * Sessions indexed by host and port. Protect from concurrent
     * access by holding a lock on sessionsByHostAndPort.
     *
     * Invariant: single-use and multi-use sessions are never mixed in one list; adding a
     * session of one kind removes all sessions of the other kind.
     */
    @SuppressWarnings("serial")
    private final Map<HostAndPort, List<NativeSslSession>> sessionsByHostAndPort =
            new HashMap<HostAndPort, List<NativeSslSession>>();

    ClientSessionContext() {
        super(10);
    }

    /**
     * Always throws UnsupportedOperationException: a session resumes only for the trust manager
     * that accepted it, which stored bytes can't name.
     */
    public void setPersistentCache(SSLClientSessionCache persistentCache) {
        throw new UnsupportedOperationException("a stored session names no trust manager");
    }

    /**
     * Gets the suitable session reference from the session cache container.
     */
    synchronized NativeSslSession getCachedSession(String hostName, int port,
                                                   SSLParametersImpl sslParameters) {
        if (hostName == null) {
            return null;
        }

        NativeSslSession found = null;
        synchronized (sessionsByHostAndPort) {
            List<NativeSslSession> sessions =
                    sessionsByHostAndPort.get(new HostAndPort(hostName, port));
            if (sessions == null) {
                return null;
            }
            for (NativeSslSession session : sessions) {
                if (session.isValid() && fits(session, sslParameters)) {
                    found = session;
                    break;
                }
            }
        }
        // Outside the lock: cacheSession takes the superclass's lock before this one.
        if (found != null && found.isSingleUse()) {
            removeSession(found);
        }
        return found;
    }

    private static boolean fits(NativeSslSession session, SSLParametersImpl sslParameters) {
        if (session.acceptedBy == null
            || session.acceptedBy != sslParameters.getUndelegatedTrustManager()) {
            return false;
        }
        if ("HTTPS".equalsIgnoreCase(sslParameters.getEndpointIdentificationAlgorithm())
            && !session.endpointIdentified) {
            return false;
        }
        return Arrays.asList(sslParameters.enabledProtocols).contains(session.getProtocol())
                && Arrays.asList(sslParameters.getEnabledCipherSuites())
                           .contains(session.getCipherSuite());
    }

    int size() {
        int size = 0;
        synchronized (sessionsByHostAndPort) {
            for (List<NativeSslSession> sessions : sessionsByHostAndPort.values()) {
                size += sessions.size();
            }
        }
        return size;
    }

    private void putSession(HostAndPort key, NativeSslSession session) {
        synchronized (sessionsByHostAndPort) {
            List<NativeSslSession> sessions = sessionsByHostAndPort.get(key);
            if (sessions == null) {
                sessions = new ArrayList<NativeSslSession>();
                sessionsByHostAndPort.put(key, sessions);
            }
            // To maintain the invariant that single- and multi-use sessions aren't
            // mixed, check what the current list contains and remove those sessions if
            // they're of the other type.
            if (sessions.size() > 0 && sessions.get(0).isSingleUse() != session.isSingleUse()) {
                while (!sessions.isEmpty()) {
                    removeSession(sessions.get(0));
                }
                // The last removeSession() call will have removed the list from
                // the map, so put it back.
                sessionsByHostAndPort.put(key, sessions);
            }
            sessions.add(session);
        }
    }

    private void removeSession(HostAndPort key, NativeSslSession session) {
        synchronized (sessionsByHostAndPort) {
            List<NativeSslSession> sessions = sessionsByHostAndPort.get(key);
            if (sessions != null) {
                sessions.remove(session);
                if (sessions.isEmpty()) {
                    sessionsByHostAndPort.remove(key);
                }
            }
        }
    }

    @Override
    void onBeforeAddSession(NativeSslSession session) {
        String host = session.getPeerHost();
        int port = session.getPeerPort();
        if (host == null) {
            return;
        }

        HostAndPort key = new HostAndPort(host, port);
        putSession(key, session);
    }

    @Override
    void onBeforeRemoveSession(NativeSslSession session) {
        String host = session.getPeerHost();
        if (host == null) {
            return;
        }
        int port = session.getPeerPort();
        HostAndPort hostAndPortKey = new HostAndPort(host, port);
        removeSession(hostAndPortKey, session);
    }

    @Override
    NativeSslSession getSessionFromPersistentCache(byte[] sessionId) {
        // Not implemented for clients.
        return null;
    }

    private static final class HostAndPort {
        final String host;
        final int port;

        HostAndPort(String host, int port) {
            this.host = host;
            this.port = port;
        }

        @Override
        public int hashCode() {
            return host.hashCode() * 31 + port;
        }

        @Override
        public boolean equals(Object o) {
            if (!(o instanceof HostAndPort)) {
                return false;
            }
            HostAndPort lhs = (HostAndPort) o;
            return host.equals(lhs.host) && port == lhs.port;
        }
    }
}
