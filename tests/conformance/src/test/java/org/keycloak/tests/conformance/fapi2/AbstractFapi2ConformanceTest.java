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


package org.keycloak.tests.conformance.fapi2;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

import org.keycloak.testframework.conformance.ConformanceResourceServer;
import org.keycloak.testframework.conformance.OpenIdConformanceServer;
import org.keycloak.testframework.conformance.annotations.InjectConformanceResourceServer;
import org.keycloak.testframework.conformance.runner.BrowserInteraction;
import org.keycloak.testframework.conformance.runner.ConformanceModuleVariant;
import org.keycloak.testframework.conformance.runner.ConformanceResult;
import org.keycloak.tests.conformance.AbstractConformanceTest;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * Baseline for the FAPI 2.0 conformance tests against Keycloak as the authorization server. A test runs the modules
 * of a plan for one {@link Fapi2Profile}, which selects the client authentication, sender constraining and OpenID
 * variants.
 *
 * The suite calls the {@link ConformanceResourceServer} of the test framework as the resource endpoint.
 */
public abstract class AbstractFapi2ConformanceTest extends AbstractConformanceTest {

    public static final String FAPI2_SECURITY_PROFILE_PLAN = "fapi2-security-profile-final-test-plan";
    public static final String FAPI2_MESSAGE_SIGNING_PLAN = "fapi2-message-signing-final-test-plan";

    @InjectConformanceResourceServer
    protected ConformanceResourceServer resourceServer;

    protected abstract String plan();

    protected abstract Fapi2Profile profile();

    /**
     * The realm a module runs against, as some modules need a dedicated realm configuration.
     */
    protected abstract String realm(String moduleName);

    protected Map<String, String> planVariant() {
        return profile().planVariant();
    }

    /**
     * Discovers the variant combinations of the named modules, which share the expected result and browser
     * interaction. Test classes concatenate several groups when the modules need different interactions.
     */
    protected Stream<ConformanceModuleVariant> modules(ConformanceResult expectedResult,
            BrowserInteraction browserInteraction, List<String> names) {
        return discoverModuleVariants(plan(), planVariant(), names, expectedResult, browserInteraction);
    }

    /**
     * The names of the modules of the plan for the profile of this test.
     */
    protected Set<String> planModules() {
        ConformanceModuleVariant template = new ConformanceModuleVariant(plan(), planVariant(), "", Map.of(),
                ConformanceResult.PASSED, BrowserInteraction.NONE);
        return OpenIdConformanceServer.instance().client().planModules(plan(), planVariant(), suiteConfig(template));
    }

    @Override
    protected JsonNode suiteConfig(ConformanceModuleVariant module) {
        return Fapi2SuiteConfig.create(OpenIdConformanceServer.KEYCLOAK_BASE_URI, profile(), realm(module.name()),
                module.browserInteraction()).toJson();
    }
}
