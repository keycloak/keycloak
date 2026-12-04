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
package org.keycloak.migration.migrators;

import java.util.Set;

/**
 * Client registration policies that no longer exist because the OpenID Connect provider is the only
 * built-in Dynamic Client Registration provider. Stored components and imported realm components with
 * these provider IDs are dropped.
 */
public final class RetiredClientRegistrationPolicies {

    public static final String CLIENT_REGISTRATION_POLICY =
            "org.keycloak.services.clientregistration.policy.ClientRegistrationPolicy";

    private static final Set<String> RETIRED_PROVIDER_IDS = Set.of("default-roles", "allowed-protocol-mappers");

    private RetiredClientRegistrationPolicies() {
    }

    public static boolean isRetired(String providerType, String providerId) {
        return CLIENT_REGISTRATION_POLICY.equals(providerType) && RETIRED_PROVIDER_IDS.contains(providerId);
    }
}
