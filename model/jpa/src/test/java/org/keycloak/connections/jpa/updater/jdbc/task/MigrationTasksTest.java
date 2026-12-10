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
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import org.keycloak.connections.jpa.updater.jdbc.JpaMigrationTask;
import org.keycloak.connections.jpa.updater.jdbc.SqlDialect;

import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

/**
 * Tests of the statements the data migration tasks generate, which are executed against H2 to check that they are valid
 * and have the intended effect.
 */
public class MigrationTasksTest {

    private Connection connection;

    @Before
    public void setUp() throws Exception {
        connection = DriverManager.getConnection("jdbc:h2:mem:" + UUID.randomUUID() + ";NON_KEYWORDS=VALUE", "sa", "");
        connection.setAutoCommit(true);
    }

    @After
    public void tearDown() throws Exception {
        connection.close();
    }

    // -------------------------------------------------------------------------
    // AddRealmCodeSecretTask
    // -------------------------------------------------------------------------

    /**
     * A manual migration script is generated from the pre-upgrade database. For a 1.0.0 database that is a {@code REALM}
     * table without the {@code CODE_SECRET} column, which only a later change-set of the script adds.
     */
    @Test
    public void codeSecretIsGeneratedForEveryRealmWhenTheColumnDoesNotExistYet() throws Exception {
        execute("CREATE TABLE REALM (ID VARCHAR(36) NOT NULL PRIMARY KEY)",
                "INSERT INTO REALM VALUES ('master')",
                "INSERT INTO REALM VALUES ('other')");

        List<String> stmts = generate(new AddRealmCodeSecretTask());

        Assert.assertEquals(stmts.toString(), 2, stmts.size());
        for (String sql : stmts) {
            Assert.assertTrue(sql, sql.startsWith("UPDATE REALM SET CODE_SECRET = '"));
            Assert.assertTrue(sql, sql.endsWith(" AND CODE_SECRET IS NULL"));
        }
        Assert.assertTrue(stmts.get(0) + stmts.get(1), stmts.stream().anyMatch(s -> s.contains("WHERE ID = 'master'")));
        Assert.assertTrue(stmts.get(0) + stmts.get(1), stmts.stream().anyMatch(s -> s.contains("WHERE ID = 'other'")));
    }

    @Test
    public void codeSecretStatementsOnlyFillRealmsWithoutASecret() throws Exception {
        execute("CREATE TABLE REALM (ID VARCHAR(36) NOT NULL PRIMARY KEY, CODE_SECRET VARCHAR(255))",
                "INSERT INTO REALM VALUES ('without', NULL)",
                "INSERT INTO REALM VALUES ('with', 'existing')");

        List<String> stmts = generate(new AddRealmCodeSecretTask());
        execute(stmts.toArray(String[]::new));

        Assert.assertEquals("existing", query("SELECT CODE_SECRET FROM REALM WHERE ID = 'with'"));
        String generated = query("SELECT CODE_SECRET FROM REALM WHERE ID = 'without'");
        Assert.assertNotNull(generated);
        Assert.assertFalse(generated.isBlank());
    }

    @Test
    public void codeSecretEmitsNothingWithoutRealms() throws Exception {
        execute("CREATE TABLE REALM (ID VARCHAR(36) NOT NULL PRIMARY KEY)");
        Assert.assertTrue(generate(new AddRealmCodeSecretTask()).isEmpty());
    }

    @Test
    public void codeSecretEmitsNothingWithoutTheRealmTable() throws Exception {
        Assert.assertTrue(generate(new AddRealmCodeSecretTask()).isEmpty());
    }

    // -------------------------------------------------------------------------
    // MIGRATION_MODEL duplicates
    // -------------------------------------------------------------------------

    @Test
    public void duplicateMigrationModelTimeKeepsTheHighestVersion() throws Exception {
        createMigrationModel();
        execute("INSERT INTO MIGRATION_MODEL VALUES ('a', '26.0.0', 1000)",
                "INSERT INTO MIGRATION_MODEL VALUES ('b', '26.2.0', 1000)",
                "INSERT INTO MIGRATION_MODEL VALUES ('c', '26.1.0', 1000)",
                "INSERT INTO MIGRATION_MODEL VALUES ('d', '25.0.0', 2000)");

        execute(generate(new JpaUpdate26_2_6_RemoveDuplicateMigrationModelTimeTask()).toArray(String[]::new));

        Assert.assertEquals("b,d", query("SELECT LISTAGG(ID, ',') WITHIN GROUP (ORDER BY ID) FROM MIGRATION_MODEL"));
    }

    @Test
    public void duplicateMigrationModelTimeEmitsNothingWithoutDuplicates() throws Exception {
        createMigrationModel();
        execute("INSERT INTO MIGRATION_MODEL VALUES ('a', '26.0.0', 1000)",
                "INSERT INTO MIGRATION_MODEL VALUES ('b', '26.2.0', 2000)");

        Assert.assertTrue(generate(new JpaUpdate26_2_6_RemoveDuplicateMigrationModelTimeTask()).isEmpty());
    }

    @Test
    public void duplicateMigrationModelVersionKeepsTheLatestUpdate() throws Exception {
        createMigrationModel();
        execute("INSERT INTO MIGRATION_MODEL VALUES ('a', '26.0.0', 1000)",
                "INSERT INTO MIGRATION_MODEL VALUES ('b', '26.0.0', 3000)",
                "INSERT INTO MIGRATION_MODEL VALUES ('c', '26.0.0', 2000)",
                "INSERT INTO MIGRATION_MODEL VALUES ('d', '26.1.0', 1000)");

        execute(generate(new JpaUpdate26_2_6_RemoveDuplicateMigrationModelVersionTask()).toArray(String[]::new));

        Assert.assertEquals("b,d", query("SELECT LISTAGG(ID, ',') WITHIN GROUP (ORDER BY ID) FROM MIGRATION_MODEL"));
    }

    @Test
    public void duplicateMigrationModelVersionBreaksATieOnTheHighestId() throws Exception {
        createMigrationModel();
        execute("INSERT INTO MIGRATION_MODEL VALUES ('a', '26.0.0', 1000)",
                "INSERT INTO MIGRATION_MODEL VALUES ('b', '26.0.0', 1000)");

        execute(generate(new JpaUpdate26_2_6_RemoveDuplicateMigrationModelVersionTask()).toArray(String[]::new));

        Assert.assertEquals("b", query("SELECT LISTAGG(ID, ',') WITHIN GROUP (ORDER BY ID) FROM MIGRATION_MODEL"));
    }

    @Test
    public void duplicateMigrationModelVersionDeletesInChunks() throws Exception {
        createMigrationModel();
        // 45 older rows of the same version are deleted in chunks of 20
        for (int i = 0; i < 46; i++) {
            execute("INSERT INTO MIGRATION_MODEL VALUES ('id" + String.format("%02d", i) + "', '26.0.0', " + (1000 + i) + ")");
        }

        List<String> stmts = generate(new JpaUpdate26_2_6_RemoveDuplicateMigrationModelVersionTask());
        Assert.assertEquals(stmts.toString(), 3, stmts.size());
        execute(stmts.toArray(String[]::new));

        Assert.assertEquals("id45", query("SELECT LISTAGG(ID, ',') WITHIN GROUP (ORDER BY ID) FROM MIGRATION_MODEL"));
    }

    // -------------------------------------------------------------------------
    // JpaUpdate26_6_0_OfflineClientSessionRealmTask
    // -------------------------------------------------------------------------

    @Test
    public void offlineClientSessionRealmIsTakenFromTheUserSession() throws Exception {
        execute("CREATE TABLE REALM (ID VARCHAR(36) NOT NULL PRIMARY KEY)",
                "INSERT INTO REALM VALUES ('master')",
                "CREATE TABLE OFFLINE_USER_SESSION (USER_SESSION_ID VARCHAR(36) NOT NULL, OFFLINE_FLAG VARCHAR(4) NOT NULL,"
                        + " REALM_ID VARCHAR(36))",
                "CREATE TABLE OFFLINE_CLIENT_SESSION (USER_SESSION_ID VARCHAR(36) NOT NULL, OFFLINE_FLAG VARCHAR(4) NOT NULL,"
                        + " CLIENT_ID VARCHAR(36) NOT NULL, REALM_ID VARCHAR(36))",
                "INSERT INTO OFFLINE_USER_SESSION VALUES ('s1', '1', 'master')",
                "INSERT INTO OFFLINE_USER_SESSION VALUES ('s2', '1', 'other')",
                "INSERT INTO OFFLINE_CLIENT_SESSION VALUES ('s1', '1', 'c1', NULL)",
                "INSERT INTO OFFLINE_CLIENT_SESSION VALUES ('s2', '1', 'c1', NULL)",
                "INSERT INTO OFFLINE_CLIENT_SESSION VALUES ('s2', '1', 'c2', 'already')");

        JpaMigrationTask task = new JpaUpdate26_6_0_OfflineClientSessionRealmTask();
        Assert.assertTrue(task.isApplicable(connection, null, SqlDialect.H2));
        execute(generate(task).toArray(String[]::new));

        Assert.assertEquals("master", query("SELECT REALM_ID FROM OFFLINE_CLIENT_SESSION WHERE USER_SESSION_ID = 's1'"));
        Assert.assertEquals("other", query("SELECT REALM_ID FROM OFFLINE_CLIENT_SESSION WHERE USER_SESSION_ID = 's2' AND CLIENT_ID = 'c1'"));
        Assert.assertEquals("already", query("SELECT REALM_ID FROM OFFLINE_CLIENT_SESSION WHERE CLIENT_ID = 'c2'"));
    }

    @Test
    public void offlineClientSessionRealmStatementPerDialect() throws Exception {
        JpaMigrationTask task = new JpaUpdate26_6_0_OfflineClientSessionRealmTask();
        for (SqlDialect dialect : SqlDialect.values()) {
            List<String> stmts = task.generateStatements(null, connection, "kc", dialect);
            Assert.assertEquals(dialect.name(), 1, stmts.size());
            Assert.assertTrue(dialect + ": " + stmts.get(0), stmts.get(0).contains("kc.OFFLINE_CLIENT_SESSION"));
            Assert.assertTrue(dialect + ": " + stmts.get(0), stmts.get(0).contains("kc.OFFLINE_USER_SESSION"));
        }
        Assert.assertTrue(task.generateStatements(null, connection, null, SqlDialect.ORACLE).get(0).startsWith("MERGE INTO"));
        Assert.assertTrue(task.generateStatements(null, connection, null, SqlDialect.MSSQL).get(0).startsWith("UPDATE cs SET"));
    }

    // -------------------------------------------------------------------------
    // JpaUpdate26_8_0_IdpMapperOrganizationIdTask
    // -------------------------------------------------------------------------

    @Test
    public void idpMapperOrganizationIsNotApplicableBeforeOrganizations() throws Exception {
        execute("CREATE TABLE REALM (ID VARCHAR(36) NOT NULL PRIMARY KEY)", "INSERT INTO REALM VALUES ('master')");

        Assert.assertFalse(new JpaUpdate26_8_0_IdpMapperOrganizationIdTask().isApplicable(connection, null, SqlDialect.H2));
        Assert.assertFalse(new JpaUpdate26_8_0_DomainIdpRoutingMigrationTask().isApplicable(connection, null, SqlDialect.H2));

        execute("CREATE TABLE ORG (ID VARCHAR(255) PRIMARY KEY, REALM_ID VARCHAR(255))");

        Assert.assertTrue(new JpaUpdate26_8_0_IdpMapperOrganizationIdTask().isApplicable(connection, null, SqlDialect.H2));
        // routing also needs the ORG_DOMAIN table
        Assert.assertFalse(new JpaUpdate26_8_0_DomainIdpRoutingMigrationTask().isApplicable(connection, null, SqlDialect.H2));
    }

    @Test
    public void idpMapperOrganizationIdIsRecordedFromTheLegacyKcOrgLink() throws Exception {
        createIdpMapperSchema(false);
        execute("INSERT INTO IDENTITY_PROVIDER VALUES ('idp1', 'master', 'alias1')",
                "INSERT INTO IDENTITY_PROVIDER_CONFIG VALUES ('idp1', 'kc.org', 'org1')",
                "INSERT INTO IDENTITY_PROVIDER_MAPPER VALUES ('m-org', 'alias1', 'master')",
                "INSERT INTO IDP_MAPPER_CONFIG VALUES ('m-org', 'groupType', 'ORGANIZATION')",
                // a mapper of another group type, one of another realm and one of an unlinked IdP are left alone
                "INSERT INTO IDENTITY_PROVIDER_MAPPER VALUES ('m-other-type', 'alias1', 'master')",
                "INSERT INTO IDP_MAPPER_CONFIG VALUES ('m-other-type', 'groupType', 'REALM')",
                "INSERT INTO IDENTITY_PROVIDER_MAPPER VALUES ('m-other-realm', 'alias1', 'second')",
                "INSERT INTO IDP_MAPPER_CONFIG VALUES ('m-other-realm', 'groupType', 'ORGANIZATION')",
                "INSERT INTO IDENTITY_PROVIDER_MAPPER VALUES ('m-unlinked', 'unlinked', 'master')",
                "INSERT INTO IDP_MAPPER_CONFIG VALUES ('m-unlinked', 'groupType', 'ORGANIZATION')");

        List<String> stmts = generate(new JpaUpdate26_8_0_IdpMapperOrganizationIdTask());

        Assert.assertEquals(stmts.toString(), 1, stmts.size());
        Assert.assertTrue(stmts.get(0), stmts.get(0).contains("'m-org'"));
        Assert.assertTrue(stmts.get(0), stmts.get(0).contains("'orgId'"));
        Assert.assertTrue(stmts.get(0), stmts.get(0).contains("'org1'"));
    }

    @Test
    public void idpMapperOrganizationIdIsReadFromTheOrganizationColumn() throws Exception {
        createIdpMapperSchema(true);
        execute("INSERT INTO IDENTITY_PROVIDER VALUES ('idp1', 'master', 'alias1', 'org9')",
                "INSERT INTO IDENTITY_PROVIDER_MAPPER VALUES ('m-org', 'alias1', 'master')",
                "INSERT INTO IDP_MAPPER_CONFIG VALUES ('m-org', 'groupType', 'ORGANIZATION')");

        List<String> stmts = generate(new JpaUpdate26_8_0_IdpMapperOrganizationIdTask());

        Assert.assertEquals(stmts.toString(), 1, stmts.size());
        Assert.assertTrue(stmts.get(0), stmts.get(0).contains("'org9'"));
    }

    @Test
    public void idpMapperOrganizationIdSkipsMappersThatAlreadyHaveIt() throws Exception {
        createIdpMapperSchema(true);
        execute("INSERT INTO IDENTITY_PROVIDER VALUES ('idp1', 'master', 'alias1', 'org9')",
                "INSERT INTO IDENTITY_PROVIDER_MAPPER VALUES ('m-org', 'alias1', 'master')",
                "INSERT INTO IDP_MAPPER_CONFIG VALUES ('m-org', 'groupType', 'ORGANIZATION')",
                "INSERT INTO IDP_MAPPER_CONFIG VALUES ('m-org', 'orgId', 'org9')");

        Assert.assertTrue(generate(new JpaUpdate26_8_0_IdpMapperOrganizationIdTask()).isEmpty());
    }

    @Test
    public void idpMapperOrganizationIdEmitsNothingWithoutOrganizationGroupMappers() throws Exception {
        createIdpMapperSchema(true);
        execute("INSERT INTO IDENTITY_PROVIDER VALUES ('idp1', 'master', 'alias1', 'org9')");

        Assert.assertTrue(generate(new JpaUpdate26_8_0_IdpMapperOrganizationIdTask()).isEmpty());
    }

    // -------------------------------------------------------------------------
    // helpers
    // -------------------------------------------------------------------------

    private void createMigrationModel() throws Exception {
        execute("CREATE TABLE REALM (ID VARCHAR(36) NOT NULL PRIMARY KEY)",
                "INSERT INTO REALM VALUES ('master')",
                "CREATE TABLE MIGRATION_MODEL (ID VARCHAR(36) NOT NULL PRIMARY KEY, VERSION VARCHAR(36), UPDATE_TIME BIGINT NOT NULL)");
    }

    private void createIdpMapperSchema(boolean withOrganizationColumn) throws Exception {
        execute("CREATE TABLE REALM (ID VARCHAR(36) NOT NULL PRIMARY KEY)",
                "INSERT INTO REALM VALUES ('master')",
                "CREATE TABLE ORG (ID VARCHAR(255) PRIMARY KEY, REALM_ID VARCHAR(255))",
                "CREATE TABLE IDENTITY_PROVIDER (INTERNAL_ID VARCHAR(36) PRIMARY KEY, REALM_ID VARCHAR(36), PROVIDER_ALIAS VARCHAR(255)"
                        + (withOrganizationColumn ? ", ORGANIZATION_ID VARCHAR(255)" : "") + ")",
                "CREATE TABLE IDENTITY_PROVIDER_CONFIG (IDENTITY_PROVIDER_ID VARCHAR(36), NAME VARCHAR(255), VALUE VARCHAR(255))",
                "CREATE TABLE IDENTITY_PROVIDER_MAPPER (ID VARCHAR(36) PRIMARY KEY, IDP_ALIAS VARCHAR(255), REALM_ID VARCHAR(36))",
                "CREATE TABLE IDP_MAPPER_CONFIG (IDP_MAPPER_ID VARCHAR(36), NAME VARCHAR(255), VALUE VARCHAR(255))");
    }

    private List<String> generate(JpaMigrationTask task) throws Exception {
        return new ArrayList<>(task.generateStatements(null, connection, null, SqlDialect.H2));
    }

    private void execute(String... sql) throws Exception {
        try (Statement st = connection.createStatement()) {
            for (String s : sql) {
                st.execute(s);
            }
        }
    }

    private String query(String sql) throws Exception {
        try (Statement st = connection.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            Assert.assertTrue(sql, rs.next());
            return rs.getString(1);
        }
    }
}
