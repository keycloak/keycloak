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
import liquibase.statement.core.RawSqlStatement;

/**
 * Backfills {@code WORKFLOW_STATE.RESOURCE_TYPE} for rows scheduled before it was populated, so that
 * resource-type-scoped cleanup (e.g. on user/client removal) still finds and removes them. Rows whose
 * workflow no longer exists are left untouched; they are already unreachable through the workflow's own realm.
 */
public class JpaUpdate27_0_0_WorkflowStateResourceTypeBackfill extends CustomKeycloakTask {

    @Override
    protected void generateStatementsImpl() throws CustomChangeException {
        String workflowStateTable = getTableName("WORKFLOW_STATE");
        String componentConfigTable = getTableName("COMPONENT_CONFIG");

        statements.add(new RawSqlStatement("UPDATE " + workflowStateTable + " SET RESOURCE_TYPE = (SELECT VALUE FROM "
                + componentConfigTable + " WHERE COMPONENT_CONFIG.COMPONENT_ID = WORKFLOW_STATE.WORKFLOW_ID AND COMPONENT_CONFIG.NAME = 'supports') "
                + "WHERE RESOURCE_TYPE IS NULL"));
    }

    @Override
    protected String getTaskId() {
        return "27.0.0-55603-workflow-state-resource-type-backfill";
    }
}
