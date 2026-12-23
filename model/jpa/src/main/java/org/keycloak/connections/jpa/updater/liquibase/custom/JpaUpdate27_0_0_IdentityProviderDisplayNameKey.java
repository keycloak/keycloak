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

import java.sql.PreparedStatement;
import java.sql.ResultSet;

import org.keycloak.models.jpa.entities.IdentityProviderEntity;

import liquibase.exception.CustomChangeException;
import liquibase.statement.core.UpdateStatement;
import liquibase.structure.core.Table;

/**
 * Fills {@code IDENTITY_PROVIDER.DISPLAY_NAME_KEY} for existing identity providers. The key is computed in Java by
 * {@link IdentityProviderEntity#toDisplayNameKey(String)}, because SQL functions do not trim and fold case the same way.
 * Only {@code PROVIDER_DISPLAY_NAME} is read, which every supported starting version has, so the statements are also
 * valid in a manual migration script that adds the column earlier.
 */
public class JpaUpdate27_0_0_IdentityProviderDisplayNameKey extends CustomKeycloakTask {

    @Override
    protected void generateStatementsImpl() throws CustomChangeException {
        String sql = "SELECT INTERNAL_ID, PROVIDER_DISPLAY_NAME FROM " + getTableName("IDENTITY_PROVIDER") + " WHERE PROVIDER_DISPLAY_NAME IS NOT NULL";
        int count = 0;
        try (PreparedStatement ps = connection.prepareStatement(sql); ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                String key = IdentityProviderEntity.toDisplayNameKey(rs.getString(2));
                if (key != null) {
                    statements.add(new UpdateStatement(null, null, database.correctObjectName("IDENTITY_PROVIDER", Table.class))
                            .addNewColumnValue("DISPLAY_NAME_KEY", key)
                            .setWhereClause("INTERNAL_ID=?").addWhereParameter(rs.getString(1)));
                    count++;
                }
            }
        } catch (Exception e) {
            throw new CustomChangeException(getTaskId() + ": Failed to compute identity provider display name keys", e);
        }
        confirmationMessage.append("Computed display name keys for ").append(count).append(" identity providers");
    }

    @Override
    protected String getTaskId() {
        return "27.0.0-39100-idp-display-name-key-populate";
    }
}
