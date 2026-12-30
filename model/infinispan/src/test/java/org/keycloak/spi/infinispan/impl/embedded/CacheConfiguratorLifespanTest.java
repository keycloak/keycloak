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

package org.keycloak.spi.infinispan.impl.embedded;

import java.lang.reflect.Proxy;
import java.util.concurrent.TimeUnit;

import org.keycloak.Config;

import org.infinispan.configuration.parsing.ConfigurationBuilderHolder;
import org.junit.Test;

import static org.keycloak.connections.infinispan.InfinispanConnectionProvider.AUTHORIZATION_CACHE_NAME;
import static org.keycloak.connections.infinispan.InfinispanConnectionProvider.CRL_CACHE_NAME;
import static org.keycloak.connections.infinispan.InfinispanConnectionProvider.KEYS_CACHE_NAME;
import static org.keycloak.connections.infinispan.InfinispanConnectionProvider.REALM_CACHE_NAME;
import static org.keycloak.connections.infinispan.InfinispanConnectionProvider.USER_CACHE_NAME;

import static org.junit.Assert.assertEquals;

public class CacheConfiguratorLifespanTest {

    @Test
    public void localCachesExpireByDefault() {
        var holder = new ConfigurationBuilderHolder();
        CacheConfigurator.applyDefaultConfiguration(holder, false);
        var emptyConfig = (Config.Scope) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{Config.Scope.class}, (proxy, method, args) -> null);

        CacheConfigurator.configureLocalCachesExpiration(holder, emptyConfig);

        for (var name : new String[]{AUTHORIZATION_CACHE_NAME, REALM_CACHE_NAME, USER_CACHE_NAME, KEYS_CACHE_NAME, CRL_CACHE_NAME}) {
            assertEquals(name, TimeUnit.HOURS.toMillis(1), holder.getNamedConfigurationBuilders().get(name).expiration().create().lifespan());
        }
    }

    @Test
    public void existingMaxIdleNotLowerThanLifespanIsCapped() {
        var holder = new ConfigurationBuilderHolder();
        CacheConfigurator.applyDefaultConfiguration(holder, false);
        holder.getNamedConfigurationBuilders().get(KEYS_CACHE_NAME).expiration().maxIdle(1, TimeUnit.HOURS);
        holder.getNamedConfigurationBuilders().get(REALM_CACHE_NAME).expiration().maxIdle(10, TimeUnit.MINUTES);
        var emptyConfig = (Config.Scope) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{Config.Scope.class}, (proxy, method, args) -> null);

        CacheConfigurator.configureLocalCachesExpiration(holder, emptyConfig);

        assertEquals(TimeUnit.HOURS.toMillis(1) - 1, holder.getNamedConfigurationBuilders().get(KEYS_CACHE_NAME).expiration().create().maxIdle());
        assertEquals(TimeUnit.MINUTES.toMillis(10), holder.getNamedConfigurationBuilders().get(REALM_CACHE_NAME).expiration().create().maxIdle());
        holder.getNamedConfigurationBuilders().get(KEYS_CACHE_NAME).build();
    }

    @Test
    public void oneMillisecondLifespanDisablesMaxIdle() {
        var holder = new ConfigurationBuilderHolder();
        CacheConfigurator.applyDefaultConfiguration(holder, false);
        holder.getNamedConfigurationBuilders().get(KEYS_CACHE_NAME).expiration().maxIdle(1, TimeUnit.HOURS);
        var oneMsConfig = (Config.Scope) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{Config.Scope.class},
                (proxy, method, args) -> "get".equals(method.getName()) && args.length == 1 ? "1ms" : null);

        CacheConfigurator.configureLocalCachesExpiration(holder, oneMsConfig);

        assertEquals(-1, holder.getNamedConfigurationBuilders().get(KEYS_CACHE_NAME).expiration().create().maxIdle());
        holder.getNamedConfigurationBuilders().get(KEYS_CACHE_NAME).build();
    }
}
