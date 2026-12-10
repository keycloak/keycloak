/*
 * Copyright 2024 Red Hat, Inc. and/or its affiliates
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

/**
 * Migration task registered for the historic manifest class name {@code JpaUpdate26_8_0_PopulateOrgDomainRealmId}.
 * Populates REALM_ID in ORG_DOMAIN from the joined ORG table.
 */
public class JpaUpdate26_8_0_PopulateOrgDomainRealmIdTask implements JpaMigrationTask {

    @Override
    public String getTaskId() {
        return "Populate ORG_DOMAIN.REALM_ID from ORG.REALM_ID";
    }

    @Override
    public List<String> generateStatements(KeycloakSession session, Connection connection, String defaultSchema,
            SqlDialect dialect)
            throws SQLException {
        String orgDomainTable = dialect.qualify("ORG_DOMAIN", defaultSchema);
        String orgTable = dialect.qualify("ORG", defaultSchema);

        // A single set-based UPDATE works both in update mode and in script mode: it does not read the
        // ORG_DOMAIN.REALM_ID column while generating, as the column may only be added by the script itself.
        return List.of("UPDATE " + orgDomainTable + " SET REALM_ID = "
                + "(SELECT o.REALM_ID FROM " + orgTable + " o WHERE o.ID = " + orgDomainTable + ".ORG_ID) "
                + "WHERE " + orgDomainTable + ".REALM_ID IS NULL");
    }
}
