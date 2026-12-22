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
package org.keycloak.connections.jpa.updater.jdbc.xml;

import static org.keycloak.connections.jpa.updater.jdbc.xml.ElementSpec.of;

/**
 * The elements and attributes of the changelog format that are supported, as read by {@link ChangelogSqlGenerator} and
 * {@link ChangelogXmlParser}. The format is inspired by the Liquibase XML changelog format, but it is not Liquibase.
 * Every attribute and element that is not declared here is rejected when the changelog is
 * loaded, so that nothing is silently ignored. When {@link ChangelogSqlGenerator} starts to read another attribute,
 * declare it here and in {@code schema/keycloak_jpa_changelog_1_0.xsd}, which is the reference for changelog authors
 * and which a test compares with this class.
 * <p>
 * A few attributes are declared only because change-sets that were released use them, although nothing reads them:
 * {@code onFailMessage} of {@code preConditions} and {@code type} of the columns of {@code update}.
 * Do not use them in new change-sets.
 */
final class ChangelogSchema {

    /** The XML namespace of a changelog file, which is also the target namespace of the XSD. */
    static final String NAMESPACE = "urn:keycloak:jpa:changelog";

    /** The location of the XSD that describes the changelog format. */
    static final String SCHEMA_LOCATION = "https://www.keycloak.org/schema/keycloak_jpa_changelog_1_0.xsd";

    /** The root element of a changelog file. */
    static final ElementSpec CHANGELOG = of("logicalFilePath", "xmlns", "xmlns:xsi", "xsi:schemaLocation")
            .child("include", of("file", "relativeToChangelogFile"))
            .child("changeSet", changeSet());

    private ChangelogSchema() {
    }

    private static ElementSpec changeSet() {
        ElementSpec where = of();

        return of("id", "author", "dbms")
                .child("preConditions", preConditions())
                .child("customChange", of("class"))
                .child("modifySql", of("dbms")
                        .child("replace", of("replace", "with"))
                        .child("regExpReplace", of("replace", "with"))
                        .child("append", of("value"))
                        .child("prepend", of("value")))
                .child("createTable", of("tableName")
                        .child("column", of("name", "type", "defaultValue", "defaultValueBoolean",
                                "defaultValueNumeric", "defaultValueComputed")
                                .child("constraints", of("nullable", "primaryKey", "primaryKeyName"))))
                // the generator only reads the nullability of the constraints of an added column
                .child("addColumn", of("tableName")
                        .child("column", of("name", "type", "defaultValue", "defaultValueBoolean",
                                "defaultValueNumeric", "defaultValueComputed")
                                .child("constraints", of("nullable"))))
                .child("dropTable", of("tableName", "cascadeConstraints"))
                .child("dropColumn", of("tableName", "columnName"))
                .child("createIndex", of("tableName", "indexName", "unique")
                        .child("column", of("name", "type", "valueComputed")))
                .child("dropIndex", of("tableName", "indexName"))
                .child("addPrimaryKey", of("tableName", "columnNames", "constraintName"))
                .child("dropPrimaryKey", of("tableName", "constraintName"))
                .child("addForeignKeyConstraint", of("baseTableName", "baseColumnNames", "referencedTableName",
                        "referencedColumnNames", "constraintName", "onDelete"))
                .child("dropForeignKeyConstraint", of("baseTableName", "constraintName"))
                // defaultNullValue replaces existing NULL values before the constraint is added
                .child("addNotNullConstraint", of("tableName", "columnName", "columnDataType", "defaultNullValue"))
                .child("dropNotNullConstraint", of("tableName", "columnName", "columnDataType"))
                .child("addUniqueConstraint", of("tableName", "columnNames", "constraintName"))
                .child("dropUniqueConstraint", of("tableName", "constraintName"))
                .child("renameColumn", of("tableName", "oldColumnName", "newColumnName", "columnDataType"))
                .child("renameTable", of("oldTableName", "newTableName"))
                .child("modifyDataType", of("tableName", "columnName", "newDataType"))
                .child("dropDefaultValue", of("tableName", "columnName", "columnDataType"))
                .child("update", of("tableName")
                        // type is not read by the generator, but released change-sets set it
                        .child("column", of("name", "type", "value", "valueBoolean", "valueNumeric", "valueComputed"))
                        .child("where", where)
                        .child("whereParams", of().child("param", of("name", "value", "valueBoolean", "valueNumeric"))))
                .child("delete", of("tableName").child("where", where))
                .child("sql", of("dbms", "splitStatements", "stripComments", "endDelimiter"));
    }

    private static ElementSpec preConditions() {
        // and, or and not contain the same conditions as the preConditions element and can be nested
        ElementSpec conditions = of();
        conditions.child("tableExists", of("tableName"))
                .child("columnExists", of("tableName", "columnName"))
                .child("indexExists", of("tableName", "indexName"))
                .child("foreignKeyConstraintExists", of("foreignKeyName", "foreignKeyTableName"))
                .child("uniqueConstraintExists", of("tableName", "constraintName"))
                .child("primaryKeyExists", of("tableName", "primaryKeyName"))
                .child("dbms", of("type"))
                .child("sqlCheck", of("expectedResult"))
                .child("changeSetExecuted", of("id", "author", "changeLogFile"))
                .child("changeSetPersisted", of("id", "author", "changeLogFile"))
                .child("and", conditions)
                .child("or", conditions)
                .child("not", conditions);
        return of("onFail", "onFailMessage", "onSqlOutput").childrenOf(conditions);
    }
}
