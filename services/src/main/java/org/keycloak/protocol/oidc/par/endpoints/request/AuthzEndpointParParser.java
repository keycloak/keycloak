/*
 * Copyright 2021 Red Hat, Inc. and/or its affiliates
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
 *
 */

package org.keycloak.protocol.oidc.par.endpoints.request;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;

import org.keycloak.common.util.Time;
import org.keycloak.models.ClientModel;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.RealmModel;
import org.keycloak.models.SingleUseObjectProvider;
import org.keycloak.protocol.oidc.OIDCLoginProtocol;
import org.keycloak.protocol.oidc.endpoints.request.AuthorizationEndpointRequest;
import org.keycloak.protocol.oidc.endpoints.request.AuthzEndpointRequestParser;
import org.keycloak.protocol.oidc.par.endpoints.ParEndpoint;

import org.jboss.logging.Logger;

import static org.keycloak.protocol.oidc.par.endpoints.ParEndpoint.PAR_CLIENT_ID;
import static org.keycloak.protocol.oidc.par.endpoints.ParEndpoint.PAR_CREATED_TIME;
import static org.keycloak.protocol.oidc.par.endpoints.ParEndpoint.PAR_DPOP_PROOF_JKT;

/**
 * Parse the parameters from PAR
 *
 */
public class AuthzEndpointParParser extends AuthzEndpointRequestParser {

    private static final Logger logger = Logger.getLogger(AuthzEndpointParParser.class);

    private final KeycloakSession session;
    private final ClientModel client;

    /**
     * The request parameters stored by the PAR endpoint. The internal metadata
     * ({@link ParEndpoint#PAR_INTERNAL_KEYS}) is removed from this map in the constructor, so that
     * {@link #getParameter(String)}, {@link #getIntParameter(String)} and {@link #keySet()} all see the same
     * request parameters and never the metadata.
     */
    private final Map<String, String> requestParams;

    public AuthzEndpointParParser(KeycloakSession session, ClientModel client, String requestUri) {
        super(session);
        this.session = session;
        this.client = client;
        Map<String, String> retrievedRequest = getRequestObject(session, requestUri);
        if (retrievedRequest == null) {
            throw new RuntimeException("PAR not found, not issued or used multiple times.");
        }

        // Work on a copy and take the internal metadata out of it, what is left are the request parameters
        Map<String, String> params = new HashMap<>(retrievedRequest);
        String parClientId = params.remove(PAR_CLIENT_ID);
        String parCreatedTime = params.remove(PAR_CREATED_TIME);
        String dpopJkt = params.remove(PAR_DPOP_PROOF_JKT);

        // Verify that the PAR was issued for the same client that is now using it at the authorization endpoint
        if (parClientId != null && !parClientId.equals(client.getClientId())) {
            throw new RuntimeException("PAR was issued for a different client.");
        }

        RealmModel realm = session.getContext().getRealm();
        int expiresIn = realm.getParPolicy().getRequestUriLifespan();
        long created = Long.parseLong(parCreatedTime);
        if (Time.currentTimeMillis() - created >= (expiresIn * 1000L)) {
            throw new RuntimeException("PAR expired.");
        }
        requestParams = params;

        // If DPoP Proof existed with PAR request, its public key needs to be matched with the one with Token Request afterward
        if (dpopJkt != null) {
            session.setAttribute(PAR_DPOP_PROOF_JKT, dpopJkt);
        }
    }

    @Override
    public void parseRequest(AuthorizationEndpointRequest request) {
        String requestParam = requestParams.get(OIDCLoginProtocol.REQUEST_PARAM);

        if (requestParam != null) {
            // parses the request object if PAR was registered using JAR
            // parameters from the request object have precedence over those sent directly in the request
            new ParEndpointRequestObjectParser(session, requestParam, client).parseRequest(request);
        } else {
            super.parseRequest(request);
        }
    }

    @Override
    protected String getParameter(String paramName) {
        return requestParams.get(paramName);
    }

    @Override
    protected Integer getIntParameter(String paramName) {
        String paramVal = requestParams.get(paramName);
        return paramVal == null ? null : Integer.valueOf(paramVal);
    }

    @Override
    protected Set<String> keySet() {
        return requestParams.keySet();
    }

    public static Map<String, String> getRequestObject(KeycloakSession session, String requestUri) {
        String key = getRequestObjectKey(requestUri);
        SingleUseObjectProvider singleUseStore = session.singleUseObjects();
        RealmModel realm = session.getContext().getRealm();
        Map<String, String> retrievedRequest = singleUseStore.get(ParEndpoint.buildCacheKey(realm.getId(), key));
        return retrievedRequest;
    }

    /**
     * Authorization servers that enforce one-time use of request_uri values do so at the point of authorization,
     * not at the point of visiting the authorization endpoint
     * OpenID CT: fapi2-security-profile-final-par-ensure-reused-request-uri-prior-to-auth-completion-succeeds
     */
    public static Map<String, String> removeRequestObject(KeycloakSession session, String requestUri) {
        String key = getRequestObjectKey(requestUri);
        RealmModel realm = session.getContext().getRealm();
        return session.singleUseObjects().remove(ParEndpoint.buildCacheKey(realm.getId(), key));
    }

    private static String getRequestObjectKey(String requestUri) {
        try {
            return requestUri.substring(ParEndpoint.REQUEST_URI_PREFIX_LENGTH);
        } catch (RuntimeException re) {
            logger.warnf(re,"Unable to parse request_uri: %s", requestUri);
            throw new RuntimeException("Unable to parse request_uri");
        }
    }
}
