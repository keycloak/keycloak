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

package org.keycloak.tests.conformance.vci.haip.fapi2;

import java.util.List;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;

import org.keycloak.testframework.annotations.InjectRealm;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.conformance.runner.BrowserInteraction;
import org.keycloak.testframework.conformance.runner.ConformanceModuleResult;
import org.keycloak.testframework.conformance.runner.ConformanceModuleVariant;
import org.keycloak.testframework.conformance.runner.ConformanceResult;
import org.keycloak.testframework.realm.ManagedRealm;
import org.keycloak.tests.conformance.vci.AbstractVciConformanceTest;
import org.keycloak.tests.conformance.vci.haip.configs.HaipVciRealmConfig;
import org.keycloak.tests.conformance.vci.haip.configs.HaipVciServerConfig;

import com.fasterxml.jackson.databind.JsonNode;

import static org.keycloak.tests.conformance.vci.VciConformanceRealmUtil.CREDENTIAL_CONFIGURATION_ID;
import static org.keycloak.tests.conformance.vci.VciConformanceRealmUtil.SD_JWT_SCOPE;
import static org.keycloak.tests.conformance.vci.haip.configs.HaipVciRealmConfig.HAIP_PLAN;

@KeycloakIntegrationTest(config = HaipVciServerConfig.class)
public class IssuerFapi2LoginTest extends AbstractVciConformanceTest {

    private static final String HAPPY_FLOW = "fapi2-security-profile-final-happy-flow";

    private static final List<String> MODULES = List.of(
            HAPPY_FLOW,
            "fapi2-security-profile-final-ensure-authorization-request-without-state-success",
            "fapi2-security-profile-final-ensure-authorization-request-with-long-state",
            "fapi2-security-profile-final-access-token-type-header-case-sensitivity",
            "fapi2-security-profile-final-check-dpop-proof-nbf-exp",
            "fapi2-security-profile-final-ensure-dpopproof-with-iat-10seconds-before-succeeds",
            "fapi2-security-profile-final-ensure-dpopproof-with-iat-10seconds-after-succeeds",
            "fapi2-security-profile-final-ensure-dpopproof-at-par-endpoint-binding-success",
            "fapi2-security-profile-final-ensure-dpop-auth-code-binding-success",
            "fapi2-security-profile-final-ensure-mismatched-dpop-jkt-fails",
            "fapi2-security-profile-final-ensure-token-endpoint-fails-with-mismatched-dpop-proof-jkt",
            "fapi2-security-profile-final-ensure-token-endpoint-fails-with-mismatched-dpop-jkt",
            "fapi2-security-profile-final-dpop-negative-tests",
            "fapi2-security-profile-final-ensure-client-id-in-token-endpoint",
            "fapi2-security-profile-final-ensure-authorization-code-is-bound-to-client",
            "fapi2-security-profile-final-attempt-reuse-authorization-code-after-one-second",
            "fapi2-security-profile-final-ensure-token-endpoint-fails-with-expired-auth-code",
            "fapi2-security-profile-final-par-without-duplicate-parameters",
            "fapi2-security-profile-final-ensure-pkce-code-verifier-required",
            "fapi2-security-profile-final-incorrect-pkce-code-verifier-rejected",
            "fapi2-security-profile-final-ensure-response-type-code-idtoken-fails",
            "fapi2-security-profile-final-ensure-response-type-token-fails",
            "fapi2-security-profile-final-ensure-redirect-uri-in-authorization-request",
            "fapi2-security-profile-final-plain-fapi-tolerate-unregistered-redirect-uri",
            "fapi2-security-profile-final-ensure-different-state-inside-and-outside-request-object");

    @InjectRealm(config = HaipVciRealmConfig.class)
    ManagedRealm realm;

    @Override
    protected Stream<ConformanceModuleVariant> moduleVariants() {
        return discoverModuleVariants(HAIP_PLAN, walletInitiated(), MODULES,
                ConformanceResult.PASSED, BrowserInteraction.LOGIN);
    }

    @Override
    protected boolean matchesExpectedResult(ConformanceModuleVariant variant, ConformanceModuleResult result) {
        if (super.matchesExpectedResult(variant, result)) {
            return true;
        }
        if (!HAPPY_FLOW.equals(variant.name()) || variant.expectedResult() != ConformanceResult.PASSED
                || !result.finishedWith(ConformanceResult.WARNING) || result.logs() == null || !result.logs().isArray()) {
            return false;
        }

        // RFC 8414 permits omission from authorization server discovery. HAIP allows the wallet to use issuer metadata.
        List<JsonNode> issues = StreamSupport.stream(result.logs().spliterator(), false)
                .filter(log -> "WARNING".equals(log.path("result").asText()) || "FAILURE".equals(log.path("result").asText()))
                .toList();
        boolean accepted = issues.size() == 1 && isCredentialScopeDiscoveryWarning(issues.getFirst())
                && StreamSupport.stream(result.logs().spliterator(), false).anyMatch(IssuerFapi2LoginTest::issuerAdvertisesCredentialScope);
        if (accepted) {
            // Passing tests suppress framework logs, so print the accepted warning alongside retry notices.
            System.out.println("[conformance warning] " + variant.name() + ": " + SD_JWT_SCOPE
                    + " is advertised in credential issuer metadata and omitted from scopes_supported");
        }
        return accepted;
    }

    private static boolean isCredentialScopeDiscoveryWarning(JsonNode log) {
        JsonNode missing = log.path("missing");
        return "WARNING".equals(log.path("result").asText())
                && "CheckDiscEndpointScopesSupportedContainsRequestedScopes".equals(log.path("src").asText())
                && missing.isArray() && missing.size() == 1 && SD_JWT_SCOPE.equals(missing.path(0).asText());
    }

    private static boolean issuerAdvertisesCredentialScope(JsonNode log) {
        return "SUCCESS".equals(log.path("result").asText())
                && "VCIEnsureScopePresentInCredentialConfigurationForHaip".equals(log.path("src").asText())
                && CREDENTIAL_CONFIGURATION_ID.equals(log.path("credential_configuration_id").asText())
                && SD_JWT_SCOPE.equals(log.path("scope").asText());
    }
}
