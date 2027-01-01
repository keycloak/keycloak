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
package org.keycloak.protocol.oidc.endpoints.request;

import java.util.LinkedHashSet;
import java.util.Set;
import java.util.function.BiConsumer;

import org.keycloak.common.util.Time;
import org.keycloak.jose.JOSE;
import org.keycloak.jose.JOSEHeader;
import org.keycloak.jose.jwe.JWE;
import org.keycloak.jose.jwe.JWEHeader;
import org.keycloak.jose.jws.JWSInput;
import org.keycloak.models.ClientModel;
import org.keycloak.models.KeycloakSession;
import org.keycloak.protocol.oidc.OIDCAdvancedConfigWrapper;
import org.keycloak.protocol.oidc.OIDCLoginProtocol;
import org.keycloak.services.Urls;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * Parse the parameters from OIDC "request" object
 *
 * @author <a href="mailto:mposolda@redhat.com">Marek Posolda</a>
 */
public class AuthzEndpointRequestObjectParser extends AuthzEndpointRequestParser {

    // Same skew as JWT client authentication for nbf. Expiration is checked without skew.
    private static final int ALLOWED_CLOCK_SKEW = 15;

    private final JsonNode requestParams;

    public AuthzEndpointRequestObjectParser(KeycloakSession session, String requestObject, ClientModel client) {
        this(session, requestObject, client, false);
    }

    protected AuthzEndpointRequestObjectParser(KeycloakSession session, String requestObject, ClientModel client, boolean forceFailFast) {
        super(session, forceFailFast);
        this.requestParams = session.tokens().decodeClientJWT(requestObject, client, createRequestObjectValidator(session), JsonNode.class, true);

        if (this.requestParams == null) {
            throw new RuntimeException("Failed to verify signature on 'request' object");
        }

        if (requestParams.has(OIDCLoginProtocol.REQUEST_URI_PARAM)) {
            throw new RuntimeException("The request_uri claim should not be set in the request object");
        }

        session.setAttribute(AuthzEndpointRequestParser.AUTHZ_REQUEST_OBJECT, requestParams);
    }

    /**
     * Validate registered JWT claims after the request object has been parsed and, on the authorization
     * endpoint, after client policies have run. That keeps the {@code secure-request-object} executor's
     * {@code invalid_request_object} responses for clients that use it.
     */
    public static void validateRegisteredClaims(KeycloakSession session, ClientModel client) {
        JsonNode requestParams = (JsonNode) session.getAttribute(AuthzEndpointRequestParser.AUTHZ_REQUEST_OBJECT);
        if (requestParams == null) {
            return;
        }

        double now = Time.currentTime();
        boolean requestObjectExecutorHandled = Boolean.TRUE.equals(
                session.getAttribute(AuthzEndpointRequestParser.SECURE_REQUEST_OBJECT_HANDLED));

        if (requestParams.has("exp")) {
            double exp = timestampClaim(requestParams, "exp");
            // RFC 7519: the token must not be accepted on or after exp.
            if (now >= exp) {
                throw new RuntimeException("Request object expired");
            }
        }

        // When the secure-request-object executor handled this request, it owns nbf checks, including a custom
        // clock skew and the option to turn nbf verification off. A configured policy that did not run is not enough.
        if (!requestObjectExecutorHandled && requestParams.has("nbf")) {
            double nbf = timestampClaim(requestParams, "nbf");
            // Add the skew to the current time so a crafted nbf cannot overflow a subtraction.
            if (now + ALLOWED_CLOCK_SKEW < nbf) {
                throw new RuntimeException("Request object is not yet valid");
            }
        }

        if (requestParams.has("iss")) {
            JsonNode iss = requestParams.get("iss");
            if (iss == null || !iss.isTextual() || !client.getClientId().equals(iss.asText())) {
                throw new RuntimeException("Invalid request object issuer");
            }
        }

        if (requestParams.has("aud")) {
            String issuer = Urls.realmIssuer(session.getContext().getUri().getBaseUri(), session.getContext().getRealm().getName());
            if (!audienceContains(requestParams.get("aud"), issuer)) {
                throw new RuntimeException("Invalid request object audience");
            }
        }
    }

    @Override
    protected String getParameter(String paramName) {
        JsonNode val = this.requestParams.get(paramName);
        if (val == null) {
            return null;
        } else if (val.isValueNode()) {
            return val.asText();
        } else {
            return val.toString();
        }
    }

    @Override
    protected Integer getIntParameter(String paramName) {
        Object val = this.requestParams.get(paramName);
        return val==null ? null : Integer.valueOf(getParameter(paramName));
    }

    @Override
    protected Set<String> keySet() {
        // preserve the order of the claims in the request object
        Set<String> keys = new LinkedHashSet<>();
        requestParams.fieldNames().forEachRemaining(keys::add);
        return keys;
    }

    private static double timestampClaim(JsonNode requestParams, String claim) {
        JsonNode value = requestParams.get(claim);
        // RFC 7519 NumericDate is a JSON number and may be fractional. Strings stay invalid.
        if (value == null || !value.isNumber()) {
            throw new RuntimeException("Invalid request object claim: " + claim);
        }
        double timestamp = value.asDouble();
        if (!Double.isFinite(timestamp)) {
            throw new RuntimeException("Invalid request object claim: " + claim);
        }
        return timestamp;
    }

    private static boolean audienceContains(JsonNode audience, String issuer) {
        if (audience == null || audience.isNull()) {
            return false;
        }
        if (audience.isArray()) {
            for (JsonNode node : audience) {
                if (node != null && node.isTextual() && issuer.equals(node.asText())) {
                    return true;
                }
            }
            return false;
        }
        return audience.isTextual() && issuer.equals(audience.asText());
    }

    private BiConsumer<JOSE, ClientModel> createRequestObjectValidator(KeycloakSession session) {
        return (jwt, clientModel) -> {
            if (jwt instanceof JWSInput) {
                JOSEHeader header = jwt.getHeader();
                String headerAlgorithm = header.getRawAlgorithm();

                if (headerAlgorithm == null) {
                    throw new RuntimeException("Request object signed algorithm not specified");
                }

                String requestedSignatureAlgorithm = OIDCAdvancedConfigWrapper.fromClientModel(clientModel)
                        .getRequestObjectSignatureAlg();

                if (requestedSignatureAlgorithm != null && !requestedSignatureAlgorithm.equals(headerAlgorithm)) {
                    throw new RuntimeException(
                            "Request object signed with different algorithm than client requested algorithm");
                }
            } else {
                String encryptionAlg = OIDCAdvancedConfigWrapper.fromClientModel(clientModel).getRequestObjectEncryptionAlg();

                if (encryptionAlg != null) {
                    if (!encryptionAlg.equals(jwt.getHeader().getRawAlgorithm())) {
                        throw new RuntimeException("Request object encrypted with different algorithm than client requested algorithm");
                    }
                }

                String encryptionEncAlg = OIDCAdvancedConfigWrapper.fromClientModel(clientModel).getRequestObjectEncryptionEnc();

                if (encryptionEncAlg != null) {
                    JWE jwe = (JWE) jwt;
                    JWEHeader header = (JWEHeader) jwe.getHeader();

                    if (!encryptionEncAlg.equals(header.getEncryptionAlgorithm())) {
                        throw new RuntimeException("Request object content encrypted with different algorithm than client requested algorithm");
                    }
                }

                session.setAttribute(AuthzEndpointRequestParser.AUTHZ_REQUEST_OBJECT_ENCRYPTED, jwt);
            }
        };
    }

}
