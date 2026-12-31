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
import org.keycloak.it.junit5.extension.StopServer.Mode;
import org.keycloak.it.junit5.extension.WithDatabase;
import org.keycloak.quarkus.runtime.cli.command.AbstractAutoBuildCommand;

import io.quarkus.test.junit.main.Launch;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import static io.restassured.RestAssured.when;

/**
 * Verifies only the command line options and the startup warning for disabling strict name matching on a database
 * with a case-insensitive collation.
 * The lookup behavior for all databases is covered in more detail by
 * {@code org.keycloak.tests.model.CaseSensitiveLookupTest} and
 * {@code org.keycloak.tests.model.CaseInsensitiveLookupOptInTest} in the {@code tests} module.
 */
@DistributionTest(stopServer = Mode.MANUAL)
@WithDatabase(alias = "mysql")
@Tag(DistributionTest.STORAGE)
public class CaseSensitiveLookupDistTest {

    @Test
    @Launch({"start", AbstractAutoBuildCommand.OPTIMIZED_BUILD_OPTION_LONG, "--http-enabled=true", "--hostname-strict=false",
            "--spi-realm--jpa--strict-name-matching=false"})
    void testDisablingStrictNameMatchingWarnsAtStartup(CLIResult result) {
        result.assertStarted();
        result.assertMessage("Strict, case-sensitive name matching is disabled for the realm provider");

        when().get("/realms/MASTER/.well-known/openid-configuration").then().statusCode(200);
    }
}
