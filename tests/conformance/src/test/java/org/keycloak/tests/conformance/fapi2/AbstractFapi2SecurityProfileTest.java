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
import java.util.TreeSet;
import java.util.stream.Stream;

import org.keycloak.testframework.annotations.InjectRealm;
import org.keycloak.testframework.conformance.runner.BrowserInteraction;
import org.keycloak.testframework.conformance.runner.ConformanceModuleVariant;
import org.keycloak.testframework.conformance.runner.ConformanceResult;
import org.keycloak.testframework.realm.ManagedRealm;
import org.keycloak.tests.conformance.fapi2.configs.Fapi2ConsentRequiredRealmConfig;
import org.keycloak.tests.conformance.fapi2.configs.Fapi2SecurityProfileRealmConfig;
import org.keycloak.tests.conformance.fapi2.configs.Fapi2ShortParRequestUriLifespanRealmConfig;

/**
 * Runs the FAPI 2.0 Security Profile plan for one {@link Fapi2Profile}. The plan pins unsigned (PAR) authorization
 * requests and plain authorization responses, so only the profile, client authentication, sender constraining and
 * OpenID variants are selected.
 *
 * The modules are grouped by the browser interaction they need and the result they are expected to finish with. Every
 * profile runs the modules of its plan, a subset of these groups; a module of the plan that no group lists fails the
 * test, so that a new module of the suite is not left out unnoticed.
 */
public abstract class AbstractFapi2SecurityProfileTest extends AbstractFapi2ConformanceTest {

    private static final String PREFIX = "fapi2-security-profile-final-";

    private static final String EXPIRED_REQUEST_URI = PREFIX + "par-attempt-to-use-expired-request_uri";
    private static final String USER_REJECTS_AUTHENTICATION = PREFIX + "user-rejects-authentication";

    // Modules needing a dedicated realm, the others run against the Fapi2SecurityProfileRealmConfig realm
    private static final Map<String, String> MODULE_REALMS = Map.of(
            EXPIRED_REQUEST_URI, Fapi2ShortParRequestUriLifespanRealmConfig.REALM,
            USER_REJECTS_AUTHENTICATION, Fapi2ConsentRequiredRealmConfig.REALM);

    private static final List<ModuleGroup> MODULE_GROUPS = List.of(
            // Rejected before the authorization endpoint is visited, or not using the browser at all
            new ModuleGroup(ConformanceResult.PASSED, BrowserInteraction.NONE,
                    "discovery-end-point-verification",
                    "par-authorization-request-containing-request_uri-form-param",
                    "par-attempt-invalid-http-method",
                    "ensure-request-object-without-redirect-uri-fails",
                    "ensure-invalid-client-assertions-fail"),
            // Rejected at the authorization endpoint with an error redirected to the callback
            new ModuleGroup(ConformanceResult.PASSED, BrowserInteraction.ERROR_CALLBACK,
                    "par-ensure-pkce-required",
                    "par-plain-pkce-rejected"),
            new ModuleGroup(ConformanceResult.PASSED, BrowserInteraction.LOGIN,
                    "happy-flow",
                    "plain-fapi-tolerate-unregistered-redirect-uri",
                    "ensure-redirect-uri-in-authorization-request",
                    "ensure-response-type-code-idtoken-fails",
                    "ensure-response-type-token-fails",
                    "ensure-authorization-request-without-state-success",
                    "ensure-authorization-request-without-nonce-success",
                    "ensure-authorization-request-with-64-char-nonce-success",
                    "ensure-authorization-request-with-long-nonce",
                    "ensure-authorization-request-with-long-state",
                    "ensure-different-nonce-inside-and-outside-request-object",
                    "ensure-different-state-inside-and-outside-request-object",
                    "ensure-other-scope-order-succeeds",
                    "access-token-type-header-case-sensitivity",
                    "ensure-client-id-in-token-endpoint",
                    "ensure-holder-of-key-required",
                    "ensure-authorization-code-is-bound-to-client",
                    "ensure-token-endpoint-fails-with-expired-auth-code",
                    "attempt-reuse-authorization-code-after-one-second",
                    "ensure-pkce-code-verifier-required",
                    "incorrect-pkce-code-verifier-rejected",
                    "refresh-token",
                    "par-without-duplicate-parameters",
                    // private_key_jwt
                    "ensure-client-assertion-in-token-endpoint",
                    "ensure-client-assertion-with-exp-is-5-minutes-in-past-fails",
                    "ensure-client-assertion-with-wrong-aud-fails",
                    "ensure-client-assertion-with-no-sub-fails",
                    // DPoP
                    "check-dpop-proof-nbf-exp",
                    "ensure-dpopproof-with-iat-10seconds-before-succeeds",
                    "ensure-dpopproof-with-iat-10seconds-after-succeeds",
                    "ensure-dpopproof-at-par-endpoint-binding-success",
                    "ensure-dpop-auth-code-binding-success",
                    "ensure-mismatched-dpop-jkt-fails",
                    "ensure-token-endpoint-fails-with-mismatched-dpop-proof-jkt",
                    "ensure-token-endpoint-fails-with-mismatched-dpop-jkt",
                    // Passes as the conformance resource server rejects DPoP proofs signed with RS256, which
                    // Keycloak's DPoP proof validation accepts, see ConformanceResourceServer of the test framework
                    "dpop-negative-tests",
                    // OpenID Connect: passes as the script based ID token mapper of the realm removes the claims
                    // Keycloak always adds and the suite warns about (typ, sid), see Fapi2RealmUtil
                    "test-claims-parameter-identity-claims"),
new ModuleGroup(ConformanceResult.SKIPPED, BrowserInteraction.NONE,
                    // The clients sign with ES256 keys, so the suite cannot create the RS256 client assertion
                    "ensure-signed-client-assertion-with-RS256-fails",
                    // Keycloak's mtls_endpoint_aliases are its regular endpoints, so there is no separate token endpoint
                    "ensure-holder-of-key-required-at-non-alias-token-endpoint"),
            // The first authorization only loads the login page, so the request_uri stays valid for the second
            new ModuleGroup(ConformanceResult.PASSED, BrowserInteraction.LOGIN_ON_SECOND_VISIT,
                    "par-ensure-reused-request-uri-prior-to-auth-completion-succeeds"),
            // Keycloak renders its error page on the second authorization, which the suite snapshots for review
            new ModuleGroup(ConformanceResult.REVIEW,
                    BrowserInteraction.loginThenErrorPageOnSecondVisit("PAR not found, not issued or used multiple times."),
                    "par-attempt-reuse-request_uri"),
            // Keycloak renders its error page, which the suite snapshots for review
            new ModuleGroup(ConformanceResult.REVIEW, BrowserInteraction.errorPage("Invalid Request"),
                    "par-attempt-to-use-request_uri-for-different-client",
                    "par-attempt-to-use-expired-request_uri"),
            new ModuleGroup(ConformanceResult.REVIEW, BrowserInteraction.errorPage("PAR request did not include query parameter"),
                    "state-only-outside-request-object-not-used"),
            new ModuleGroup(ConformanceResult.REVIEW, BrowserInteraction.errorPage("PAR request_uri not included."),
                    "ensure-unsigned-authorization-request-without-using-par-fails"),
            // The realm requires consent, which the user denies
            new ModuleGroup(ConformanceResult.PASSED, BrowserInteraction.DENY_CONSENT,
                    "user-rejects-authentication"));

    @InjectRealm(config = Fapi2SecurityProfileRealmConfig.class)
    ManagedRealm realm;

    @InjectRealm(ref = "short-par-request-uri-lifespan", config = Fapi2ShortParRequestUriLifespanRealmConfig.class)
    ManagedRealm shortParRequestUriLifespanRealm;

    @InjectRealm(ref = "consent-required", config = Fapi2ConsentRequiredRealmConfig.class)
    ManagedRealm consentRequiredRealm;

    @Override
    protected String plan() {
        return FAPI2_SECURITY_PROFILE_PLAN;
    }

    @Override
    protected String realm(String moduleName) {
        return MODULE_REALMS.getOrDefault(moduleName, Fapi2SecurityProfileRealmConfig.REALM);
    }

    @Override
    protected Stream<ConformanceModuleVariant> moduleVariants() {
        Set<String> planModules = planModules();
        Set<String> unexpected = new TreeSet<>(planModules);
        MODULE_GROUPS.forEach(group -> unexpected.removeAll(group.names()));
        if (!unexpected.isEmpty()) {
            throw new IllegalStateException("No expected result for the modules " + unexpected + " of the "
                    + profile().displayName() + " plan");
        }
        return MODULE_GROUPS.stream().flatMap(group -> {
            List<String> names = group.names().stream().filter(planModules::contains).toList();
            return names.isEmpty() ? Stream.empty() : modules(group.expectedResult(), group.browserInteraction(), names);
        });
    }

    private record ModuleGroup(ConformanceResult expectedResult, BrowserInteraction browserInteraction,
            List<String> names) {

        ModuleGroup(ConformanceResult expectedResult, BrowserInteraction browserInteraction, String... names) {
            this(expectedResult, browserInteraction, Stream.of(names).map(name -> PREFIX + name).toList());
        }
    }
}
