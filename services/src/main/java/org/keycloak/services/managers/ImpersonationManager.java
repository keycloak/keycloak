/*
 * Copyright 2026 Red Hat, Inc. and/or its affiliates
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

package org.keycloak.services.managers;

import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import org.keycloak.Config;
import org.keycloak.OAuth2Constants;
import org.keycloak.common.ClientConnection;
import org.keycloak.common.util.SecretGenerator;
import org.keycloak.common.util.UriUtils;
import org.keycloak.events.Details;
import org.keycloak.events.Errors;
import org.keycloak.events.EventBuilder;
import org.keycloak.events.EventType;
import org.keycloak.models.KeycloakContext;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.RealmModel;
import org.keycloak.models.UserModel;
import org.keycloak.models.UserSessionModel;
import org.keycloak.models.utils.KeycloakModelUtils;
import org.keycloak.protocol.oidc.utils.PkceUtils;
import org.keycloak.urls.UrlType;

import static org.keycloak.models.ImpersonationSessionNote.IMPERSONATOR_ID;
import static org.keycloak.models.ImpersonationSessionNote.IMPERSONATOR_USERNAME;

/**
 * Impersonation, and the one-time codes that let the realm's own host start it, so its cookies are set for the realm
 * frontend even when the admin console runs on another host.
 */
public final class ImpersonationManager {

    private static final int CODE_LIFESPAN_SECONDS = 60;
    private static final String CODE_KEY_PREFIX = "impersonation-code.";
    private static final String REALM_ID = "realmId";
    private static final String USER_ID = "userId";
    private static final String IMPERSONATOR_REALM = "impersonatorRealm";
    private static final String IMPERSONATOR_SESSION_ID = "impersonatorSessionId";
    private static final String CODE_CHALLENGE = "codeChallenge";
    // base64url of a SHA-256 hash, as in PKCE S256
    private static final Pattern S256_CODE_CHALLENGE = Pattern.compile("[A-Za-z0-9_-]{43}");

    private ImpersonationManager() {
    }

    public static boolean isValidCodeChallenge(String codeChallenge) {
        return codeChallenge != null && S256_CODE_CHALLENGE.matcher(codeChallenge).matches();
    }

    public static String createCode(KeycloakSession session, RealmModel realm, UserModel user, UserModel impersonator,
            RealmModel impersonatorRealm, String impersonatorSessionId, String codeChallenge) {
        Map<String, String> notes = new HashMap<>();
        notes.put(REALM_ID, realm.getId());
        notes.put(USER_ID, user.getId());
        notes.put(IMPERSONATOR_ID.toString(), impersonator.getId());
        notes.put(IMPERSONATOR_USERNAME.toString(), impersonator.getUsername());
        notes.put(IMPERSONATOR_REALM, impersonatorRealm.getName());
        if (impersonatorSessionId != null) {
            notes.put(IMPERSONATOR_SESSION_ID, impersonatorSessionId);
        }
        notes.put(CODE_CHALLENGE, codeChallenge);

        String code = SecretGenerator.getInstance().randomString();
        session.singleUseObjects().put(CODE_KEY_PREFIX + code, CODE_LIFESPAN_SECONDS, notes);
        return code;
    }

    /**
     * Uses up the code even when a later check fails, so a wrong verifier cannot be retried.
     */
    public static boolean redeemCode(KeycloakSession session, RealmModel realm, String code, String codeVerifier,
            EventBuilder event) {
        event.event(EventType.IMPERSONATE);
        Map<String, String> notes = code == null ? null : session.singleUseObjects().remove(CODE_KEY_PREFIX + code);
        if (notes == null || !realm.getId().equals(notes.get(REALM_ID))) {
            event.error(Errors.INVALID_CODE);
            return false;
        }
        if (codeVerifier == null || !PkceUtils.validateCodeChallenge(codeVerifier, notes.get(CODE_CHALLENGE), OAuth2Constants.PKCE_METHOD_S256)) {
            event.error(Errors.INVALID_CODE_VERIFIER);
            return false;
        }
        UserModel user = session.users().getUserById(realm, notes.get(USER_ID));
        if (user == null || !user.isEnabled() || user.getServiceAccountClientLink() != null) {
            event.error(Errors.INVALID_USER);
            return false;
        }
        impersonate(session, realm, user, notes.get(IMPERSONATOR_ID.toString()), notes.get(IMPERSONATOR_USERNAME.toString()),
                notes.get(IMPERSONATOR_REALM), notes.get(IMPERSONATOR_SESSION_ID), event);
        return true;
    }

    /**
     * Starts the impersonated session. Its cookies are set for the host that serves the current request.
     */
    public static void impersonate(KeycloakSession session, RealmModel realm, UserModel user, String impersonatorId,
            String impersonatorUsername, String impersonatorRealm, String impersonatorSessionId, EventBuilder event) {
        KeycloakContext context = session.getContext();
        ClientConnection connection = context.getConnection();
        if (impersonatorSessionId != null) {
            UserSessionModel impersonatorSession = session.sessions().getUserSession(realm, impersonatorSessionId);
            AuthenticationManager.expireIdentityCookie(session);
            AuthenticationManager.expireRememberMeCookie(session);
            AuthenticationManager.expireAuthSessionCookie(session);
            AuthenticationManager.backchannelLogout(session, impersonatorSession, true);
        }

        UserSessionModel userSession = new UserSessionManager(session).createUserSession(realm, user, user.getUsername(), connection.getRemoteHost(), "impersonate", false, null, null);
        userSession.setNote(IMPERSONATOR_ID.toString(), impersonatorId);
        userSession.setNote(IMPERSONATOR_USERNAME.toString(), impersonatorUsername);
        AuthenticationManager.createLoginCookie(session, realm, user, userSession, context.getUri(), connection);

        event.event(EventType.IMPERSONATE)
                .session(userSession)
                .user(user)
                .detail(Details.IMPERSONATOR_REALM, impersonatorRealm)
                .detail(Details.IMPERSONATOR, impersonatorUsername).success();
    }

    /**
     * Origins of the admin consoles that can impersonate users of the realm: the realm's own, which is its frontend URL
     * unless hostname-admin is set, and the master realm's.
     */
    public static Set<String> adminConsoleOrigins(KeycloakSession session, RealmModel realm) {
        Set<String> origins = new LinkedHashSet<>();
        for (RealmModel adminRealm : List.of(realm, session.realms().getRealmByName(Config.getAdminRealm()))) {
            origins.add(KeycloakModelUtils.runOnRealm(session, adminRealm, s -> UriUtils.getOrigin(s.getContext().getUri(UrlType.ADMIN).getBaseUri())));
        }
        return origins;
    }
}
