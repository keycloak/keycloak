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

package org.keycloak.storage.adapter;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;

import org.keycloak.models.KeycloakSession;
import org.keycloak.models.RealmModel;
import org.keycloak.storage.ReadOnlyException;

import org.junit.Assert;
import org.junit.Test;

public class InMemoryUserAdapterTest {

    @Test
    public void readonlyAdapterRejectsLastSuccessfulAuthenticationWithoutTouchingStorage() {
        List<String> sessionCalls = new ArrayList<>();
        KeycloakSession session = proxy(KeycloakSession.class, sessionCalls);
        InMemoryUserAdapter user = new InMemoryUserAdapter(session, proxy(RealmModel.class, new ArrayList<>()), "user-id");
        user.setReadonly(true);

        Assert.assertThrows(ReadOnlyException.class, () -> user.setLastSuccessfulAuthentication(1234L));
        Assert.assertThrows(ReadOnlyException.class, () -> user.setLastSuccessfulAuthentication(null));
        Assert.assertTrue("a rejected write must not reach the federated storage", sessionCalls.isEmpty());
    }

    @SuppressWarnings("unchecked")
    private static <T> T proxy(Class<T> type, List<String> calls) {
        return (T) Proxy.newProxyInstance(InMemoryUserAdapterTest.class.getClassLoader(), new Class<?>[] { type },
                (proxy, method, args) -> {
                    calls.add(method.getName());
                    return null;
                });
    }
}
