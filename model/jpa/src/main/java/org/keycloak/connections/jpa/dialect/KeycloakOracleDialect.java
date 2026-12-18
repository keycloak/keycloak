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

package org.keycloak.connections.jpa.dialect;

import java.util.stream.Collectors;

import org.hibernate.dialect.OracleDialect;
import org.hibernate.dialect.sql.ast.OracleSqlAstTranslator;
import org.hibernate.engine.jdbc.dialect.spi.DialectResolutionInfo;
import org.hibernate.engine.spi.SessionFactoryImplementor;
import org.hibernate.sql.ast.Clause;
import org.hibernate.sql.ast.SqlAstTranslator;
import org.hibernate.sql.ast.SqlAstTranslatorFactory;
import org.hibernate.sql.ast.spi.StandardSqlAstTranslatorFactory;
import org.hibernate.sql.ast.tree.Statement;
import org.hibernate.sql.ast.tree.expression.ColumnReference;
import org.hibernate.sql.ast.tree.insert.ConflictClause;
import org.hibernate.sql.ast.tree.insert.InsertSelectStatement;
import org.hibernate.sql.exec.spi.JdbcOperation;

/**
 * Makes HQL {@code insert ... on conflict (...) do nothing} safe for concurrent inserts of the same key on Oracle.
 * <p>
 * Hibernate emulates the statement with a MERGE, which fails with a unique constraint violation when a concurrent
 * transaction inserts the same key. This dialect renders an INSERT with the {@code IGNORE_ROW_ON_DUPKEY_INDEX} hint
 * instead, so that a duplicate key is skipped and counted as 0 rows. The conflict columns must match a unique index.
 * {@code do update} clauses are still rendered as MERGE by Hibernate, which fails with a unique constraint violation
 * in that case.
 * <p>
 * Remove once <a href="https://hibernate.atlassian.net/browse/HHH-21039">HHH-21039</a> is fixed.
 */
public class KeycloakOracleDialect extends OracleDialect {

    public KeycloakOracleDialect() {
        super();
    }

    public KeycloakOracleDialect(DialectResolutionInfo info) {
        super(info);
    }

    @Override
    public SqlAstTranslatorFactory getSqlAstTranslatorFactory() {
        return new StandardSqlAstTranslatorFactory() {
            @Override
            protected <T extends JdbcOperation> SqlAstTranslator<T> buildTranslator(
                    SessionFactoryImplementor sessionFactory, Statement statement) {
                return new OracleSqlAstTranslator<>(sessionFactory, statement) {
                    @Override
                    protected void visitInsertStatementOnly(InsertSelectStatement statement) {
                        ConflictClause conflictClause = statement.getConflictClause();
                        if (conflictClause == null || !conflictClause.isDoNothing()
                                || conflictClause.getConstraintColumnNames().isEmpty()) {
                            super.visitInsertStatementOnly(statement);
                            return;
                        }

                        // Hibernate would emulate this with a MERGE, so render the INSERT here the same way as
                        // AbstractSqlAstTranslator#visitInsertStatementOnly does, with the hint added.
                        getClauseStack().push(Clause.INSERT);
                        // The hint names the table as it appears in the statement, without a schema
                        String table = statement.getTargetTable().getTableExpression();
                        appendSql("insert /*+ IGNORE_ROW_ON_DUPKEY_INDEX(");
                        appendSql(table.substring(table.lastIndexOf('.') + 1));
                        appendSql('(');
                        appendSql(String.join(",", conflictClause.getConstraintColumnNames()));
                        appendSql(")) */ into ");
                        renderDmlTargetTableExpression(statement.getTargetTable());
                        appendSql('(');
                        appendSql(statement.getTargetColumns().stream()
                                .map(ColumnReference::getColumnExpression)
                                .collect(Collectors.joining(",")));
                        appendSql(") ");
                        getClauseStack().pop();

                        visitInsertSource(statement);
                        visitReturningColumns(statement.getReturningColumns());
                    }
                };
            }
        };
    }
}
