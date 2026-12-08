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

import java.nio.charset.StandardCharsets;
import java.util.HexFormat;

import liquibase.database.core.DB2Database;
import liquibase.database.core.H2Database;
import liquibase.database.core.MSSQLDatabase;
import liquibase.database.core.MariaDBDatabase;
import liquibase.database.core.MySQLDatabase;
import liquibase.database.core.OracleDatabase;
import liquibase.database.core.PostgresDatabase;
import liquibase.exception.CustomChangeException;
import liquibase.statement.core.RawSqlStatement;

/** Removes legacy client attributes that should not be persisted. */
public class JpaUpdate27_0_0_RemoveLegacyClientAttributes extends CustomKeycloakTask {

    @Override
    protected void generateStatementsImpl() throws CustomChangeException {
        String clientAttributesTable = getTableName("CLIENT_ATTRIBUTES");
        String nameColumn = database.escapeColumnName(database.getLiquibaseCatalogName(), database.getLiquibaseSchemaName(),
                "CLIENT_ATTRIBUTES", "NAME");
        statements.add(new RawSqlStatement("DELETE FROM " + clientAttributesTable + " WHERE "
                + exactPrivateKeySuffixPredicate(nameColumn)));
    }

    private String exactPrivateKeySuffixPredicate(String nameColumn) throws CustomChangeException {
        String suffix = ".private.key";
        String hexSuffix = HexFormat.of().formatHex(suffix.getBytes(StandardCharsets.US_ASCII));

        if (database instanceof MySQLDatabase || database instanceof MariaDBDatabase) {
            return "CAST(CONVERT(RIGHT(" + nameColumn + ", " + suffix.length() + ") USING utf8mb4) AS BINARY) = X'" + hexSuffix + "'";
        }
        if (database instanceof PostgresDatabase) {
            return "CONVERT_TO(RIGHT(" + nameColumn + ", " + suffix.length() + "), 'UTF8') = DECODE('" + hexSuffix + "', 'hex')";
        }
        if (database instanceof MSSQLDatabase) {
            return "CONVERT(VARBINARY(" + suffix.length() * 2 + "), RIGHT(" + nameColumn + ", " + suffix.length()
                    + ")) = 0x" + hexSuffix;
        }
        if (database instanceof OracleDatabase) {
            return "NLSSORT(SUBSTR(" + nameColumn + ", -" + suffix.length() + "), 'NLS_SORT=BINARY') = "
                    + "NLSSORT('" + suffix + "', 'NLS_SORT=BINARY')";
        }
        if (database instanceof DB2Database) {
            return "HEX(RIGHT(" + nameColumn + ", " + suffix.length() + ")) = '" + hexSuffix.toUpperCase() + "'";
        }
        if (database instanceof H2Database) {
            return "CAST(RIGHT(" + nameColumn + ", " + suffix.length() + ") AS VARBINARY) = X'" + hexSuffix + "'";
        }

        throw new CustomChangeException("Unsupported database for client private key migration: " + database.getShortName());
    }

    @Override
    protected String getTaskId() {
        return "Remove legacy client attributes for Keycloak 27.0.0";
    }
}
