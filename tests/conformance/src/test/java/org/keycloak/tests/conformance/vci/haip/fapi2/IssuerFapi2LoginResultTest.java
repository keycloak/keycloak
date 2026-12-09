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

import java.util.Map;

import org.keycloak.testframework.conformance.runner.ConformanceModuleResult;
import org.keycloak.testframework.conformance.runner.ConformanceModuleVariant;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class IssuerFapi2LoginResultTest {

    private static final String HAPPY_FLOW = "fapi2-security-profile-final-happy-flow";
    private static final String SCOPE = "conformance_sd_jwt_vc";

    @Test
    void acceptsDiscoveryWarningWhenCredentialIssuerAdvertisesTheScope() {
        assertTrue(matches(HAPPY_FLOW, "WARNING", advertisedScope(), discoveryWarning(SCOPE)));
    }

    @Test
    void requiresProofThatTheCredentialIssuerAdvertisesTheScope() {
        assertFalse(matches(HAPPY_FLOW, "WARNING", discoveryWarning(SCOPE)));
        assertFalse(matches(HAPPY_FLOW, "WARNING", advertisedScope().put("scope", "another-scope"), discoveryWarning(SCOPE)));
        assertFalse(matches(HAPPY_FLOW, "WARNING",
                advertisedScope().put("credential_configuration_id", "another-configuration"), discoveryWarning(SCOPE)));
    }

    @Test
    void rejectsOtherWarningsAndFailures() {
        var unrelatedWarning = JsonNodeFactory.instance.objectNode().put("result", "WARNING").put("src", "OtherCondition");
        assertFalse(matches(HAPPY_FLOW, "WARNING", advertisedScope(), discoveryWarning(SCOPE), unrelatedWarning));
        assertFalse(matches(HAPPY_FLOW, "WARNING", advertisedScope(), unrelatedWarning));
        assertFalse(matches(HAPPY_FLOW, "WARNING", advertisedScope(), discoveryWarning(SCOPE, "another-scope")));
        assertFalse(matches(HAPPY_FLOW, "WARNING", advertisedScope(), discoveryWarning(SCOPE),
                JsonNodeFactory.instance.objectNode().put("result", "FAILURE")));
        assertFalse(matches(HAPPY_FLOW, "FAILED", advertisedScope(), discoveryWarning(SCOPE)));
    }

    @Test
    void leavesOtherModulesStrict() {
        assertFalse(matches("another-module", "WARNING", advertisedScope(), discoveryWarning(SCOPE)));
        assertTrue(matches("another-module", "PASSED"));
    }

    private static ObjectNode advertisedScope() {
        return JsonNodeFactory.instance.objectNode()
                .put("result", "SUCCESS")
                .put("src", "VCIEnsureScopePresentInCredentialConfigurationForHaip")
                .put("credential_configuration_id", SCOPE)
                .put("scope", SCOPE);
    }

    private static ObjectNode discoveryWarning(String... scopes) {
        var warning = JsonNodeFactory.instance.objectNode()
                .put("result", "WARNING")
                .put("src", "CheckDiscEndpointScopesSupportedContainsRequestedScopes");
        var missing = warning.putArray("missing");
        for (String scope : scopes) {
            missing.add(scope);
        }
        return warning;
    }

    private static boolean matches(String module, String status, ObjectNode... entries) {
        var variant = new ConformanceModuleVariant("plan", Map.of(), module, Map.of());
        var logs = JsonNodeFactory.instance.arrayNode();
        for (var entry : entries) {
            logs.add(entry);
        }
        var result = new ConformanceModuleResult("plan", Map.of(), module, Map.of(), "plan-id", "module-id", "FINISHED", status, logs);
        return new IssuerFapi2LoginTest().matchesExpectedResult(variant, result);
    }
}
