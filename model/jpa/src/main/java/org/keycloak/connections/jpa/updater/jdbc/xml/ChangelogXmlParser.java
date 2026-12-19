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

import java.io.InputStream;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;

import org.keycloak.connections.jpa.updater.jdbc.ChangeLogHistory.ChangeSetKey;
import org.keycloak.connections.jpa.updater.jdbc.SqlDialect;
import org.keycloak.connections.jpa.updater.jdbc.manifest.ChangeSetDescriptor;
import org.keycloak.connections.jpa.updater.jdbc.manifest.ChangeSetStep;
import org.keycloak.connections.jpa.updater.jdbc.manifest.ExpectedIndexDescriptor;
import org.keycloak.connections.jpa.updater.jdbc.manifest.MigrationManifest;
import org.keycloak.connections.jpa.updater.jdbc.manifest.PreconditionContainerDescriptor;
import org.keycloak.connections.jpa.updater.jdbc.manifest.PreconditionDescriptor;
import org.keycloak.connections.jpa.updater.jdbc.xml.ChangelogSqlGenerator.AppendOp;
import org.keycloak.connections.jpa.updater.jdbc.xml.ChangelogSqlGenerator.ModifyOp;
import org.keycloak.connections.jpa.updater.jdbc.xml.ChangelogSqlGenerator.ModifySqlRule;
import org.keycloak.connections.jpa.updater.jdbc.xml.ChangelogSqlGenerator.PrependOp;
import org.keycloak.connections.jpa.updater.jdbc.xml.ChangelogSqlGenerator.RegExpReplaceOp;
import org.keycloak.connections.jpa.updater.jdbc.xml.ChangelogSqlGenerator.ReplaceOp;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

public class ChangelogXmlParser {

    private static final DocumentBuilderFactory DBF;
    static {
        DBF = DocumentBuilderFactory.newInstance();
        DBF.setNamespaceAware(false);
        try {
            DBF.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        } catch (Exception e) {
            throw new RuntimeException("Failed to initialize DocumentBuilderFactory", e);
        }
    }

    private static final SqlDialect[] SUPPORTED_DIALECTS = {
            SqlDialect.POSTGRESQL,
            SqlDialect.MYSQL,
            SqlDialect.MARIADB,
            SqlDialect.ORACLE,
            SqlDialect.MSSQL,
            SqlDialect.H2
    };

    public static MigrationManifest parse(String rootChangelogResource, ClassLoader classLoader) {
        return parse(rootChangelogResource, classLoader, null);
    }

    /**
     * @param schema the configured schema that the SQL of the manifest names for the tables where the dialect needs it
     *               (see {@link SqlDialect#tableRef(String, String)}), so the manifest is specific to it; {@code null}
     *               for none
     */
    public static MigrationManifest parse(String rootChangelogResource, ClassLoader classLoader, String schema) {
        MigrationManifest manifest = new MigrationManifest();

        Map<SqlDialect, Map<String, ExpectedIndexDescriptor>> dialectExpectedIndexes = new HashMap<>();
        Map<SqlDialect, Set<ChangeSetKey>> dialectExecutedChangeSets = new HashMap<>();
        for (SqlDialect dialect : SUPPORTED_DIALECTS) {
            dialectExpectedIndexes.put(dialect, new LinkedHashMap<>());
            dialectExecutedChangeSets.put(dialect, new HashSet<>());
        }

        Set<String> visited = new HashSet<>();
        parseChangelogFile(rootChangelogResource, classLoader, schema, manifest, visited, dialectExpectedIndexes,
                dialectExecutedChangeSets);

        for (SqlDialect dialect : SUPPORTED_DIALECTS) {
            manifest.getExpectedIndexes().put(dialect.manifestKey(),
                    new ArrayList<>(dialectExpectedIndexes.get(dialect).values()));
        }

        return manifest;
    }

    private static void parseChangelogFile(String resourcePath, ClassLoader classLoader, String schema,
            MigrationManifest manifest, Set<String> visited,
            Map<SqlDialect, Map<String, ExpectedIndexDescriptor>> dialectExpectedIndexes,
            Map<SqlDialect, Set<ChangeSetKey>> dialectExecutedChangeSets) {
        if (!visited.add(resourcePath)) {
            return;
        }

        InputStream is = classLoader.getResourceAsStream(resourcePath);
        if (is == null) {
            throw new IllegalArgumentException("Changelog file not found on classpath: " + resourcePath);
        }

        Document doc;
        try (is) {
            DocumentBuilder db = DBF.newDocumentBuilder();
            doc = db.parse(is);
        } catch (Exception e) {
            throw new RuntimeException("Failed to parse changelog XML: " + resourcePath, e);
        }

        Element root = doc.getDocumentElement();
        if (!"databaseChangeLog".equals(root.getTagName())) {
            throw new IllegalArgumentException("Unsupported root element <" + root.getTagName() + "> in changelog "
                    + resourcePath + "; expected <databaseChangeLog>");
        }
        if (root.hasAttribute("xmlns") && !ChangelogSchema.NAMESPACE.equals(root.getAttribute("xmlns"))) {
            throw new IllegalArgumentException("Unsupported namespace '" + root.getAttribute("xmlns") + "' in changelog "
                    + resourcePath + "; expected '" + ChangelogSchema.NAMESPACE + "', which is described by "
                    + ChangelogSchema.SCHEMA_LOCATION);
        }
        try {
            ChangelogSchema.CHANGELOG.validate(root);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Unsupported changelog " + resourcePath + ": " + e.getMessage(), e);
        }
        // Liquibase's logicalFilePath overrides the file name recorded in the history table
        String historyFilePath = root.hasAttribute("logicalFilePath") ? root.getAttribute("logicalFilePath") : resourcePath;
        NodeList nl = root.getChildNodes();
        for (int i = 0; i < nl.getLength(); i++) {
            Node n = nl.item(i);
            if (n.getNodeType() != Node.ELEMENT_NODE) {
                continue;
            }
            Element el = (Element) n;
            String tagName = el.getTagName();

            if ("include".equals(tagName)) {
                String includedFile = el.getAttribute("file");
                boolean relative = "true".equalsIgnoreCase(el.getAttribute("relativeToChangelogFile"));
                String targetPath = includedFile;
                if (relative) {
                    Path parent = Paths.get(resourcePath).getParent();
                    targetPath = (parent != null ? parent.resolve(includedFile) : Paths.get(includedFile))
                            .normalize().toString().replace('\\', '/');
                }
                parseChangelogFile(targetPath, classLoader, schema, manifest, visited, dialectExpectedIndexes,
                        dialectExecutedChangeSets);
            } else if ("changeSet".equals(tagName)) {
                ChangeSetDescriptor cs = parseChangeSet(el, historyFilePath, schema, dialectExpectedIndexes,
                        dialectExecutedChangeSets);
                cs.setOrder(manifest.getChangeSets().size() + 1);
                manifest.getChangeSets().add(cs);
            }
        }
    }

    private static ChangeSetDescriptor parseChangeSet(Element csElement, String filePath, String schema,
            Map<SqlDialect, Map<String, ExpectedIndexDescriptor>> dialectExpectedIndexes,
            Map<SqlDialect, Set<ChangeSetKey>> dialectExecutedChangeSets) {
        ChangeSetDescriptor cs = new ChangeSetDescriptor();
        cs.setId(csElement.getAttribute("id"));
        cs.setAuthor(csElement.getAttribute("author"));
        cs.setChangeLogFile(filePath);
        // The attributes and elements of the change-set have been validated against ChangelogSchema.
        cs.setCheckSum("9:00000000000000000000000000000000");

        if (csElement.hasAttribute("dbms")) {
            String[] parts = csElement.getAttribute("dbms").split("[,\\s]+");
            Set<String> dbmsSet = new HashSet<>();
            for (String p : parts) {
                if (!p.isBlank()) {
                    dbmsSet.add(p.trim().toLowerCase());
                }
            }
            cs.setDbms(dbmsSet);
        }

        Element preConditionsElement = ChangelogSqlGenerator.getFirstChild(csElement, "preConditions");
        if (preConditionsElement != null) {
            cs.setPreConditions(parsePreConditions(preConditionsElement));
        }
        // Whether the change-set applies is decided once, against the expected indexes as they were before the change-set:
        // its own steps change them, which must not influence its preconditions (a drop and re-create of the same index).
        Map<SqlDialect, Boolean> applies = new HashMap<>();
        for (SqlDialect dialect : SUPPORTED_DIALECTS) {
            applies.put(dialect, appliesToDialect(cs, dialect, dialectExecutedChangeSets.get(dialect),
                    dialectExpectedIndexes.get(dialect)));
        }

        List<ModifySqlRule> modifyRules = new ArrayList<>();
        List<Element> modifySqlElements = ChangelogSqlGenerator.getChildren(csElement, "modifySql");
        for (Element modEl : modifySqlElements) {
            String dbms = modEl.hasAttribute("dbms") ? modEl.getAttribute("dbms") : null;
            List<ModifyOp> ops = new ArrayList<>();
            for (Element opEl : ChangelogSqlGenerator.getChildren(modEl, null)) {
                switch (opEl.getTagName()) {
                    case "replace" -> ops.add(new ReplaceOp(opEl.getAttribute("replace"), opEl.getAttribute("with")));
                    case "regExpReplace" -> ops.add(new RegExpReplaceOp(Pattern.compile(opEl.getAttribute("replace")), opEl.getAttribute("with")));
                    case "append" -> ops.add(new AppendOp(opEl.getAttribute("value")));
                    case "prepend" -> ops.add(new PrependOp(opEl.getAttribute("value")));
                    default -> throw new IllegalArgumentException("Unsupported modifySql operation: " + opEl.getTagName());
                }
            }
            modifyRules.add(new ModifySqlRule(dbms, ops));
        }

        NodeList nl = csElement.getChildNodes();
        for (int i = 0; i < nl.getLength(); i++) {
            Node n = nl.item(i);
            if (n.getNodeType() != Node.ELEMENT_NODE) {
                continue;
            }
            Element el = (Element) n;
            String tagName = el.getTagName();

            if ("preConditions".equals(tagName)) {
                // parsed above
            } else if ("customChange".equals(tagName)) {
                String className = el.getAttribute("class");
                if (className == null || className.isBlank()) {
                    throw new IllegalArgumentException("customChange element missing 'class' attribute in changeSet " + cs.getId());
                }
                ChangeSetStep step = ChangeSetStep.customTask(className);
                step.setModifySql(modifyRules);
                cs.getSteps().add(step);
                cs.setCustomTask(true);
            } else if ("modifySql".equals(tagName)) {
                // Handled separately
            } else if ("createIndex".equals(tagName)) {
                String tableName = el.getAttribute("tableName");
                String indexName = el.getAttribute("indexName");
                ChangeSetStep step = new ChangeSetStep();
                step.setType("createIndex");
                step.setTableName(tableName);
                step.setIndexName(indexName);
                Map<String, List<String>> stmtsByDialect = new LinkedHashMap<>();
                for (SqlDialect dialect : SUPPORTED_DIALECTS) {
                    List<String> sqls = ChangelogSqlGenerator.generateSql(el, dialect, schema, modifyRules);
                    if (!sqls.isEmpty()) {
                        stmtsByDialect.put(dialect.manifestKey(), sqls);
                        if (applies.get(dialect)) {
                            String mainSql = sqls.get(0);
                            dialectExpectedIndexes.get(dialect).put(indexName.toUpperCase(),
                                    new ExpectedIndexDescriptor(tableName, indexName, mainSql));
                        }
                    }
                }
                step.setStatements(stmtsByDialect);
                cs.getSteps().add(step);
            } else if ("dropIndex".equals(tagName)) {
                String indexName = el.getAttribute("indexName");
                for (SqlDialect dialect : SUPPORTED_DIALECTS) {
                    if (applies.get(dialect)) {
                        dialectExpectedIndexes.get(dialect).remove(indexName.toUpperCase());
                    }
                }
                Map<String, List<String>> stmtsByDialect = new LinkedHashMap<>();
                boolean hasAny = false;
                for (SqlDialect dialect : SUPPORTED_DIALECTS) {
                    List<String> sqls = ChangelogSqlGenerator.generateSql(el, dialect, schema, modifyRules);
                    if (!sqls.isEmpty()) {
                        stmtsByDialect.put(dialect.manifestKey(), sqls);
                        hasAny = true;
                    }
                }
                if (hasAny) {
                    ChangeSetStep step = new ChangeSetStep();
                    step.setType("sql");
                    step.setStatements(stmtsByDialect);
                    cs.getSteps().add(step);
                }
            } else if ("dropTable".equals(tagName)) {
                String tableName = el.getAttribute("tableName");
                for (SqlDialect dialect : SUPPORTED_DIALECTS) {
                    if (applies.get(dialect)) {
                        dialectExpectedIndexes.get(dialect).values()
                                .removeIf(idx -> tableName.equalsIgnoreCase(idx.getTableName()));
                    }
                }
                Map<String, List<String>> stmtsByDialect = new LinkedHashMap<>();
                boolean hasAny = false;
                for (SqlDialect dialect : SUPPORTED_DIALECTS) {
                    List<String> sqls = ChangelogSqlGenerator.generateSql(el, dialect, schema, modifyRules);
                    if (!sqls.isEmpty()) {
                        stmtsByDialect.put(dialect.manifestKey(), sqls);
                        hasAny = true;
                    }
                }
                if (hasAny) {
                    ChangeSetStep step = new ChangeSetStep();
                    step.setType("sql");
                    step.setStatements(stmtsByDialect);
                    cs.getSteps().add(step);
                }
            } else {
                // General DDL / DML change tag
                Map<String, List<String>> stmtsByDialect = new LinkedHashMap<>();
                boolean hasAny = false;
                for (SqlDialect dialect : SUPPORTED_DIALECTS) {
                    List<String> sqls = ChangelogSqlGenerator.generateSql(el, dialect, schema, modifyRules);
                    if (!sqls.isEmpty()) {
                        stmtsByDialect.put(dialect.manifestKey(), sqls);
                        hasAny = true;
                    }
                }
                if (hasAny) {
                    ChangeSetStep step = new ChangeSetStep();
                    step.setType("sql");
                    step.setStatements(stmtsByDialect);
                    cs.getSteps().add(step);
                }
            }
        }

        for (SqlDialect dialect : SUPPORTED_DIALECTS) {
            if (applies.get(dialect)) {
                dialectExecutedChangeSets.get(dialect).add(new ChangeSetKey(cs.getId(), cs.getAuthor(), filePath));
            }
        }

        return cs;
    }

    private static boolean appliesToDialect(ChangeSetDescriptor cs, SqlDialect dialect,
            Set<ChangeSetKey> executed, Map<String, ExpectedIndexDescriptor> expectedIndexes) {
        if (cs.getDbms() != null && !cs.getDbms().isEmpty() && !dialect.matchesDbmsFilter(cs.getDbms())) {
            return false;
        }
        if (cs.getPreConditions() != null) {
            return evaluatePrecondition(cs.getPreConditions().getConditions(), dialect, executed, expectedIndexes);
        }
        return true;
    }

    private static boolean evaluatePrecondition(List<PreconditionDescriptor> conditions, SqlDialect dialect,
            Set<ChangeSetKey> executed, Map<String, ExpectedIndexDescriptor> expectedIndexes) {
        if (conditions == null || conditions.isEmpty()) {
            return true;
        }
        for (PreconditionDescriptor cond : conditions) {
            if (!evaluateSingleCond(cond, dialect, executed, expectedIndexes)) {
                return false;
            }
        }
        return true;
    }

    private static boolean evaluateSingleCond(PreconditionDescriptor cond, SqlDialect dialect,
            Set<ChangeSetKey> executed, Map<String, ExpectedIndexDescriptor> expectedIndexes) {
        if (cond == null) {
            return true;
        }
        String type = cond.getType();
        if ("dbms".equalsIgnoreCase(type)) {
            return dialect.matchesDbmsType(cond.getDbmsType());
        } else if ("changeSetExecuted".equalsIgnoreCase(type) || "changeSetPersisted".equalsIgnoreCase(type)) {
            return executed.contains(new ChangeSetKey(cond.getChangeSetId(), cond.getChangeSetAuthor(), cond.getChangeSetFile()));
        } else if ("indexExists".equalsIgnoreCase(type)) {
            return cond.getIndexName() != null && expectedIndexes.containsKey(cond.getIndexName().toUpperCase());
        } else if ("not".equalsIgnoreCase(type)) {
            if (cond.getNestedConditions() != null) {
                for (PreconditionDescriptor nested : cond.getNestedConditions()) {
                    if (hasEvaluableCondition(nested)) {
                        if (evaluateSingleCond(nested, dialect, executed, expectedIndexes)) {
                            return false;
                        }
                    }
                }
            }
            return true;
        } else if ("and".equalsIgnoreCase(type)) {
            if (cond.getNestedConditions() != null) {
                for (PreconditionDescriptor nested : cond.getNestedConditions()) {
                    if (!evaluateSingleCond(nested, dialect, executed, expectedIndexes)) {
                        return false;
                    }
                }
            }
            return true;
        } else if ("or".equalsIgnoreCase(type)) {
            if (cond.getNestedConditions() != null) {
                boolean hasAnyEvaluable = false;
                boolean anyPassed = false;
                for (PreconditionDescriptor nested : cond.getNestedConditions()) {
                    if (hasEvaluableCondition(nested)) {
                        hasAnyEvaluable = true;
                        if (evaluateSingleCond(nested, dialect, executed, expectedIndexes)) {
                            anyPassed = true;
                        }
                    }
                }
                if (hasAnyEvaluable && !anyPassed) {
                    return false;
                }
            }
            return true;
        }
        return true;
    }

    private static boolean hasEvaluableCondition(PreconditionDescriptor cond) {
        if (cond == null) {
            return false;
        }
        String type = cond.getType();
        if ("dbms".equalsIgnoreCase(type) || "changeSetExecuted".equalsIgnoreCase(type)
                || "changeSetPersisted".equalsIgnoreCase(type) || "indexExists".equalsIgnoreCase(type)) {
            return true;
        }
        if (cond.getNestedConditions() != null) {
            for (PreconditionDescriptor nested : cond.getNestedConditions()) {
                if (hasEvaluableCondition(nested)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static PreconditionContainerDescriptor parsePreConditions(Element preEl) {
        PreconditionContainerDescriptor container = new PreconditionContainerDescriptor();
        if (preEl.hasAttribute("onFail")) {
            container.setOnFail(preEl.getAttribute("onFail"));
        }
        if (preEl.hasAttribute("onSqlOutput")) {
            container.setOnSqlOutput(preEl.getAttribute("onSqlOutput"));
        }

        for (Element child : ChangelogSqlGenerator.getChildren(preEl, null)) {
            PreconditionDescriptor desc = parseCondition(child);
            if (desc != null) {
                container.getConditions().add(desc);
            }
        }
        return container;
    }

        /** The attribute value, or {@code null} when the attribute is absent or blank. */
    private static String attributeOrNull(Element el, String name) {
        String value = el.getAttribute(name);
        return value.isBlank() ? null : value;
    }

private static PreconditionDescriptor parseCondition(Element el) {
        String tagName = el.getTagName();
        PreconditionDescriptor desc = new PreconditionDescriptor();

        switch (tagName) {
            case "tableExists" -> {
                desc.setType("tableExists");
                desc.setTableName(attributeOrNull(el, "tableName"));
                return desc;
            }
            case "columnExists" -> {
                desc.setType("columnExists");
                desc.setTableName(attributeOrNull(el, "tableName"));
                desc.setColumnName(el.getAttribute("columnName"));
                return desc;
            }
            case "indexExists" -> {
                desc.setType("indexExists");
                desc.setTableName(attributeOrNull(el, "tableName"));
                desc.setIndexName(el.getAttribute("indexName"));
                return desc;
            }
            case "foreignKeyConstraintExists" -> {
                desc.setType("foreignKeyExists");
                desc.setForeignKeyName(el.getAttribute("foreignKeyName"));
                desc.setTableName(attributeOrNull(el, "foreignKeyTableName"));
                return desc;
            }
            case "uniqueConstraintExists" -> {
                desc.setType("uniqueConstraintExists");
                desc.setConstraintName(el.getAttribute("constraintName"));
                desc.setTableName(attributeOrNull(el, "tableName"));
                return desc;
            }
            case "primaryKeyExists" -> {
                desc.setType("primaryKeyExists");
                desc.setPrimaryKeyName(attributeOrNull(el, "primaryKeyName"));
                desc.setTableName(attributeOrNull(el, "tableName"));
                return desc;
            }
            case "dbms" -> {
                desc.setType("dbms");
                desc.setDbmsType(el.getAttribute("type"));
                return desc;
            }
            case "sqlCheck" -> {
                desc.setType("sqlCheck");
                desc.setExpectedResult(el.getAttribute("expectedResult"));
                desc.setSql(el.getTextContent().trim());
                return desc;
            }
            case "changeSetExecuted" -> {
                desc.setType("changeSetExecuted");
                desc.setChangeSetId(el.getAttribute("id"));
                desc.setChangeSetAuthor(el.getAttribute("author"));
                desc.setChangeSetFile(el.getAttribute("changeLogFile"));
                return desc;
            }
            case "changeSetPersisted" -> {
                desc.setType("changeSetPersisted");
                desc.setChangeSetId(el.getAttribute("id"));
                desc.setChangeSetAuthor(el.getAttribute("author"));
                desc.setChangeSetFile(el.getAttribute("changeLogFile"));
                if (desc.getChangeSetId().isBlank() || desc.getChangeSetAuthor().isBlank() || desc.getChangeSetFile().isBlank()) {
                    throw new IllegalArgumentException("changeSetPersisted requires the attributes id, author and changeLogFile");
                }
                return desc;
            }
            case "and" -> {
                desc.setType("and");
                for (Element c : ChangelogSqlGenerator.getChildren(el, null)) {
                    desc.addNestedCondition(parseCondition(c));
                }
                return desc;
            }
            case "or" -> {
                desc.setType("or");
                for (Element c : ChangelogSqlGenerator.getChildren(el, null)) {
                    desc.addNestedCondition(parseCondition(c));
                }
                return desc;
            }
            case "not" -> {
                desc.setType("not");
                for (Element c : ChangelogSqlGenerator.getChildren(el, null)) {
                    desc.addNestedCondition(parseCondition(c));
                }
                return desc;
            }
            default -> throw new IllegalArgumentException("Unsupported precondition element: " + tagName);
        }
    }
}
