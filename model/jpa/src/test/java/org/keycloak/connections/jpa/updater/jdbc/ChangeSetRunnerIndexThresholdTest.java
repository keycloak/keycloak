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
package org.keycloak.connections.jpa.updater.jdbc;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.keycloak.connections.jpa.updater.jdbc.manifest.ChangeSetDescriptor;
import org.keycloak.connections.jpa.updater.jdbc.manifest.ChangeSetStep;
import org.keycloak.connections.jpa.updater.jdbc.manifest.MigrationManifest;

import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

/**
 * Tests of the index creation threshold of {@link ChangeSetRunner}: an index is not created on a table with more rows
 * than the threshold, so that a migration does not block a large installation, but it is always part of an exported
 * script.
 */
public class ChangeSetRunnerIndexThresholdTest {

    private static final String INDEX_SQL = "CREATE INDEX IDX_BIG_NAME ON BIG_TABLE (NAME)";

    private Connection connection;

    @Before
    public void setUp() throws Exception {
        connection = DriverManager.getConnection("jdbc:h2:mem:" + UUID.randomUUID(), "sa", "");
        connection.setAutoCommit(false);
        try (Statement st = connection.createStatement()) {
            st.execute(HistoryTableManager.createTableSql(SqlDialect.H2, null, ChangeLogHistory.CHANGELOG_TABLE));
            st.execute("CREATE TABLE BIG_TABLE (ID INT NOT NULL PRIMARY KEY, NAME VARCHAR(20))");
            for (int i = 1; i <= 5; i++) {
                st.execute("INSERT INTO BIG_TABLE VALUES (" + i + ", 'n" + i + "')");
            }
        }
        connection.commit();
    }

    @After
    public void tearDown() throws Exception {
        connection.close();
    }

    @Test
    public void indexIsCreatedBelowTheThreshold() throws Exception {
        List<String> executed = run(10, false);

        Assert.assertTrue(executed.toString(), executed.contains(INDEX_SQL));
        Assert.assertTrue(indexExists());
    }

    @Test
    public void indexIsCreatedWhenTheRowCountEqualsTheThreshold() throws Exception {
        Assert.assertTrue(run(5, false).contains(INDEX_SQL));
    }

    @Test
    public void indexIsSkippedAboveTheThresholdButTheChangeSetIsStillRecorded() throws Exception {
        List<String> executed = run(4, false);

        Assert.assertFalse(executed.toString(), executed.contains(INDEX_SQL));
        Assert.assertFalse(indexExists());
        // the change-set is recorded as executed, which is why DatabaseIndexChecker has to report the missing index
        Assert.assertEquals(1, ChangeLogHistory.loadExecuted(connection, null, ChangeLogHistory.CHANGELOG_TABLE).size());
    }

    @Test
    public void aThresholdOfZeroDisablesTheCheck() throws Exception {
        Assert.assertTrue(run(0, false).contains(INDEX_SQL));
    }

    @Test
    public void exportAlwaysEmitsTheIndex() throws Exception {
        Assert.assertTrue(run(1, true).contains(INDEX_SQL));
    }

    @Test
    public void indexWithoutATableNameIsNotSubjectToTheThreshold() throws Exception {
        List<String> executed = run(1, false, null);

        Assert.assertTrue(executed.toString(), executed.contains(INDEX_SQL));
    }

    @Test
    public void rowCountThatCannotBeDeterminedDoesNotSkipTheIndex() throws Exception {
        // the table named by the step does not exist, so counting fails and the index SQL is attempted
        List<String> executed = run(1, false, "MISSING_TABLE");

        Assert.assertTrue(executed.toString(), executed.contains(INDEX_SQL));
    }

    private List<String> run(long threshold, boolean exportMode) throws Exception {
        return run(threshold, exportMode, "BIG_TABLE");
    }

    private List<String> run(long threshold, boolean exportMode, String stepTableName) throws Exception {
        ChangeSetStep step = new ChangeSetStep();
        step.setType("createIndex");
        step.setTableName(stepTableName);
        step.setIndexName("IDX_BIG_NAME");
        step.setStatements(Map.of(SqlDialect.H2.manifestKey(), List.of(INDEX_SQL)));

        ChangeSetDescriptor cs = new ChangeSetDescriptor();
        cs.setId("create-big-index");
        cs.setAuthor("test");
        cs.setChangeLogFile("test.xml");
        cs.getSteps().add(step);
        MigrationManifest manifest = new MigrationManifest();
        manifest.getChangeSets().add(cs);

        List<String> executed = new ArrayList<>();
        SqlSink sink = new SqlSink() {
            @Override
            public void execute(String sql, String changeSetId) throws java.sql.SQLException {
                executed.add(sql);
                if (!exportMode && sql.startsWith("CREATE INDEX")) {
                    try (Statement st = connection.createStatement()) {
                        st.execute(sql);
                    }
                }
            }

            @Override
            public void comment(String text) {
            }

            @Override
            public boolean isExportMode() {
                return exportMode;
            }
        };

        new ChangeSetRunner(connection, null, ChangeLogHistory.CHANGELOG_TABLE, SqlDialect.H2, manifest, threshold)
                .run(sink, new HashSet<>(), "1234567890", 0);
        return executed;
    }

    private boolean indexExists() throws Exception {
        try (Statement st = connection.createStatement();
             ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM INFORMATION_SCHEMA.INDEXES WHERE INDEX_NAME = 'IDX_BIG_NAME'")) {
            rs.next();
            return rs.getInt(1) > 0;
        }
    }
}
