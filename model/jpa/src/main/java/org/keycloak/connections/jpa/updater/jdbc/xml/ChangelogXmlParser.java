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

    private static final SqlDialect[] SUPPORTED_DIALECTS = {
            SqlDialect.POSTGRESQL,
            SqlDialect.MYSQL,
            SqlDialect.MARIADB,
            SqlDialect.ORACLE,
            SqlDialect.MSSQL,
            SqlDialect.H2
    };

    public static MigrationManifest parse(String rootChangelogResource, ClassLoader classLoader) {
        MigrationManifest manifest = new MigrationManifest();

        Map<SqlDialect, Map<String, ExpectedIndexDescriptor>> dialectExpectedIndexes = new HashMap<>();
        for (SqlDialect dialect : SUPPORTED_DIALECTS) {
            dialectExpectedIndexes.put(dialect, new LinkedHashMap<>());
        }

        Set<String> visited = new HashSet<>();
        parseChangelogFile(rootChangelogResource, classLoader, manifest, visited, dialectExpectedIndexes);

        for (SqlDialect dialect : SUPPORTED_DIALECTS) {
            manifest.getExpectedIndexes().put(dialect.manifestKey(),
                    new ArrayList<>(dialectExpectedIndexes.get(dialect).values()));
        }

        return manifest;
    }

    private static void parseChangelogFile(String resourcePath, ClassLoader classLoader,
            MigrationManifest manifest, Set<String> visited,
            Map<SqlDialect, Map<String, ExpectedIndexDescriptor>> dialectExpectedIndexes) {
        if (!visited.add(resourcePath)) {
            return;
        }

        InputStream is = classLoader.getResourceAsStream(resourcePath);
        if (is == null) {
            throw new IllegalArgumentException("Changelog file not found on classpath: " + resourcePath);
        }

        Document doc;
        try (is) {
            DocumentBuilderFactory dbf = DocumentBuilderFactory.newInstance();
            dbf.setNamespaceAware(false);
            dbf.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            DocumentBuilder db = dbf.newDocumentBuilder();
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
                parseChangelogFile(targetPath, classLoader, manifest, visited, dialectExpectedIndexes);
            } else if ("changeSet".equals(tagName)) {
                ChangeSetDescriptor cs = parseChangeSet(el, historyFilePath, dialectExpectedIndexes);
                cs.setOrder(manifest.getChangeSets().size() + 1);
                manifest.getChangeSets().add(cs);
            }
        }
    }

    private static ChangeSetDescriptor parseChangeSet(Element csElement, String filePath,
            Map<SqlDialect, Map<String, ExpectedIndexDescriptor>> dialectExpectedIndexes) {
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
                cs.setPreConditions(parsePreConditions(el));
            } else if ("customChange".equals(tagName)) {
                String className = el.getAttribute("class");
                if (className == null || className.isBlank()) {
                    throw new IllegalArgumentException("customChange element missing 'class' attribute in changeSet " + cs.getId());
                }
                ChangeSetStep step = ChangeSetStep.customTask(className);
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
                    List<String> sqls = ChangelogSqlGenerator.generateSql(el, dialect, modifyRules);
                    if (!sqls.isEmpty()) {
                        stmtsByDialect.put(dialect.manifestKey(), sqls);
                        if (appliesToDialect(cs, dialect)) {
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
                    if (appliesToDialect(cs, dialect)) {
                        dialectExpectedIndexes.get(dialect).remove(indexName.toUpperCase());
                    }
                }
                Map<String, List<String>> stmtsByDialect = new LinkedHashMap<>();
                boolean hasAny = false;
                for (SqlDialect dialect : SUPPORTED_DIALECTS) {
                    List<String> sqls = ChangelogSqlGenerator.generateSql(el, dialect, modifyRules);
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
                    if (appliesToDialect(cs, dialect)) {
                        dialectExpectedIndexes.get(dialect).values()
                                .removeIf(idx -> tableName.equalsIgnoreCase(idx.getTableName()));
                    }
                }
                Map<String, List<String>> stmtsByDialect = new LinkedHashMap<>();
                boolean hasAny = false;
                for (SqlDialect dialect : SUPPORTED_DIALECTS) {
                    List<String> sqls = ChangelogSqlGenerator.generateSql(el, dialect, modifyRules);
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
                    List<String> sqls = ChangelogSqlGenerator.generateSql(el, dialect, modifyRules);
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

        return cs;
    }

    private static boolean appliesToDialect(ChangeSetDescriptor cs, SqlDialect dialect) {
        if (cs.getDbms() != null && !cs.getDbms().isEmpty()) {
            boolean match = false;
            for (String d : cs.getDbms()) {
                if (d.startsWith("!")) {
                    if (dialect.matchesDbmsType(d.substring(1).trim())) {
                        return false;
                    }
                    match = true;
                } else if (dialect.matchesDbmsType(d.trim())) {
                    match = true;
                }
            }
            if (!match) {
                return false;
            }
        }
        if (cs.getPreConditions() != null) {
            return evaluateDbmsPrecondition(cs.getPreConditions().getConditions(), dialect);
        }
        return true;
    }

    private static boolean evaluateDbmsPrecondition(List<PreconditionDescriptor> conditions, SqlDialect dialect) {
        if (conditions == null || conditions.isEmpty()) {
            return true;
        }
        for (PreconditionDescriptor cond : conditions) {
            if (!evaluateSingleDbmsCond(cond, dialect)) {
                return false;
            }
        }
        return true;
    }

    private static boolean evaluateSingleDbmsCond(PreconditionDescriptor cond, SqlDialect dialect) {
        if (cond == null) {
            return true;
        }
        String type = cond.getType();
        if ("dbms".equalsIgnoreCase(type)) {
            return dialect.matchesDbmsType(cond.getDbmsType());
        } else if ("not".equalsIgnoreCase(type)) {
            if (cond.getNestedConditions() != null) {
                for (PreconditionDescriptor nested : cond.getNestedConditions()) {
                    if (hasDbmsCondition(nested)) {
                        if (evaluateSingleDbmsCond(nested, dialect)) {
                            return false;
                        }
                    }
                }
            }
            return true;
        } else if ("and".equalsIgnoreCase(type)) {
            if (cond.getNestedConditions() != null) {
                for (PreconditionDescriptor nested : cond.getNestedConditions()) {
                    if (!evaluateSingleDbmsCond(nested, dialect)) {
                        return false;
                    }
                }
            }
            return true;
        } else if ("or".equalsIgnoreCase(type)) {
            if (cond.getNestedConditions() != null) {
                boolean hasAnyDbms = false;
                boolean anyPassed = false;
                for (PreconditionDescriptor nested : cond.getNestedConditions()) {
                    if (hasDbmsCondition(nested)) {
                        hasAnyDbms = true;
                        if (evaluateSingleDbmsCond(nested, dialect)) {
                            anyPassed = true;
                        }
                    }
                }
                if (hasAnyDbms && !anyPassed) {
                    return false;
                }
            }
            return true;
        }
        return true;
    }

    private static boolean hasDbmsCondition(PreconditionDescriptor cond) {
        if (cond == null) {
            return false;
        }
        if ("dbms".equalsIgnoreCase(cond.getType())) {
            return true;
        }
        if (cond.getNestedConditions() != null) {
            for (PreconditionDescriptor nested : cond.getNestedConditions()) {
                if (hasDbmsCondition(nested)) {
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

    private static PreconditionDescriptor parseCondition(Element el) {
        String tagName = el.getTagName();
        PreconditionDescriptor desc = new PreconditionDescriptor();

        switch (tagName) {
            case "tableExists" -> {
                desc.setType("tableExists");
                desc.setTableName(el.getAttribute("tableName"));
                return desc;
            }
            case "columnExists" -> {
                desc.setType("columnExists");
                desc.setTableName(el.getAttribute("tableName"));
                desc.setColumnName(el.getAttribute("columnName"));
                return desc;
            }
            case "indexExists" -> {
                desc.setType("indexExists");
                desc.setTableName(el.getAttribute("tableName"));
                desc.setIndexName(el.getAttribute("indexName"));
                return desc;
            }
            case "foreignKeyConstraintExists" -> {
                desc.setType("foreignKeyExists");
                desc.setForeignKeyName(el.getAttribute("foreignKeyName"));
                desc.setTableName(el.getAttribute("foreignKeyTableName"));
                return desc;
            }
            case "uniqueConstraintExists" -> {
                desc.setType("uniqueConstraintExists");
                desc.setConstraintName(el.getAttribute("constraintName"));
                desc.setTableName(el.getAttribute("tableName"));
                return desc;
            }
            case "primaryKeyExists" -> {
                desc.setType("primaryKeyExists");
                desc.setPrimaryKeyName(el.getAttribute("primaryKeyName"));
                desc.setTableName(el.getAttribute("tableName"));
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
