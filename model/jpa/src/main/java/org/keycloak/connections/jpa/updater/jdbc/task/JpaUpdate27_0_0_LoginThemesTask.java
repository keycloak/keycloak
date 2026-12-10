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
package org.keycloak.connections.jpa.updater.jdbc.task;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;

import org.keycloak.connections.jpa.updater.jdbc.JpaMigrationTask;
import org.keycloak.connections.jpa.updater.jdbc.SqlDialect;
import org.keycloak.models.KeycloakSession;
import org.keycloak.theme.DefaultThemeSelectorProvider;

public class JpaUpdate27_0_0_LoginThemesTask implements JpaMigrationTask {

    private static final String LOGIN_V3_THEME = "keycloak.v3";

    @Override
    public String getTaskId() {
        return "Migrate Login v1 themes for Keycloak 27.0.0";
    }

    @Override
    public List<String> generateStatements(KeycloakSession session, Connection connection, String defaultSchema,
            SqlDialect dialect) throws SQLException {
        String realmTable = SqlDialect.qualified("REALM", defaultSchema);
        String realmUpdate = "UPDATE " + realmTable + " SET LOGIN_THEME = '" + LOGIN_V3_THEME + "' WHERE "
                + "LOGIN_THEME = 'keycloak' OR LOGIN_THEME = 'keycloak.v2' OR LOGIN_THEME = 'rh-sso.v2'";

        String clientAttrTable = SqlDialect.qualified("CLIENT_ATTRIBUTES", defaultSchema);
        String key = DefaultThemeSelectorProvider.LOGIN_THEME_KEY;

        if (dialect == SqlDialect.ORACLE) {
            return List.of(
                    realmUpdate,
                    "UPDATE " + clientAttrTable + " SET VALUE = '" + LOGIN_V3_THEME + "' WHERE NAME = '" + key + "' AND DBMS_LOB.COMPARE(VALUE, 'keycloak') = 0",
                    "UPDATE " + clientAttrTable + " SET VALUE = '" + LOGIN_V3_THEME + "' WHERE NAME = '" + key + "' AND DBMS_LOB.COMPARE(VALUE, 'keycloak.v2') = 0",
                    "UPDATE " + clientAttrTable + " SET VALUE = '" + LOGIN_V3_THEME + "' WHERE NAME = '" + key + "' AND DBMS_LOB.COMPARE(VALUE, 'rh-sso.v2') = 0"
            );
        } else {
            return List.of(
                    realmUpdate,
                    "UPDATE " + clientAttrTable + " SET VALUE = '" + LOGIN_V3_THEME + "' WHERE NAME = '" + key + "' AND (VALUE = 'keycloak' OR VALUE = 'keycloak.v2' OR VALUE = 'rh-sso.v2')"
            );
        }
    }
}
