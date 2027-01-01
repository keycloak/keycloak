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
 *
 */

package org.keycloak.protocol.oidc.endpoints.request;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

import org.keycloak.models.KeycloakSession;

/**
 * {@link AuthzEndpointRequestParser} reading its parameters from a plain map, shared by the parser unit tests.
 */
class TestParser extends AuthzEndpointRequestParser {

    final Map<String, String> params = new LinkedHashMap<>();
    private final Set<String> exempt;

    TestParser(KeycloakSession session) {
        super(session);
        this.exempt = Set.of();
    }

    TestParser(KeycloakSession session, boolean forceFailFast) {
        this(session, forceFailFast, Set.of());
    }

    TestParser(KeycloakSession session, boolean forceFailFast, Set<String> exempt) {
        super(session, forceFailFast);
        this.exempt = exempt;
    }

    @Override
    protected boolean isExemptFromAdditionalReqParamsMaxNumber(String paramName) {
        return exempt.contains(paramName);
    }

    @Override
    protected String getParameter(String paramName) {
        return params.get(paramName);
    }

    @Override
    protected Integer getIntParameter(String paramName) {
        String val = params.get(paramName);
        return val == null ? null : Integer.valueOf(val);
    }

    @Override
    protected Set<String> keySet() {
        return params.keySet();
    }
}
