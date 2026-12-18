/*
 * Copyright 2022 Red Hat, Inc. and/or its affiliates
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

package org.keycloak.protocol.oidc.par.endpoints.request;

import java.util.LinkedHashSet;
import java.util.Set;

import org.keycloak.models.ClientModel;
import org.keycloak.models.KeycloakSession;
import org.keycloak.protocol.oidc.endpoints.request.AuthorizationEndpointRequest;
import org.keycloak.protocol.oidc.endpoints.request.AuthzEndpointRequestObjectParser;
import org.keycloak.protocol.oidc.par.endpoints.ParEndpoint;

/**
 * Parse the parameters from a request object sent to PAR Endpoint
 *
 * @author <a href="mailto:takashi.norimatsu.ws@hitachi.com">Takashi Norimatsu</a>
 */
public class ParEndpointRequestObjectParser extends AuthzEndpointRequestObjectParser {

    private static final Set<String> REGISTERED_JWT_METADATA_CLAIMS = Set.of("iss", "sub", "aud", "exp", "nbf", "iat", "jti");

    public ParEndpointRequestObjectParser(KeycloakSession session, String requestObject, ClientModel client) {
        // PAR responds directly to the caller, so reject oversized parameters instead of silently dropping them
        super(session, requestObject, client, true);
    }

    /**
     * Registered JWT claims (RFC 7519) are request object metadata rather than extension parameters, so they don't
     * consume the additional-parameter budget. Their name, value and overall size are still validated.
     */
    @Override
    protected boolean isExemptFromAdditionalReqParamsMaxNumber(String paramName) {
        return REGISTERED_JWT_METADATA_CLAIMS.contains(paramName);
    }

    /**
     * PAR internal metadata keys are not request parameters: they are written by the server and must not be accepted
     * from the client. Excluding them from the key set, as {@link AuthzEndpointParParser} does in its constructor,
     * ensures they never count against or are validated by any additional-parameter limit.
     */
    @Override
    protected Set<String> keySet() {
        Set<String> keys = new LinkedHashSet<>(super.keySet());
        keys.removeAll(ParEndpoint.PAR_INTERNAL_KEYS);
        return keys;
    }

    @Override
    protected <T> T replaceIfNotNull(T previousVal, T newVal) {
        // force parameters values from request object as per spec any parameter set directly should be ignored
        return newVal;
    }

    @Override
    protected void validateResponseTypeParameter(String responseType, AuthorizationEndpointRequest request) {
        // Don't need to validate duplicated "response_type" parameter as per spec any parameter set directly should be ignored
        // and the value from "request" object should be used
    }
}
