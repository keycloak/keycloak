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

package org.keycloak.tests.admin;

import java.util.HashMap;
import java.util.Map;

import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.core.Response;

import org.keycloak.admin.client.Keycloak;
import org.keycloak.admin.client.resource.RealmResource;
import org.keycloak.representations.idm.RealmRepresentation;
import org.keycloak.testframework.annotations.InjectAdminClient;
import org.keycloak.testframework.annotations.InjectRealm;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.realm.ManagedRealm;
import org.keycloak.testframework.server.KeycloakServerConfigBuilder;
import org.keycloak.tests.common.CustomProvidersServerConfig;
import org.keycloak.tests.providers.emailsender.RecordingEmailSenderProvider;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/**
 * Tests that an {@code emailSender} provider that is not part of the server is selected with
 * {@code --spi-email-sender--provider}, receives the email configuration of the realm and is asked to validate it.
 */
@KeycloakIntegrationTest(config = CustomEmailSenderTest.RecordingEmailSenderServerConfig.class)
public class CustomEmailSenderTest {

    @InjectRealm(config = SMTPConnectionTest.SMTPRealmWithClientAndUser.class)
    private ManagedRealm managedRealm;

    @InjectAdminClient(mode = InjectAdminClient.Mode.MANAGED_REALM, client = "myclient", user = "myadmin")
    private Keycloak adminClient;

    @Test
    public void testRealmEmailIsSentByCustomProvider() {
        RealmResource realm = adminClient.realms().realm(managedRealm.getName());

        Map<String, String> config = new HashMap<>();
        config.put(RecordingEmailSenderProvider.CONFIG_KEY, "value-for-the-provider");
        try (Response response = realm.testSMTPConnection(config)) {
            Assertions.assertEquals(Response.Status.NO_CONTENT.getStatusCode(), response.getStatus());
        }

        // the SMTP test email goes to the logged in administrator; the setting reaches the provider untouched
        String lastEmail = realm.toRepresentation().getAttributesOrEmpty().get(RecordingEmailSenderProvider.LAST_EMAIL_ATTRIBUTE);
        Assertions.assertNotNull(lastEmail, "The custom email sender was not used");
        Assertions.assertTrue(lastEmail.startsWith("value-for-the-provider|admin@localhost|"), lastEmail);
    }

    @Test
    public void testRealmEmailSettingsAreValidatedByCustomProvider() {
        RealmResource realm = adminClient.realms().realm(managedRealm.getName());
        RealmRepresentation rep = realm.toRepresentation();

        Map<String, String> config = new HashMap<>();
        config.put(RecordingEmailSenderProvider.CONFIG_REJECT, "true");
        rep.setSmtpServer(config);

        BadRequestException e = Assertions.assertThrows(BadRequestException.class, () -> realm.update(rep));
        Assertions.assertTrue(e.getResponse().readEntity(String.class).contains("Rejected by the recording email sender"));

        config.put(RecordingEmailSenderProvider.CONFIG_REJECT, "false");
        realm.update(rep);
        Assertions.assertEquals("false", realm.toRepresentation().getSmtpServer().get(RecordingEmailSenderProvider.CONFIG_REJECT));
    }

    public static class RecordingEmailSenderServerConfig extends CustomProvidersServerConfig {

        @Override
        public KeycloakServerConfigBuilder configure(KeycloakServerConfigBuilder config) {
            return super.configure(config).option("spi-email-sender--provider", RecordingEmailSenderProvider.ID);
        }
    }
}
