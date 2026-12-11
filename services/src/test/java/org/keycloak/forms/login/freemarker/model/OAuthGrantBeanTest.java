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

package org.keycloak.forms.login.freemarker.model;

import java.lang.reflect.Proxy;
import java.util.List;

import org.keycloak.models.ClientModel;
import org.keycloak.rar.AuthorizationDetails;
import org.keycloak.rar.AuthorizationRequestSource;

import org.junit.Assert;
import org.junit.Test;

public class OAuthGrantBeanTest {

    @Test
    public void usesConsentScreenTextParameterAttribute() {
        ClientModel client = client("${cimdClientHostname}", "client.example.com");
        AuthorizationDetails details = new AuthorizationDetails(client, AuthorizationRequestSource.SCOPE, null);

        OAuthGrantBean bean = new OAuthGrantBean("code", client, List.of(details));

        Assert.assertEquals("client.example.com", bean.getClientScopesRequested().get(0).getParameterizedScopeParameter());
    }

    private ClientModel client(String consentScreenText, String consentScreenTextParameter) {
        return (ClientModel) Proxy.newProxyInstance(OAuthGrantBeanTest.class.getClassLoader(), new Class<?>[]{ClientModel.class},
                (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "getConsentScreenText":
                            return consentScreenText;
                        case "getAttribute":
                            return "consent.screen.text.parameter".equals(args[0]) ? consentScreenTextParameter : null;
                        case "isParameterizedScope":
                            return false;
                        case "getClientId":
                            return "https://client.example.com/metadata";
                        default:
                            return null;
                    }
                });
    }
}
