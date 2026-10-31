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

package org.keycloak.tests.conformance.oidclogout;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.keycloak.admin.client.resource.ClientsResource;
import org.keycloak.protocol.oidc.OIDCConfigAttributes;
import org.keycloak.representations.idm.ClientRepresentation;
import org.keycloak.tests.conformance.oidc.AbstractOidcConformanceTest;
import org.keycloak.tests.conformance.oidc.configs.OidcRealmConfig;

import org.jboss.logging.Logger;

/**
 * Baseline for the OpenID Connect logout certification plans, which run with discovery, static clients and the
 * authorization code flow.
 */
public abstract class AbstractOidcLogoutConformanceTest extends AbstractOidcConformanceTest {

    public static final String RP_INITIATED_LOGOUT_PLAN = "oidcc-rp-initiated-logout-certification-test-plan";
    public static final String FRONTCHANNEL_LOGOUT_PLAN = "oidcc-frontchannel-rp-initiated-logout-certification-test-plan";
    public static final String BACKCHANNEL_LOGOUT_PLAN = "oidcc-backchannel-rp-initiated-logout-certification-test-plan";
    public static final String SESSION_MANAGEMENT_PLAN = "oidcc-session-management-certification-test-plan";

    private static final Logger LOGGER = Logger.getLogger(AbstractOidcLogoutConformanceTest.class);

    private static final List<String> LOGOUT_URI_ATTRIBUTES = List.of(
            OIDCConfigAttributes.POST_LOGOUT_REDIRECT_URIS,
            OIDCConfigAttributes.FRONT_CHANNEL_LOGOUT_URI,
            OIDCConfigAttributes.BACKCHANNEL_LOGOUT_URL);

    // The logout plans pin discovery themselves, but not the response type
    @Override
    protected Map<String, String> planVariant() {
        return Map.of(
                "client_registration", "static_client",
                "response_type", "code");
    }

    /**
     * Like the callback, points the logout URIs the realm registers on the static clients, i.e. the
     * post_logout_redirect_uri and the front- or back-channel logout URI, to the run's alias, as the suite routes them
     * by the alias as well. The restore of a client's attributes is registered before they are updated, and if an
     * update fails, what was already done is undone, as the attempt then gets no cleanup to run.
     */
    @Override
    protected Runnable aliasCreated(String alias) {
        // Undone in reverse order: the logout URIs first, then the callback
        Deque<Runnable> undo = new ArrayDeque<>();
        Runnable cleanup = () -> undo.forEach(AbstractOidcLogoutConformanceTest::runCleanup);
        undo.push(super.aliasCreated(alias));
        try {
            for (String clientId : List.of(OidcRealmConfig.CLIENT, OidcRealmConfig.CLIENT2)) {
                ClientRepresentation client = clients().findByClientId(clientId).get(0);
                Map<String, String> registered = client.getAttributes() == null ? Map.of() : client.getAttributes();
                undo.push(() -> setAttributes(clientId, registered));
                setAttributes(client, withAlias(registered, alias));
            }
        } catch (RuntimeException e) {
            cleanup.run();
            throw e;
        }
        return cleanup;
    }

    private static void runCleanup(Runnable cleanup) {
        try {
            cleanup.run();
        } catch (RuntimeException e) {
            // Formatted upfront, as the test framework log filter replays buffered records without their parameters
            LOGGER.warn("Failed to restore a client after a conformance module run: " + e);
        }
    }

    private static Map<String, String> withAlias(Map<String, String> attributes, String alias) {
        Map<String, String> updated = new HashMap<>(attributes);
        LOGOUT_URI_ATTRIBUTES.forEach(attribute -> updated.computeIfPresent(attribute,
                (name, uri) -> uri.replaceFirst("/test/a/[^/]+/", "/test/a/" + alias + "/")));
        return updated;
    }

    private ClientsResource clients() {
        return adminClient.realm(OidcRealmConfig.REALM).clients();
    }

    private void setAttributes(String clientId, Map<String, String> attributes) {
        setAttributes(clients().findByClientId(clientId).get(0), attributes);
    }

    private void setAttributes(ClientRepresentation client, Map<String, String> attributes) {
        client.setAttributes(attributes);
        clients().get(client.getId()).update(client);
    }
}
