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
import java.util.stream.Collectors;

import org.keycloak.events.EventType;
import org.keycloak.migration.ModelVersion;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.RealmModel;
import org.keycloak.representations.idm.RealmRepresentation;

/**
 * Removes the client registration policies retired in 27.0.0.
 * On realm import, migrates admin themes from PatternFly 5 ({@code keycloak.v2}) to PatternFly 6 ({@code keycloak.v3}),
 * login themes from Login v1 ({@code keycloak}) and Login v2 ({@code keycloak.v2})
 * to Login v3 / PatternFly 6 ({@code keycloak.v3}), and Account Console themes
 * {@code keycloak} / {@code keycloak.v2} / {@code keycloak.v3} to {@code keycloak.v4}.
 */
public class MigrateTo27_0_0 extends RealmMigration {

    public static final ModelVersion VERSION = new ModelVersion("27.0.0");

    private static final String LOGIN_THEME_ATTRIBUTE = "login_theme";
    private static final String LOGIN_V3_THEME = "keycloak.v3";
    private static final String ACCOUNT_V4_THEME = "keycloak.v4";

    @Override
    public ModelVersion getVersion() {
        return VERSION;
    }

    @Override
    public void migrateRealm(KeycloakSession session, RealmModel realm) {
        // Liquibase migrates persisted themes; Java migration is only needed for imports.
        removeRetiredClientRegistrationPolicies(realm);
        migrateEventTypes(realm);
    }

    @Override
    public void migrateImport(KeycloakSession session, RealmModel realm, RealmRepresentation rep, boolean skipUserDependent) {
        // Liquibase migrates the themes in persisted realms.
        updateAdminTheme(realm);
        updateLoginTheme(realm);
        updateAccountTheme(realm);
        migrateEventTypes(realm);
    }

    private void removeRetiredClientRegistrationPolicies(RealmModel realm) {
        realm.getComponentsStream(realm.getId(), RetiredClientRegistrationPolicies.CLIENT_REGISTRATION_POLICY)
                .filter(component -> RetiredClientRegistrationPolicies.isRetired(component.getProviderType(), component.getProviderId()))
                .toList()
                .forEach(realm::removeComponent);
    }

    private void updateAdminTheme(RealmModel realm) {
        String adminTheme = realm.getAdminTheme();
        if ("keycloak.v2".equals(adminTheme) || "rh-sso.v2".equals(adminTheme)) {
            realm.setAdminTheme("keycloak.v3");
        }
    }

    private void updateLoginTheme(RealmModel realm) {
        String loginTheme = realm.getLoginTheme();
        if (isLegacyLoginTheme(loginTheme)) {
            realm.setLoginTheme(LOGIN_V3_THEME);
        }

        realm.getClientsStream()
                .filter(client -> isLegacyLoginTheme(client.getAttribute(LOGIN_THEME_ATTRIBUTE)))
                .forEach(client -> client.setAttribute(LOGIN_THEME_ATTRIBUTE, LOGIN_V3_THEME));
    }

    private void updateAccountTheme(RealmModel realm) {
        if (isLegacyAccountTheme(realm.getAccountTheme())) {
            realm.setAccountTheme(ACCOUNT_V4_THEME);
        }
    }

    void migrateEventTypes(RealmModel realm) {
        Set<String> enabledEventTypes = realm.getEnabledEventTypesStream().collect(Collectors.toSet());
        if (migrateUpdateCredentialEvents(enabledEventTypes)
                | migrateUpdateCredentialErrorEvents(enabledEventTypes)
                | migrateRemoveCredentialEvents(enabledEventTypes)
                | migrateRemoveCredentialErrorEvents(enabledEventTypes)
                | removeRetiredEventTypes(enabledEventTypes)) {
            if (enabledEventTypes.isEmpty()) {
                realm.setEventsEnabled(false);
            }
            realm.setEnabledEventTypes(enabledEventTypes);
        }
    }

    private static boolean migrateUpdateCredentialEvents(Set<String> enabledEventTypes) {
        if (enabledEventTypes.removeAll(Set.of("UPDATE_PASSWORD", "UPDATE_TOTP"))) {
            enabledEventTypes.add(EventType.UPDATE_CREDENTIAL.name());
            return true;
        }
        return false;
    }

    private static boolean migrateUpdateCredentialErrorEvents(Set<String> enabledEventTypes) {
        if (enabledEventTypes.removeAll(Set.of("UPDATE_PASSWORD_ERROR", "UPDATE_TOTP_ERROR"))) {
            enabledEventTypes.add(EventType.UPDATE_CREDENTIAL_ERROR.name());
            return true;
        }
        return false;
    }

    private static boolean migrateRemoveCredentialEvents(Set<String> enabledEventTypes) {
        if (enabledEventTypes.remove("REMOVE_TOTP")) {
            enabledEventTypes.add(EventType.REMOVE_CREDENTIAL.name());
            return true;
        }
        return false;
    }

    private static boolean migrateRemoveCredentialErrorEvents(Set<String> enabledEventTypes) {
        if (enabledEventTypes.remove("REMOVE_TOTP_ERROR")) {
            enabledEventTypes.add(EventType.REMOVE_CREDENTIAL_ERROR.name());
            return true;
        }
        return false;
    }

    private static boolean removeRetiredEventTypes(Set<String> enabledEventTypes) {
        return enabledEventTypes.removeAll(Set.of("VALIDATE_ACCESS_TOKEN", "VALIDATE_ACCESS_TOKEN_ERROR",
                "CLIENT_INITIATED_ACCOUNT_LINKING", "CLIENT_INITIATED_ACCOUNT_LINKING_ERROR"));
    }

    private static boolean isLegacyLoginTheme(String theme) {
        return "keycloak".equals(theme)
                || "keycloak.v2".equals(theme)
                || "rh-sso.v2".equals(theme);
    }

    private static boolean isLegacyAccountTheme(String theme) {
        return "keycloak".equals(theme)
                || "keycloak.v2".equals(theme)
                || "keycloak.v3".equals(theme);
    }
}
