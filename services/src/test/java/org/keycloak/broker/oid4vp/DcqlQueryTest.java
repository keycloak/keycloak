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

package org.keycloak.broker.oid4vp;

import java.util.List;

import org.keycloak.broker.oid4vp.mappers.ClaimPath;
import org.keycloak.common.VerificationException;
import org.keycloak.util.JsonSerialization;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.Test;

import static org.junit.Assert.assertThrows;

public class DcqlQueryTest {

    private static final DcqlQuery.CredentialQuery QUERY = new DcqlQuery.CredentialQuery("pid", "dc+sd-jwt", null,
            new DcqlQuery.Meta(List.of("urn:eudi:pid:1")), null, null,
            List.of(new DcqlQuery.ClaimsQuery(null, ClaimPath.parse("middle_name"), null)), null);

    @Test
    public void acceptsRequestedClaimDisclosedWithNullValue() throws Exception {
        QUERY.checkIfSatisfiedBy(payload("""
                {"vct": "urn:eudi:pid:1", "middle_name": null}"""));
    }

    @Test
    public void rejectsRequestedClaimThatIsNotDisclosed() throws Exception {
        JsonNode payload = payload("""
                {"vct": "urn:eudi:pid:1"}""");

        assertThrows(VerificationException.class, () -> QUERY.checkIfSatisfiedBy(payload));
    }

    @Test
    public void rejectsCredentialWithoutType() throws Exception {
        JsonNode payload = payload("""
                {"middle_name": "Maria"}""");

        assertThrows(VerificationException.class, () -> QUERY.checkIfSatisfiedBy(payload));
    }

    private static JsonNode payload(String json) throws Exception {
        return JsonSerialization.readValue(json, JsonNode.class);
    }
}
