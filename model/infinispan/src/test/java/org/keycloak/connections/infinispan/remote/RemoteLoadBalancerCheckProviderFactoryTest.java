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

package org.keycloak.connections.infinispan.remote;

import java.lang.reflect.Proxy;

import org.keycloak.common.Profile;
import org.keycloak.common.profile.CommaSeparatedListProfileConfigResolver;
import org.keycloak.connections.infinispan.InfinispanConnectionProvider;
import org.keycloak.health.LoadBalancerCheckProvider;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.KeycloakSessionFactory;

import org.infinispan.configuration.cache.ConfigurationBuilder;
import org.infinispan.manager.DefaultCacheManager;
import org.junit.After;
import org.junit.Test;

import static org.keycloak.connections.infinispan.InfinispanConnectionProvider.LOCAL_CACHE_NAMES;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class RemoteLoadBalancerCheckProviderFactoryTest {

    @After
    public void resetProfile() {
        Profile.configure(new CommaSeparatedListProfileConfigResolver(null, null));
    }

    @Test
    public void isSupportedForStatelessMode() {
        Profile.configure(new CommaSeparatedListProfileConfigResolver(null, null));
        var factory = new RemoteLoadBalancerCheckProviderFactory();
        assertFalse(factory.isSupported(null));

        Profile.configure(new CommaSeparatedListProfileConfigResolver("stateless", null));
        assertTrue(factory.isSupported(null));
    }

    @Test
    public void statelessModeChecksEmbeddedCachesWithoutRemoteCaches() throws Exception {
        Profile.configure(new CommaSeparatedListProfileConfigResolver("stateless", null));

        try (DefaultCacheManager cacheManager = new DefaultCacheManager()) {
            for (String name : LOCAL_CACHE_NAMES) {
                cacheManager.defineConfiguration(name, new ConfigurationBuilder().build());
                cacheManager.getCache(name);
            }

            InfinispanConnectionProvider connectionProvider = (InfinispanConnectionProvider) Proxy.newProxyInstance(
                    getClass().getClassLoader(), new Class<?>[]{InfinispanConnectionProvider.class},
                    (proxy, method, args) -> {
                        switch (method.getName()) {
                            case "getCache":
                                return cacheManager.getCache((String) args[0], (Boolean) args[1]);
                            case "getRemoteCache":
                                throw new AssertionError("Remote caches must not be checked in stateless mode");
                            case "getScheduledExecutor":
                                throw new AssertionError("No scheduled remote cache check needed in stateless mode");
                            default:
                                return null;
                        }
                    });

            KeycloakSession session = (KeycloakSession) Proxy.newProxyInstance(
                    getClass().getClassLoader(), new Class<?>[]{KeycloakSession.class},
                    (proxy, method, args) -> method.getName().equals("getProvider") ? connectionProvider : null);

            KeycloakSessionFactory sessionFactory = (KeycloakSessionFactory) Proxy.newProxyInstance(
                    getClass().getClassLoader(), new Class<?>[]{KeycloakSessionFactory.class},
                    (proxy, method, args) -> method.getName().equals("create") ? session : null);

            var factory = new RemoteLoadBalancerCheckProviderFactory();
            try {
                factory.postInit(sessionFactory);
                LoadBalancerCheckProvider check = factory.create(session);
                assertFalse(check.isDown());

                cacheManager.getCache(LOCAL_CACHE_NAMES[0]).stop();
                assertTrue(check.isDown());
            } finally {
                factory.close();
            }
        }
    }
}
