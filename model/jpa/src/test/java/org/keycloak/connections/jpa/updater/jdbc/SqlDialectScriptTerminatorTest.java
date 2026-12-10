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

import org.junit.Assert;
import org.junit.Test;

public class SqlDialectScriptTerminatorTest {

    private static final String NL = System.lineSeparator();

    @Test
    public void testOraclePlSqlBlockIsTerminatedWithSlash() {
        Assert.assertEquals(NL + "/", SqlDialect.ORACLE.scriptTerminator("BEGIN\n  DELETE FROM FOO;\nEND;"));
        Assert.assertEquals(";" + NL + "/", SqlDialect.ORACLE.scriptTerminator("BEGIN\n  DELETE FROM FOO;\nEND"));
        Assert.assertEquals(NL + "/", SqlDialect.ORACLE.scriptTerminator("declare x int; begin null; end;"));
    }

    @Test
    public void testPlainStatementsAreTerminatedWithSemicolon() {
        Assert.assertEquals(";", SqlDialect.ORACLE.scriptTerminator("DELETE FROM FOO"));
        Assert.assertEquals("", SqlDialect.ORACLE.scriptTerminator("DELETE FROM FOO;"));
        Assert.assertEquals(";", SqlDialect.POSTGRESQL.scriptTerminator("BEGIN"));
        Assert.assertEquals(NL + "GO", SqlDialect.MSSQL.scriptTerminator("DELETE FROM FOO"));
    }
}
