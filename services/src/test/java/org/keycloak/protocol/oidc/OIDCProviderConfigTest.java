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

package org.keycloak.protocol.oidc;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;

import org.keycloak.Config;
import org.keycloak.utils.ScopeUtil;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public class OIDCProviderConfigTest {

    @Test
    public void getMaxLengthForTheParameter() {
        Config.Scope config = new DelegatingScope(new HashMap<>());
        OIDCProviderConfig providerConfig = new OIDCProviderConfig(config);

        int nonToken = providerConfig.getMaxLengthForTheParameter("subject_token", false);
        int token = providerConfig.getMaxLengthForTheParameter("subject_token", true);

        assertEquals(OIDCProviderConfig.DEFAULT_REQ_PARAMS_DEFAULT_MAX_SIZE, nonToken);
        assertEquals(OIDCProviderConfig.DEFAULT_REQ_TOKEN_PARAMS_DEFAULT_MAX_SIZE, token);
    }

    @Test
    public void requestUriIsLimitedTo512CharactersByDefault() {
        OIDCProviderConfig providerConfig = new OIDCProviderConfig(new DelegatingScope(new HashMap<>()));

        assertEquals(512, providerConfig.getMaxLengthForTheParameter(OIDCLoginProtocol.REQUEST_URI_PARAM, false));

        providerConfig.checkParameterLength(OIDCLoginProtocol.REQUEST_URI_PARAM, null);
        providerConfig.checkParameterLength(OIDCLoginProtocol.REQUEST_URI_PARAM, "a".repeat(512));
        assertThrows(IllegalArgumentException.class,
                () -> providerConfig.checkParameterLength(OIDCLoginProtocol.REQUEST_URI_PARAM, "a".repeat(513)));
    }

    @Test
    public void requestUriLimitCanBeConfigured() {
        Map<String, String> properties = new HashMap<>();
        properties.put("req-params-max-size--request_uri", "1024");
        OIDCProviderConfig providerConfig = new OIDCProviderConfig(new DelegatingScope(properties));

        providerConfig.checkParameterLength(OIDCLoginProtocol.REQUEST_URI_PARAM, "a".repeat(1024));
        assertThrows(IllegalArgumentException.class,
                () -> providerConfig.checkParameterLength(OIDCLoginProtocol.REQUEST_URI_PARAM, "a".repeat(1025)));
    }

    @Test
    public void isLongerThanAllowedHandlesNullAndBoundaries() {
        OIDCProviderConfig providerConfig = new OIDCProviderConfig(new DelegatingScope(new HashMap<>()));

        assertFalse(providerConfig.isLongerThanAllowed(OIDCLoginProtocol.LOGIN_HINT_PARAM, null));
        assertFalse(providerConfig.isLongerThanAllowed(OIDCLoginProtocol.LOGIN_HINT_PARAM, "a".repeat(255)));
        assertTrue(providerConfig.isLongerThanAllowed(OIDCLoginProtocol.LOGIN_HINT_PARAM, "a".repeat(256)));
    }

    private static class DelegatingScope extends Config.AbstractScope {

        private final Config.Scope delegate;

        DelegatingScope(Map<String, String> properties) {
            this.delegate = ScopeUtil.createScope(properties);
        }

        @Override
        public String get(String key) {
            return delegate.get(key);
        }

        @Override
        public Config.Scope scope(String... scope) {
            return delegate.scope(scope);
        }

        @Override
        public Set<String> getPropertyNames() {
            return delegate.getPropertyNames();
        }

        @Override
        public Config.Scope root() {
            return delegate.root();
        }
    }
}
