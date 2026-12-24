/*
 * Copyright 2016 Red Hat, Inc. and/or its affiliates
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

package org.keycloak.email;

import java.util.Map;

import org.keycloak.models.UserModel;
import org.keycloak.provider.Provider;

/**
 * Delivers the emails Keycloak sends on behalf of a realm, such as password reset, verification and event notification
 * emails. The provider is selected with {@code --spi-email-sender--provider=<id>}; the default one sends over SMTP.
 * <p>
 * The {@code config} passed to each method is the email configuration of the realm
 * ({@link org.keycloak.models.RealmModel#getSmtpConfig()}). Keys other than the SMTP ones are stored and passed on as
 * they are, so a provider can read its own settings from it. Apart from {@code password} and
 * {@code authTokenClientSecret}, these values are returned by the Admin REST API to administrators who can view the
 * realm, so secrets belong in the provider's server options instead.
 * <p>
 * An email is not necessarily sent while serving an HTTP request: the default email template provider delivers the
 * password reset email on the {@link org.keycloak.executors.ExecutorsProvider#EMAIL} executor, in a transaction of
 * its own. An implementation must not depend on the HTTP request being available, and may block while delivering the
 * message.
 *
 * @author <a href="mailto:sthorger@redhat.com">Stian Thorgersen</a>
 */
public interface EmailSenderProvider extends Provider {

    String CONFIG_ALLOW_UTF8 = "allowutf8";

    /** Require SMTPUTF8 for an SMTP test even if its addresses are ASCII-only. */
    String CONFIG_REQUIRE_SMTPUTF8_FOR_TEST = "_requireSmtpUtf8ForTest";

    /**
     * Sends an email to the address of the user.
     *
     * @see #send(Map, String, String, String, String)
     */
    default void send(Map<String, String> config, UserModel user, String subject, String textBody, String htmlBody) throws EmailException {
        send(config, user.getEmail(), subject, textBody, htmlBody);
    }

    @Deprecated(forRemoval = true, since = "26.8")
    default boolean isAllowLegacyIdnConversion() {
        return false;
    }

    /**
     * Sends an email. The method either hands the message over for delivery or throws an {@link EmailException}, so
     * that the caller can report the failure. It must not swallow errors.
     *
     * @param config the email configuration of the realm
     * @param address the recipient address
     * @param subject the subject of the email
     * @param textBody the plain text body
     * @param htmlBody the HTML body
     * @throws EmailException if the message could not be handed over for delivery
     */
    void send(Map<String, String> config, String address, String subject, String textBody, String htmlBody) throws EmailException;

    /**
     * Checks the email configuration of a realm without sending anything. It runs when a realm is created, imported or
     * updated with a non-empty email configuration, so it must only perform static checks of the values and must not
     * open network connections.
     *
     * @param config the email configuration to check
     * @throws EmailException if the configuration is not valid
     */
    void validate(Map<String, String> config) throws EmailException;
}
