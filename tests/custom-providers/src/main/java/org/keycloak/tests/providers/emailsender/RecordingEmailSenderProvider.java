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

package org.keycloak.tests.providers.emailsender;

import java.util.Map;

import org.keycloak.email.EmailException;
import org.keycloak.email.EmailSenderProvider;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.RealmModel;

/**
 * An email sender that does not deliver anything: it records the last message it was given in an attribute of the
 * realm, so that a test can tell that it was used and what it received.
 */
public class RecordingEmailSenderProvider implements EmailSenderProvider {

    public static final String ID = "recording";

    /** Realm attribute holding {@code <value of CONFIG_KEY>|<address>|<subject>} of the last email sent. */
    public static final String LAST_EMAIL_ATTRIBUTE = "recording-email-sender.last";

    /** A setting that is not an SMTP one, to check that the realm configuration reaches the provider as it is. */
    public static final String CONFIG_KEY = "recordingKey";

    /** When set to {@code true}, {@link #validate} rejects the configuration. */
    public static final String CONFIG_REJECT = "recordingReject";

    private final KeycloakSession session;

    public RecordingEmailSenderProvider(KeycloakSession session) {
        this.session = session;
    }

    @Override
    public void send(Map<String, String> config, String address, String subject, String textBody, String htmlBody) throws EmailException {
        RealmModel realm = session.getContext().getRealm();
        realm.setAttribute(LAST_EMAIL_ATTRIBUTE, config.get(CONFIG_KEY) + "|" + address + "|" + subject);
    }

    @Override
    public void validate(Map<String, String> config) throws EmailException {
        if (Boolean.parseBoolean(config.get(CONFIG_REJECT))) {
            throw new EmailException("Rejected by the recording email sender");
        }
    }

    @Override
    public void close() {
    }
}
