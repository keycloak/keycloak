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
package org.keycloak.broker.provider;

import org.junit.Test;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;

public class IdentityProviderReauthenticationTest {

    @Test
    public void testMinimumClockSkew() {
        assertThat(IdentityProviderReauthentication.isAuthenticatedBefore(990, 1000, 0), is(false));
        assertThat(IdentityProviderReauthentication.isAuthenticatedBefore(989, 1000, 0), is(true));
        assertThat(IdentityProviderReauthentication.isAuthenticatedBefore(989, 1000, 5), is(true));
    }

    @Test
    public void testAllowedClockSkew() {
        assertThat(IdentityProviderReauthentication.isAuthenticatedBefore(940, 1000, 60), is(false));
        assertThat(IdentityProviderReauthentication.isAuthenticatedBefore(939, 1000, 60), is(true));
    }
}
