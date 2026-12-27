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

package org.keycloak.models.sessions.infinispan;

import java.lang.reflect.Proxy;
import java.util.Collections;
import java.util.List;

import org.keycloak.models.KeycloakSession;
import org.keycloak.models.RealmModel;
import org.keycloak.models.UserProvider;
import org.keycloak.models.sessions.infinispan.entities.RemoteUserSessionEntity;
import org.keycloak.models.sessions.infinispan.util.SessionExpirationPredicates;

import org.junit.Assert;
import org.junit.Test;

public class ImmutableSessionTest {

    @Test
    public void testCopyOfRemoteWithEmptyEntities() {
        var result = ImmutableSession.copyOf(session(), List.of(), expiration(), null, 10);
        Assert.assertEquals(0, result.count());
    }

    @Test
    public void testCopyOfRemoteWithOnlyNullEntities() {
        List<RemoteUserSessionEntity> entities = Collections.singletonList(null);
        var result = ImmutableSession.copyOf(session(), entities, expiration(), null, 10);
        Assert.assertEquals(0, result.count());
    }

    private SessionExpirationPredicates expiration() {
        RealmModel realm = (RealmModel) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{RealmModel.class},
                (proxy, method, args) -> "getId".equals(method.getName()) ? "realm-id" : null);
        return new SessionExpirationPredicates(realm, false, System.currentTimeMillis());
    }

    private KeycloakSession session() {
        UserProvider users = (UserProvider) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{UserProvider.class},
                (proxy, method, args) -> null);
        return (KeycloakSession) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{KeycloakSession.class},
                (proxy, method, args) -> "users".equals(method.getName()) ? users : null);
    }
}
