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

package org.keycloak.keys;

import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import org.keycloak.Config;
import org.keycloak.component.ComponentModel;
import org.keycloak.crypto.Algorithm;
import org.keycloak.crypto.KeyStatus;
import org.keycloak.crypto.KeyUse;
import org.keycloak.crypto.KeyWrapper;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.KeycloakSessionFactory;
import org.keycloak.models.RealmModel;
import org.keycloak.utils.ScopeUtil;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

public class DefaultKeyManagerTest {

    private static final String WORKING = "working";
    private static final String FAILING = "failing";

    @AfterEach
    public void resetConfig() {
        initConfig(Map.of());
    }

    @Test
    public void failedProviderIsSkippedByDefault() {
        initConfig(Map.of());

        KeyWrapper key = keyManager(component(FAILING, 200), component(WORKING, 100))
                .getActiveKey(realm(), KeyUse.SIG, Algorithm.RS256);

        assertEquals(WORKING, key.getKid());
    }

    @Test
    public void failedProviderWithHigherPriorityFailsTheLookup() {
        initConfig(Map.of("failOnProviderError", "true"));

        DefaultKeyManager keyManager = keyManager(component(FAILING, 200), component(WORKING, 100));

        assertThrows(RuntimeException.class, () -> keyManager.getActiveKey(realm(), KeyUse.SIG, Algorithm.RS256));
    }

    @Test
    public void failedProviderWithLowerPriorityDoesNotAffectTheLookup() {
        initConfig(Map.of("failOnProviderError", "true"));

        KeyWrapper key = keyManager(component(FAILING, 50), component(WORKING, 100))
                .getActiveKey(realm(), KeyUse.SIG, Algorithm.RS256);

        assertEquals(WORKING, key.getKid());
    }

    @Test
    public void failedDisabledProviderDoesNotAffectTheLookup() {
        initConfig(Map.of("failOnProviderError", "true"));

        ComponentModel disabled = component(FAILING, 200);
        disabled.put(Attributes.ENABLED_KEY, false);

        KeyWrapper key = keyManager(disabled, component(WORKING, 100))
                .getActiveKey(realm(), KeyUse.SIG, Algorithm.RS256);

        assertEquals(WORKING, key.getKid());
    }

    @Test
    public void failedPassiveProviderDoesNotAffectTheLookup() {
        initConfig(Map.of("failOnProviderError", "true"));

        ComponentModel passive = component(FAILING, 200);
        passive.put(Attributes.ACTIVE_KEY, false);

        KeyWrapper key = keyManager(passive, component(WORKING, 100))
                .getActiveKey(realm(), KeyUse.SIG, Algorithm.RS256);

        assertEquals(WORKING, key.getKid());
    }

    private List<ComponentModel> components;

    private DefaultKeyManager keyManager(ComponentModel... components) {
        this.components = List.of(components);

        KeyProviderFactory<?> factory = stub(KeyProviderFactory.class, (proxy, method, args) -> {
            if (method.getName().equals("create") && args.length == 2) {
                if (FAILING.equals(((ComponentModel) args[1]).getId())) {
                    throw new IllegalStateException("expected");
                }
                return (KeyProvider) () -> Stream.of(activeRsaKey());
            }
            return null;
        });
        KeycloakSessionFactory sessionFactory = stub(KeycloakSessionFactory.class, (proxy, method, args) ->
                method.getName().equals("getProviderFactory") ? factory : null);
        KeycloakSession session = stub(KeycloakSession.class, (proxy, method, args) ->
                method.getName().equals("getKeycloakSessionFactory") ? sessionFactory : null);

        return new DefaultKeyManager(session);
    }

    private RealmModel realm() {
        return stub(RealmModel.class, (proxy, method, args) -> switch (method.getName()) {
            case "getId", "getName" -> "test";
            case "getComponentsStream" -> components.stream();
            default -> null;
        });
    }

    private static ComponentModel component(String id, long priority) {
        ComponentModel component = new ComponentModel();
        component.setId(id);
        component.setProviderId("test");
        component.put("priority", priority);
        return component;
    }

    private static KeyWrapper activeRsaKey() {
        KeyWrapper key = new KeyWrapper();
        key.setKid(WORKING);
        key.setUse(KeyUse.SIG);
        key.setAlgorithm(Algorithm.RS256);
        key.setStatus(KeyStatus.ACTIVE);
        return key;
    }

    private static void initConfig(Map<String, String> keysScope) {
        Config.init(new Config.ConfigProvider() {
            @Override
            public String getProvider(String spi) {
                return null;
            }

            @Override
            public String getDefaultProvider(String spi) {
                return null;
            }

            @Override
            public Config.Scope scope(String... scope) {
                boolean keys = scope.length == 1 && "keys".equals(scope[0]);
                return ScopeUtil.createScope(keys ? keysScope : new HashMap<>());
            }
        });
    }

    @SuppressWarnings("unchecked")
    private static <T> T stub(Class<T> type, java.lang.reflect.InvocationHandler handler) {
        return (T) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] { type }, handler);
    }
}
