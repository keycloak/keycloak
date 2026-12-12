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

package org.keycloak.authentication.requiredactions;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import com.webauthn4j.data.client.Origin;
import com.webauthn4j.data.client.challenge.DefaultChallenge;
import com.webauthn4j.server.ServerProperty;

import org.junit.jupiter.api.Test;
import org.keycloak.models.WebAuthnPolicy;

class WebAuthnRegisterTest {

    @Test
    void configuredExtraOriginsAreAllowedAsTopOrigins() {
        WebAuthnPolicy policy = new WebAuthnPolicy();
        policy.setExtraOrigins(List.of("https://app.example.com"));

        Origin requestOrigin = new Origin("https://login.example.com");
        Origin topOrigin = new Origin("https://app.example.com");

        ServerProperty serverProperty = WebAuthnRegister.createServerProperty(
                policy, requestOrigin, "example.com", new DefaultChallenge(new byte[]{1, 2, 3}));

        assertTrue(serverProperty.getOriginPredicate().test(requestOrigin));
        assertTrue(serverProperty.getOriginPredicate().test(topOrigin));

        assertNotNull(serverProperty.getTopOriginPredicate());
        assertTrue(serverProperty.getTopOriginPredicate().test(topOrigin));
        assertFalse(serverProperty.getTopOriginPredicate().test(requestOrigin));
    }

    @Test
    void crossOriginIsRejectedWithoutConfiguredExtraOrigins() {
        WebAuthnPolicy policy = new WebAuthnPolicy();
        policy.setExtraOrigins(List.of());

        ServerProperty serverProperty = WebAuthnRegister.createServerProperty(
                policy, new Origin("https://login.example.com"), "example.com",
                new DefaultChallenge(new byte[]{1, 2, 3}));

        assertNull(serverProperty.getTopOriginPredicate());
    }
}
