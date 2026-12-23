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
package org.keycloak.forms.login.freemarker;

import java.net.URI;

import org.junit.Assert;
import org.junit.Test;

/**
 * @author <a href="mailto:wangentong50@gmail.com">Entong Wang</a>
 */
public class FreeMarkerLoginFormsProviderTest {

    private static final URI BASE_URI = URI.create("http://localhost:8080/?client_id=test&tab_id=tab&client_data=data");
    private static final URI ACTION_URI = URI.create("http://localhost:8080/realms/test/login-actions/authenticate?execution=exec");

    @Test
    public void loginExpiredLocaleLinksUseActionUriOnBrokerLoginPath() {
        URI uri = FreeMarkerLoginFormsProvider.loginExpiredPageUriForLocale(BASE_URI,
                "realms/test/broker/github/login", ACTION_URI).build();
        Assert.assertEquals("/realms/test/login-actions/authenticate?client_id=test&tab_id=tab&client_data=data", uri.toString());
    }

    @Test
    public void loginExpiredLocaleLinksUseActionUriOnBrokerEndpointPath() {
        URI uri = FreeMarkerLoginFormsProvider.loginExpiredPageUriForLocale(BASE_URI,
                "realms/test/broker/github/endpoint", ACTION_URI).build();
        Assert.assertEquals("/realms/test/login-actions/authenticate?client_id=test&tab_id=tab&client_data=data", uri.toString());
    }

    @Test
    public void loginExpiredLocaleLinksKeepRequestPathOutsideBroker() {
        URI uri = FreeMarkerLoginFormsProvider.loginExpiredPageUriForLocale(BASE_URI,
                "realms/test/login-actions/authenticate", ACTION_URI).build();
        Assert.assertEquals("http://localhost:8080/realms/test/login-actions/authenticate?client_id=test&tab_id=tab&client_data=data",
                uri.toString());
    }

    @Test
    public void loginExpiredLocaleLinksKeepBrokerPathWithoutActionUri() {
        URI uri = FreeMarkerLoginFormsProvider.loginExpiredPageUriForLocale(BASE_URI,
                "realms/test/broker/github/login", null).build();
        Assert.assertEquals("http://localhost:8080/realms/test/broker/github/login?client_id=test&tab_id=tab&client_data=data",
                uri.toString());
    }

    @Test
    public void loginExpiredLocaleLinksKeepEncodedQueryParameters() {
        URI baseUri = URI.create("http://localhost:8080/?client_id=foo%26bar&tab_id=tab");
        URI uri = FreeMarkerLoginFormsProvider.loginExpiredPageUriForLocale(baseUri,
                "realms/test/broker/github/login", ACTION_URI).build();
        Assert.assertEquals("/realms/test/login-actions/authenticate?client_id=foo%26bar&tab_id=tab", uri.toString());
    }

    @Test
    public void brokerPathDetection() {
        Assert.assertTrue(FreeMarkerLoginFormsProvider.isIdentityProviderBrokerPath("realms/test/broker/github/login"));
        Assert.assertTrue(FreeMarkerLoginFormsProvider.isIdentityProviderBrokerPath("realms/test/broker/github/endpoint"));
        Assert.assertFalse(FreeMarkerLoginFormsProvider.isIdentityProviderBrokerPath("realms/broker/login-actions/authenticate"));
        Assert.assertFalse(FreeMarkerLoginFormsProvider.isIdentityProviderBrokerPath(null));
    }
}
