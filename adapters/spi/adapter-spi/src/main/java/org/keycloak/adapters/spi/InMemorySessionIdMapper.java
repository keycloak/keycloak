/*
 * Copyright 2016 Red Hat, Inc. and/or its affiliates
 * and other contributors as indicated by the @author tags.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.keycloak.adapters.spi;

import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import org.jboss.logging.Logger;

/**
 * Maps external principal and SSO id to internal local http session id
 *
 * @author <a href="mailto:bill@burkecentral.com">Bill Burke</a>
 * @version $Revision: 1 $
 */
public class InMemorySessionIdMapper implements SessionIdMapper {

    private static final Logger LOG = Logger.getLogger(InMemorySessionIdMapper.class.getName());

    private final Map<String, Set<String>> ssoToSessions = new ConcurrentHashMap<>();
    private final Map<String, String> sessionToSso = new ConcurrentHashMap<>();
    private final Map<String, Set<String>> principalToSessions = new ConcurrentHashMap<>();
    private final Map<String, String> sessionToPrincipal = new ConcurrentHashMap<>();
    // Tracks every mapped session, including local sessions without an SSO or principal.
    // ConcurrentHashMap does not permit null values, so membership cannot rely on sessionToSso alone.
    private final Set<String> sessions = ConcurrentHashMap.newKeySet();

    @Override
    public boolean hasSession(String id) {
        return sessions.contains(id);
    }

    @Override
    public void clear() {
        ssoToSessions.clear();
        sessionToSso.clear();
        principalToSessions.clear();
        sessionToPrincipal.clear();
        sessions.clear();
    }

    @Override
    public Set<String> getUserSessions(String principal) {
        Set<String> sessions = principalToSessions.get(principal);
        return sessions == null ? null : Set.copyOf(sessions);
    }

    @Override
    public Set<String> getSessionsFromSSO(String sso) {
        Set<String> sessions = ssoToSessions.get(sso);
        return sessions == null ? Set.of() : Set.copyOf(sessions);
    }

    @Override
    public void map(String sso, String principal, String session) {
        LOG.debugf("Adding mapping (%s, %s, %s)", sso, principal, session);

        Objects.requireNonNull(session, "session");
        unmap(session);
        // The local session is still authenticated when the assertion has no SessionIndex or NameID.
        sessions.add(session);
        if (sso != null) {
            sessionToSso.put(session, sso);
            ssoToSessions.compute(sso, (key, mapped) -> addSession(mapped, session));
        }
        if (principal != null) {
            sessionToPrincipal.put(session, principal);
            principalToSessions.compute(principal, (key, mapped) -> addSession(mapped, session));
        }
    }

    @Override
    public void removeSession(String session) {
        LOG.debugf("Removing session %s", session);
        unmap(session);
    }

    private void unmap(String session) {
        sessions.remove(session);
        removeMapping(ssoToSessions, sessionToSso.remove(session), session);
        removeMapping(principalToSessions, sessionToPrincipal.remove(session), session);
    }

    private static Set<String> addSession(Set<String> sessions, String session) {
        if (sessions == null) {
            sessions = ConcurrentHashMap.newKeySet();
        }
        sessions.add(session);
        return sessions;
    }

    private static void removeMapping(Map<String, Set<String>> index, String key, String session) {
        if (key != null) {
            index.computeIfPresent(key, (k, sessions) -> {
                sessions.remove(session);
                return sessions.isEmpty() ? null : sessions;
            });
        }
    }
}
