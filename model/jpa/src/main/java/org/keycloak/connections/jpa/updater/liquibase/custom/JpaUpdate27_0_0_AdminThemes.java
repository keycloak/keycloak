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
package org.keycloak.connections.jpa.updater.liquibase.custom;

import liquibase.exception.CustomChangeException;
import liquibase.statement.core.UpdateStatement;
import liquibase.structure.core.Table;

/**
 * Migrates built-in Admin Console themes removed in 27.0.0 to {@code keycloak.v3}.
 */
public class JpaUpdate27_0_0_AdminThemes extends CustomKeycloakTask {

    private static final String ADMIN_V3_THEME = "keycloak.v3";

    @Override
    protected void generateStatementsImpl() throws CustomChangeException {
        statements.add(new UpdateStatement(null, null, database.correctObjectName("REALM", Table.class))
                .addNewColumnValue("ADMIN_THEME", ADMIN_V3_THEME)
                .setWhereClause("ADMIN_THEME=? OR ADMIN_THEME=?")
                .addWhereParameter("keycloak.v2")
                .addWhereParameter("rh-sso.v2"));
    }

    @Override
    protected String getTaskId() {
        return "Migrate Admin themes for Keycloak 27.0.0";
    }
}
