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

package org.keycloak.models.jpa;

import java.util.List;

import org.keycloak.models.jpa.entities.FederatedIdentityEntity;
import org.keycloak.models.jpa.entities.UserEntity;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/**
 * The candidate rows are supplied directly, so the exact comparison is exercised regardless of the
 * collation of the database the test runs against.
 */
public class JpaFederatedIdentityLookupTest {

    @Test
    public void caseOnlyCandidateDoesNotMatch() {
        FederatedIdentityEntity candidate = link("Subject-42");

        assertTrue(JpaUserProvider.exactFederatedIdentityUsers(
                List.of(candidate), "subject-42").isEmpty());
    }

    @Test
    public void selectsExactMatchAmongCandidates() {
        FederatedIdentityEntity exact = link("Subject-42");
        FederatedIdentityEntity differentCase = link("subject-42");

        List<UserEntity> users = JpaUserProvider.exactFederatedIdentityUsers(
                List.of(differentCase, exact), "Subject-42");

        assertEquals(1, users.size());
        assertSame(exact.getUser(), users.get(0));
    }

    private static FederatedIdentityEntity link(String externalId) {
        FederatedIdentityEntity link = new FederatedIdentityEntity();
        link.setUserId(externalId);
        link.setUser(new UserEntity());
        return link;
    }
}
