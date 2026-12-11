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

package org.keycloak.it.storage.database.dist;

import org.keycloak.it.junit5.extension.CLIResult;
import org.keycloak.it.junit5.extension.DistributionTest;
import org.keycloak.it.junit5.extension.WithDatabase;
import org.keycloak.it.junit5.extension.WithEnvVars;

import io.quarkus.test.junit.main.Launch;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

@DistributionTest
@WithDatabase(alias = "mssql-no-rcsi", buildOptions = {"db=mssql"})
@Tag(DistributionTest.STORAGE)
@WithEnvVars({"KC_AUTO_BUILD", "false"})
public class MssqlIsolationLevelDistTest {

    @Test
    @Launch({"start", "--http-enabled=true", "--hostname-strict=false"})
    void testFailsWithoutReadCommittedSnapshot(CLIResult cliResult) {
        cliResult.assertMessage("Keycloak requires 'read committed snapshot' isolation level");
        cliResult.assertNoMessage("Listening on:");
    }
}
