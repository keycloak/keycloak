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
import liquibase.statement.core.RawParameterizedSqlStatement;
import liquibase.structure.core.Table;

/**
 * Converts CLUSTER_EVENT.EVENT_DATA from a PostgreSQL large object reference (oid) to bytea, keeping the content of existing rows.
 */
public class JpaUpdate27_0_0_ClusterEventDataToBytea extends CustomKeycloakTask {

    @Override
    protected boolean isApplicable() {
        // A schema change, which is also needed for a new installation that has no realm yet, and for script generation
        return true;
    }

    @Override
    protected void generateStatementsImpl() throws CustomChangeException {
        String table = getTableName(database.correctObjectName("CLUSTER_EVENT", Table.class));

        // A single set-based statement works both in update mode and in script mode
        statements.add(new RawParameterizedSqlStatement(
                "ALTER TABLE " + table + " ALTER COLUMN EVENT_DATA TYPE BYTEA USING lo_get(EVENT_DATA)"));
        confirmationMessage.append("Converted CLUSTER_EVENT.EVENT_DATA to bytea.");
    }

    @Override
    protected String getTaskId() {
        return "Convert CLUSTER_EVENT.EVENT_DATA to bytea";
    }
}
