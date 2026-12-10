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

public class JpaUpdate27_0_0_WorkflowStateResourceTypeBackfillTask implements JpaMigrationTask {

    @Override
    public String getTaskId() {
        return "27.0.0-55603-workflow-state-resource-type-backfill";
    }

    @Override
    public List<String> generateStatements(KeycloakSession session, Connection connection, String defaultSchema,
            SqlDialect dialect) throws SQLException {
        String workflowStateTable = SqlDialect.qualified("WORKFLOW_STATE", defaultSchema);
        String componentConfigTable = SqlDialect.qualified("COMPONENT_CONFIG", defaultSchema);
        return List.of(
                "UPDATE " + workflowStateTable + " SET RESOURCE_TYPE = (SELECT VALUE FROM "
                        + componentConfigTable + " WHERE " + componentConfigTable + ".COMPONENT_ID = "
                        + workflowStateTable + ".WORKFLOW_ID AND " + componentConfigTable + ".NAME = 'supports') "
                        + "WHERE RESOURCE_TYPE IS NULL"
        );
    }
}
