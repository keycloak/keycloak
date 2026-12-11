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

package org.keycloak.services.error;

import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Optional;

import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

import org.keycloak.http.HttpRequest;
import org.keycloak.http.HttpResponse;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.RefreshTokenReuseException;
import org.keycloak.representations.idm.OAuth2ErrorRepresentation;
import org.keycloak.services.DefaultKeycloakContext;
import org.keycloak.services.DefaultKeycloakSession;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class KeycloakErrorHandlerTest {

    @Test
    void refreshTokenReuseIsInvalidGrant() {
        HttpHeaders headers = (HttpHeaders) Proxy.newProxyInstance(HttpHeaders.class.getClassLoader(),
                new Class<?>[] { HttpHeaders.class }, (proxy, method, args) -> {
                    if (method.getName().equals("getAcceptableMediaTypes")) {
                        return List.of(MediaType.APPLICATION_JSON_TYPE);
                    }
                    throw new UnsupportedOperationException(method.getName());
                });
        HttpRequest request = (HttpRequest) Proxy.newProxyInstance(HttpRequest.class.getClassLoader(),
                new Class<?>[] { HttpRequest.class }, (proxy, method, args) -> {
                    if (method.getName().equals("getHttpHeaders")) {
                        return headers;
                    }
                    throw new UnsupportedOperationException(method.getName());
                });
        DefaultKeycloakSession session = new DefaultKeycloakSession(null) {
            @Override
            protected DefaultKeycloakContext createKeycloakContext(KeycloakSession session) {
                return new DefaultKeycloakContext(session) {
                    @Override
                    protected Optional<HttpRequest> createHttpRequest() {
                        return Optional.empty();
                    }

                    @Override
                    protected Optional<HttpResponse> createHttpResponse() {
                        return Optional.empty();
                    }
                };
            }
        };
        session.getContext().setHttpRequest(request);

        Response response = KeycloakErrorHandler.getResponse(session, new RefreshTokenReuseException());

        assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), response.getStatus());
        OAuth2ErrorRepresentation error = (OAuth2ErrorRepresentation) response.getEntity();
        assertEquals("invalid_grant", error.getError());
        assertEquals("Refresh token reuse detected", error.getErrorDescription());
    }

    @Test
    void preservesResponseBearingWebApplicationException() {
        Response embedded = Response.status(422).type(MediaType.APPLICATION_JSON_TYPE).entity("specific error").build();
        Response mapped = KeycloakErrorHandler.getResponse(new DefaultKeycloakSession(null) {
            @Override
            protected DefaultKeycloakContext createKeycloakContext(KeycloakSession session) {
                return new DefaultKeycloakContext(session) {
                    @Override
                    protected Optional<HttpRequest> createHttpRequest() {
                        return Optional.empty();
                    }

                    @Override
                    protected Optional<HttpResponse> createHttpResponse() {
                        return Optional.empty();
                    }
                };
            }
        }, new WebApplicationException(embedded));

        assertEquals(embedded, mapped);
    }
}
