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
package org.keycloak.services.clientpolicy.executor;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;

import jakarta.ws.rs.HttpMethod;
import jakarta.ws.rs.core.MultivaluedHashMap;

import org.keycloak.OAuth2Constants;
import org.keycloak.http.HttpRequest;
import org.keycloak.models.KeycloakContext;
import org.keycloak.models.KeycloakSession;
import org.keycloak.services.clientpolicy.ClientPolicyException;
import org.keycloak.services.clientpolicy.context.LogoutRequestContext;

import org.junit.Test;

import static org.junit.Assert.assertThrows;

public class SecureLogoutExecutorTest {
    @Test
    public void browserGetLogoutIsRejected() {
        assertThrows(ClientPolicyException.class,
                () -> executor(false, HttpMethod.GET).executeOnEvent(new LogoutRequestContext(null)));
    }

    @Test
    public void browserPostLogoutIsRejected() {
        assertThrows(ClientPolicyException.class,
                () -> executor(false, HttpMethod.POST).executeOnEvent(new LogoutRequestContext(null)));
    }

    @Test
    public void authenticatedTokenLogoutRemainsAllowed() throws Exception {
        var form = new MultivaluedHashMap<String, String>();
        form.putSingle(OAuth2Constants.REFRESH_TOKEN, "refresh-token");
        executor(false, HttpMethod.POST).executeOnEvent(new LogoutRequestContext(null, form));
    }

    @Test
    public void explicitlyAllowedBrowserLogoutRemainsAllowed() throws Exception {
        executor(true, HttpMethod.GET).executeOnEvent(new LogoutRequestContext(null));
        executor(true, HttpMethod.POST).executeOnEvent(new LogoutRequestContext(null));
    }

    private SecureLogoutExecutor executor(boolean allow, String httpMethod) {
        HttpRequest request = proxy(HttpRequest.class, (object, method, args) -> switch (method.getName()) {
            case "getHttpMethod" -> httpMethod;
            default -> throw new UnsupportedOperationException(method.getName());
        });
        KeycloakContext context = proxy(KeycloakContext.class, (object, method, args) -> switch (method.getName()) {
            case "getHttpRequest" -> request;
            default -> throw new UnsupportedOperationException(method.getName());
        });
        KeycloakSession session = proxy(KeycloakSession.class, (object, method, args) -> switch (method.getName()) {
            case "getContext" -> context;
            default -> throw new UnsupportedOperationException(method.getName());
        });
        var executor = new SecureLogoutExecutor(session);
        var configuration = new SecureLogoutExecutor.Configuration();
        configuration.setAllowFrontChannelLogout(allow);
        executor.setupConfiguration(configuration);
        return executor;
    }

    private static <T> T proxy(Class<T> type, InvocationHandler handler) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, handler));
    }
}
