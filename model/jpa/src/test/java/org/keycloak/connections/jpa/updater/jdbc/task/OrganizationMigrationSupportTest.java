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
import java.sql.Statement;
import java.util.List;

import org.keycloak.connections.jpa.updater.jdbc.SqlDialect;
import org.keycloak.connections.jpa.updater.jdbc.task.OrganizationMigrationSupport.IdpOrganizationLink;

import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

/**
 * Tests for {@link OrganizationMigrationSupport} and the domain-routing migration task
 * {@link JpaUpdate26_8_0_DomainIdpRoutingMigrationTask}, covering both the 25.x {@code kc.org}
 * config fallback path and the 26.0+ {@code IDENTITY_PROVIDER.ORGANIZATION_ID} path.
 */
public class OrganizationMigrationSupportTest {

    private static final String H2_URL = "jdbc:h2:mem:org_migration_test;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE;NON_KEYWORDS=VALUE";

    private Connection connection;

    @Before
    public void setUp() throws Exception {
        connection = DriverManager.getConnection(H2_URL, "sa", "");
        connection.setAutoCommit(true);
        createMinimalSchema(connection);
    }

    @After
    public void tearDown() throws Exception {
        try (Statement st = connection.createStatement()) {
            st.execute("DROP TABLE IF EXISTS IDENTITY_PROVIDER_CONFIG");
            st.execute("DROP TABLE IF EXISTS IDENTITY_PROVIDER");
            st.execute("DROP TABLE IF EXISTS ORG_IDENTITY_PROVIDER");
            st.execute("DROP TABLE IF EXISTS ORG_DOMAIN");
            st.execute("DROP TABLE IF EXISTS ORG");
        }
        connection.close();
    }

    // -------------------------------------------------------------------------
    // OrganizationMigrationSupport.getIdpOrganizationLinks
    // -------------------------------------------------------------------------

    /**
     * When the pre-upgrade database (25.x) does not have {@code IDENTITY_PROVIDER.ORGANIZATION_ID},
     * links are read from the {@code kc.org} entry in {@code IDENTITY_PROVIDER_CONFIG}.
     */
    @Test
    public void testGetIdpOrganizationLinksFromKcOrgConfig() throws Exception {
        // Insert an IdP linked to an org via the kc.org config entry (25.x layout)
        try (Statement st = connection.createStatement()) {
            st.execute("INSERT INTO IDENTITY_PROVIDER (INTERNAL_ID, REALM_ID, PROVIDER_ALIAS)"
                    + " VALUES ('idp-1', 'realm-1', 'alias-1')");
            st.execute("INSERT INTO IDENTITY_PROVIDER_CONFIG (IDENTITY_PROVIDER_ID, NAME, VALUE)"
                    + " VALUES ('idp-1', 'kc.org', 'org-1')");
            // Another config entry that should not be picked up
            st.execute("INSERT INTO IDENTITY_PROVIDER_CONFIG (IDENTITY_PROVIDER_ID, NAME, VALUE)"
                    + " VALUES ('idp-1', 'other.key', 'ignored')");
            // An IdP with no kc.org entry — not linked to any org
            st.execute("INSERT INTO IDENTITY_PROVIDER (INTERNAL_ID, REALM_ID, PROVIDER_ALIAS)"
                    + " VALUES ('idp-2', 'realm-1', 'alias-2')");
        }

        List<IdpOrganizationLink> links = OrganizationMigrationSupport.getIdpOrganizationLinks(connection, null);

        Assert.assertEquals(1, links.size());
        IdpOrganizationLink link = links.get(0);
        Assert.assertEquals("idp-1", link.idpInternalId());
        Assert.assertEquals("realm-1", link.realmId());
        Assert.assertEquals("alias-1", link.idpAlias());
        Assert.assertEquals("org-1", link.organizationId());
    }

    /**
     * When the database already has {@code IDENTITY_PROVIDER.ORGANIZATION_ID} (26.0+), links are
     * read directly from that column instead of from {@code IDENTITY_PROVIDER_CONFIG}.
     */
    @Test
    public void testGetIdpOrganizationLinksFromOrganizationIdColumn() throws Exception {
        try (Statement st = connection.createStatement()) {
            st.execute("ALTER TABLE IDENTITY_PROVIDER ADD COLUMN ORGANIZATION_ID VARCHAR(36)");
            st.execute("INSERT INTO IDENTITY_PROVIDER (INTERNAL_ID, REALM_ID, PROVIDER_ALIAS, ORGANIZATION_ID)"
                    + " VALUES ('idp-1', 'realm-1', 'alias-1', 'org-1')");
            // NULL ORGANIZATION_ID must not be returned
            st.execute("INSERT INTO IDENTITY_PROVIDER (INTERNAL_ID, REALM_ID, PROVIDER_ALIAS, ORGANIZATION_ID)"
                    + " VALUES ('idp-2', 'realm-1', 'alias-2', NULL)");
            // A kc.org config entry that must NOT be used once the column exists
            st.execute("INSERT INTO IDENTITY_PROVIDER_CONFIG (IDENTITY_PROVIDER_ID, NAME, VALUE)"
                    + " VALUES ('idp-2', 'kc.org', 'org-9')");
        }

        List<IdpOrganizationLink> links = OrganizationMigrationSupport.getIdpOrganizationLinks(connection, null);

        Assert.assertEquals(1, links.size());
        Assert.assertEquals("idp-1", links.get(0).idpInternalId());
        Assert.assertEquals("org-1", links.get(0).organizationId());
    }

    /**
     * A {@code kc.org} entry with an empty value must not produce a link.
     */
    @Test
    public void testGetIdpOrganizationLinksIgnoresEmptyOrgId() throws Exception {
        try (Statement st = connection.createStatement()) {
            st.execute("INSERT INTO IDENTITY_PROVIDER (INTERNAL_ID, REALM_ID, PROVIDER_ALIAS)"
                    + " VALUES ('idp-1', 'realm-1', 'alias-1')");
            st.execute("INSERT INTO IDENTITY_PROVIDER_CONFIG (IDENTITY_PROVIDER_ID, NAME, VALUE)"
                    + " VALUES ('idp-1', 'kc.org', '')");
        }

        List<IdpOrganizationLink> links = OrganizationMigrationSupport.getIdpOrganizationLinks(connection, null);
        Assert.assertTrue("Empty kc.org value should produce no link", links.isEmpty());
    }

    // -------------------------------------------------------------------------
    // JpaUpdate26_8_0_DomainIdpRoutingMigrationTask — specific domain routing
    // -------------------------------------------------------------------------

    /**
     * When an IdP is linked to an org via {@code kc.org} (25.x layout) and has a specific
     * {@code kc.org.domain} config entry, the routing task emits an UPDATE for the matching domain row.
     */
    @Test
    public void testDomainRoutingMigrationSpecificDomainFromKcOrg() throws Exception {
        try (Statement st = connection.createStatement()) {
            createOrgSchema(st);
            st.execute("INSERT INTO ORG (ID, REALM_ID, NAME, ENABLED) VALUES ('org-1', 'realm-1', 'Acme', TRUE)");
            st.execute("INSERT INTO ORG_DOMAIN (ID, ORG_ID, NAME, VERIFIED) VALUES ('dom-1', 'org-1', 'acme.com', TRUE)");
            st.execute("INSERT INTO IDENTITY_PROVIDER (INTERNAL_ID, REALM_ID, PROVIDER_ALIAS)"
                    + " VALUES ('idp-1', 'realm-1', 'alias-1')");
            // 25.x layout: org link via kc.org config
            st.execute("INSERT INTO IDENTITY_PROVIDER_CONFIG (IDENTITY_PROVIDER_ID, NAME, VALUE)"
                    + " VALUES ('idp-1', 'kc.org', 'org-1')");
            // Specific domain routing
            st.execute("INSERT INTO IDENTITY_PROVIDER_CONFIG (IDENTITY_PROVIDER_ID, NAME, VALUE)"
                    + " VALUES ('idp-1', 'kc.org.domain', 'acme.com')");
        }

        JpaUpdate26_8_0_DomainIdpRoutingMigrationTask task = new JpaUpdate26_8_0_DomainIdpRoutingMigrationTask();
        List<String> stmts = task.generateStatements(null, connection, null, SqlDialect.H2);

        // Must include an INSERT into ORG_IDENTITY_PROVIDER for the idp-1 → org-1 link
        Assert.assertTrue("Expected ORG_IDENTITY_PROVIDER INSERT", stmts.stream().anyMatch(
                s -> s.contains("ORG_IDENTITY_PROVIDER") && s.contains("'org-1'") && s.contains("'idp-1'")));
        // Must include an UPDATE on ORG_DOMAIN for the specific domain
        Assert.assertTrue("Expected ORG_DOMAIN UPDATE for dom-1", stmts.stream().anyMatch(
                s -> s.contains("UPDATE") && s.contains("ORG_DOMAIN") && s.contains("'dom-1'")));
    }

    /**
     * When the {@code kc.org.domain} value is {@code ANY}, all org domains (minus excluded ones)
     * get the IdP routed to them.
     */
    @Test
    public void testDomainRoutingMigrationAnyDomainWithExclusion() throws Exception {
        try (Statement st = connection.createStatement()) {
            createOrgSchema(st);
            st.execute("INSERT INTO ORG (ID, REALM_ID, NAME, ENABLED) VALUES ('org-1', 'realm-1', 'Acme', TRUE)");
            st.execute("INSERT INTO ORG_DOMAIN (ID, ORG_ID, NAME, VERIFIED) VALUES ('dom-1', 'org-1', 'acme.com', TRUE)");
            st.execute("INSERT INTO ORG_DOMAIN (ID, ORG_ID, NAME, VERIFIED) VALUES ('dom-2', 'org-1', 'acme.net', TRUE)");
            st.execute("INSERT INTO IDENTITY_PROVIDER (INTERNAL_ID, REALM_ID, PROVIDER_ALIAS)"
                    + " VALUES ('idp-1', 'realm-1', 'alias-1')");
            st.execute("INSERT INTO IDENTITY_PROVIDER_CONFIG (IDENTITY_PROVIDER_ID, NAME, VALUE)"
                    + " VALUES ('idp-1', 'kc.org', 'org-1')");
            st.execute("INSERT INTO IDENTITY_PROVIDER_CONFIG (IDENTITY_PROVIDER_ID, NAME, VALUE)"
                    + " VALUES ('idp-1', 'kc.org.domain', 'ANY')");
            // acme.net is excluded; only acme.com should be routed
            st.execute("INSERT INTO IDENTITY_PROVIDER_CONFIG (IDENTITY_PROVIDER_ID, NAME, VALUE)"
                    + " VALUES ('idp-1', 'kc.org.excluded.domains', 'acme.net')");
        }

        JpaUpdate26_8_0_DomainIdpRoutingMigrationTask task = new JpaUpdate26_8_0_DomainIdpRoutingMigrationTask();
        List<String> stmts = task.generateStatements(null, connection, null, SqlDialect.H2);

        long domainUpdates = stmts.stream().filter(s -> s.contains("UPDATE") && s.contains("ORG_DOMAIN")).count();
        Assert.assertEquals("Only the non-excluded domain should be routed", 1, domainUpdates);
        Assert.assertTrue("Expected UPDATE for dom-1 (acme.com)", stmts.stream().anyMatch(
                s -> s.contains("UPDATE") && s.contains("ORG_DOMAIN") && s.contains("'dom-1'")));
        Assert.assertFalse("dom-2 (acme.net) must not be routed", stmts.stream().anyMatch(
                s -> s.contains("UPDATE") && s.contains("ORG_DOMAIN") && s.contains("'dom-2'")));
    }

    /**
     * Two organizations whose IdPs exclude the same domain must not produce a row for it: a row owned by one
     * organization would clash with the same exclusion of the other (UK_ORG_DOMAIN_REALM_NAME). Excluded domains are
     * simply not routed, and no ORG_DOMAIN row is inserted for them.
     */
    @Test
    public void testTwoOrgsExcludingTheSameDomainDoNotInsertDomainRows() throws Exception {
        try (Statement st = connection.createStatement()) {
            createOrgSchema(st);
            st.execute("INSERT INTO ORG (ID, REALM_ID, NAME, ENABLED) VALUES ('org-1', 'realm-1', 'One', TRUE)");
            st.execute("INSERT INTO ORG (ID, REALM_ID, NAME, ENABLED) VALUES ('org-2', 'realm-1', 'Two', TRUE)");
            st.execute("INSERT INTO ORG_DOMAIN (ID, ORG_ID, NAME, VERIFIED) VALUES ('dom-1', 'org-1', 'corp1.com', TRUE)");
            st.execute("INSERT INTO ORG_DOMAIN (ID, ORG_ID, NAME, VERIFIED) VALUES ('dom-2', 'org-2', 'corp2.com', TRUE)");
            for (String n : new String[] { "1", "2" }) {
                st.execute("INSERT INTO IDENTITY_PROVIDER (INTERNAL_ID, REALM_ID, PROVIDER_ALIAS)"
                        + " VALUES ('idp-" + n + "', 'realm-1', 'alias-" + n + "')");
                st.execute("INSERT INTO IDENTITY_PROVIDER_CONFIG (IDENTITY_PROVIDER_ID, NAME, VALUE)"
                        + " VALUES ('idp-" + n + "', 'kc.org', 'org-" + n + "')");
                st.execute("INSERT INTO IDENTITY_PROVIDER_CONFIG (IDENTITY_PROVIDER_ID, NAME, VALUE)"
                        + " VALUES ('idp-" + n + "', 'kc.org.domain', 'ANY')");
                st.execute("INSERT INTO IDENTITY_PROVIDER_CONFIG (IDENTITY_PROVIDER_ID, NAME, VALUE)"
                        + " VALUES ('idp-" + n + "', 'kc.org.excluded.domains', 'gmail.com')");
            }
        }

        List<String> stmts = new JpaUpdate26_8_0_DomainIdpRoutingMigrationTask()
                .generateStatements(null, connection, null, SqlDialect.H2);

        Assert.assertFalse("Excluded domains not owned by any org must not be inserted", stmts.stream().anyMatch(
                s -> s.startsWith("INSERT INTO ORG_DOMAIN")));
        Assert.assertEquals("Each organization's own domain is routed to its IdP", 2,
                stmts.stream().filter(s -> s.startsWith("UPDATE ORG_DOMAIN")).count());
    }

    /**
     * A domain that is both owned by the organization and listed as excluded stays unrouted, while the other domains of
     * the organization are routed.
     */
    @Test
    public void testExcludedDomainOwnedByTheOrgIsNotRouted() throws Exception {
        try (Statement st = connection.createStatement()) {
            createOrgSchema(st);
            st.execute("INSERT INTO ORG (ID, REALM_ID, NAME, ENABLED) VALUES ('org-1', 'realm-1', 'Acme', TRUE)");
            st.execute("INSERT INTO ORG_DOMAIN (ID, ORG_ID, NAME, VERIFIED) VALUES ('dom-1', 'org-1', 'corp.com', TRUE)");
            st.execute("INSERT INTO ORG_DOMAIN (ID, ORG_ID, NAME, VERIFIED) VALUES ('dom-2', 'org-1', 'gmail.com', TRUE)");
            st.execute("INSERT INTO IDENTITY_PROVIDER (INTERNAL_ID, REALM_ID, PROVIDER_ALIAS)"
                    + " VALUES ('idp-1', 'realm-1', 'alias-1')");
            st.execute("INSERT INTO IDENTITY_PROVIDER_CONFIG (IDENTITY_PROVIDER_ID, NAME, VALUE)"
                    + " VALUES ('idp-1', 'kc.org', 'org-1')");
            st.execute("INSERT INTO IDENTITY_PROVIDER_CONFIG (IDENTITY_PROVIDER_ID, NAME, VALUE)"
                    + " VALUES ('idp-1', 'kc.org.domain', 'ANY')");
            st.execute("INSERT INTO IDENTITY_PROVIDER_CONFIG (IDENTITY_PROVIDER_ID, NAME, VALUE)"
                    + " VALUES ('idp-1', 'kc.org.excluded.domains', 'gmail.com, other.com')");
        }

        List<String> stmts = new JpaUpdate26_8_0_DomainIdpRoutingMigrationTask()
                .generateStatements(null, connection, null, SqlDialect.H2);

        Assert.assertEquals(1, stmts.stream().filter(s -> s.startsWith("UPDATE ORG_DOMAIN")).count());
        Assert.assertTrue(stmts.stream().anyMatch(s -> s.startsWith("UPDATE ORG_DOMAIN") && s.contains("'dom-1'")));
        Assert.assertFalse(stmts.stream().anyMatch(s -> s.startsWith("UPDATE ORG_DOMAIN") && s.contains("'dom-2'")));
    }

    /**
     * An IdP with a {@code kc.org.domain} config but no {@code kc.org} entry (not linked to any
     * organisation) must not produce any domain routing statements.
     */
    @Test
    public void testDomainRoutingMigrationUnlinkedIdpProducesNoDomainRouting() throws Exception {
        try (Statement st = connection.createStatement()) {
            createOrgSchema(st);
            st.execute("INSERT INTO ORG (ID, REALM_ID, NAME, ENABLED) VALUES ('org-1', 'realm-1', 'Acme', TRUE)");
            st.execute("INSERT INTO ORG_DOMAIN (ID, ORG_ID, NAME, VERIFIED) VALUES ('dom-1', 'org-1', 'acme.com', TRUE)");
            st.execute("INSERT INTO IDENTITY_PROVIDER (INTERNAL_ID, REALM_ID, PROVIDER_ALIAS)"
                    + " VALUES ('idp-unlinked', 'realm-1', 'alias-u')");
            // Has kc.org.domain but NO kc.org — not linked to any org
            st.execute("INSERT INTO IDENTITY_PROVIDER_CONFIG (IDENTITY_PROVIDER_ID, NAME, VALUE)"
                    + " VALUES ('idp-unlinked', 'kc.org.domain', 'acme.com')");
        }

        JpaUpdate26_8_0_DomainIdpRoutingMigrationTask task = new JpaUpdate26_8_0_DomainIdpRoutingMigrationTask();
        List<String> stmts = task.generateStatements(null, connection, null, SqlDialect.H2);

        Assert.assertFalse("Unlinked IdP must not produce domain routing", stmts.stream().anyMatch(
                s -> s.contains("UPDATE") && s.contains("ORG_DOMAIN")));
        Assert.assertFalse("Unlinked IdP must not produce ORG_IDENTITY_PROVIDER insert", stmts.stream().anyMatch(
                s -> s.contains("ORG_IDENTITY_PROVIDER")));
    }

    /**
     * When the database already uses the 26.0+ layout ({@code IDENTITY_PROVIDER.ORGANIZATION_ID}),
     * links are read from that column and domain routing statements are still generated correctly.
     */
    @Test
    public void testDomainRoutingMigrationWithOrganizationIdColumn() throws Exception {
        try (Statement st = connection.createStatement()) {
            st.execute("ALTER TABLE IDENTITY_PROVIDER ADD COLUMN ORGANIZATION_ID VARCHAR(36)");
            createOrgSchema(st);
            st.execute("INSERT INTO ORG (ID, REALM_ID, NAME, ENABLED) VALUES ('org-1', 'realm-1', 'Acme', TRUE)");
            st.execute("INSERT INTO ORG_DOMAIN (ID, ORG_ID, NAME, VERIFIED) VALUES ('dom-1', 'org-1', 'acme.com', TRUE)");
            st.execute("INSERT INTO IDENTITY_PROVIDER (INTERNAL_ID, REALM_ID, PROVIDER_ALIAS, ORGANIZATION_ID)"
                    + " VALUES ('idp-1', 'realm-1', 'alias-1', 'org-1')");
            st.execute("INSERT INTO IDENTITY_PROVIDER_CONFIG (IDENTITY_PROVIDER_ID, NAME, VALUE)"
                    + " VALUES ('idp-1', 'kc.org.domain', 'acme.com')");
        }

        JpaUpdate26_8_0_DomainIdpRoutingMigrationTask task = new JpaUpdate26_8_0_DomainIdpRoutingMigrationTask();
        List<String> stmts = task.generateStatements(null, connection, null, SqlDialect.H2);

        Assert.assertTrue("Expected ORG_IDENTITY_PROVIDER INSERT", stmts.stream().anyMatch(
                s -> s.contains("ORG_IDENTITY_PROVIDER") && s.contains("'org-1'") && s.contains("'idp-1'")));
        Assert.assertTrue("Expected ORG_DOMAIN UPDATE for dom-1", stmts.stream().anyMatch(
                s -> s.contains("UPDATE") && s.contains("ORG_DOMAIN") && s.contains("'dom-1'")));
    }

    // -------------------------------------------------------------------------
    // Schema helpers
    // -------------------------------------------------------------------------

    private static void createMinimalSchema(Connection conn) throws Exception {
        try (Statement st = conn.createStatement()) {
            st.execute("CREATE TABLE IF NOT EXISTS IDENTITY_PROVIDER ("
                    + "INTERNAL_ID VARCHAR(36) NOT NULL PRIMARY KEY, "
                    + "REALM_ID VARCHAR(36) NOT NULL, "
                    + "PROVIDER_ALIAS VARCHAR(255) NOT NULL)");
            st.execute("CREATE TABLE IF NOT EXISTS IDENTITY_PROVIDER_CONFIG ("
                    + "IDENTITY_PROVIDER_ID VARCHAR(36) NOT NULL, "
                    + "NAME VARCHAR(255) NOT NULL, "
                    + "VALUE CLOB)");
        }
    }

    private static void createOrgSchema(Statement st) throws Exception {
        st.execute("CREATE TABLE IF NOT EXISTS ORG ("
                + "ID VARCHAR(36) NOT NULL PRIMARY KEY, "
                + "REALM_ID VARCHAR(36) NOT NULL, "
                + "NAME VARCHAR(255) NOT NULL, "
                + "ENABLED BOOLEAN NOT NULL)");
        st.execute("CREATE TABLE IF NOT EXISTS ORG_DOMAIN ("
                + "ID VARCHAR(36) NOT NULL PRIMARY KEY, "
                + "ORG_ID VARCHAR(36) NOT NULL, "
                + "NAME VARCHAR(255) NOT NULL, "
                + "VERIFIED BOOLEAN NOT NULL)");
        st.execute("CREATE TABLE IF NOT EXISTS ORG_IDENTITY_PROVIDER ("
                + "ORGANIZATION_ID VARCHAR(36) NOT NULL, "
                + "IDENTITY_PROVIDER_ID VARCHAR(36) NOT NULL, "
                + "AUTO_MEMBERSHIP BOOLEAN NOT NULL, "
                + "MEMBERSHIP_TYPE VARCHAR(255) NOT NULL)");
    }
}
