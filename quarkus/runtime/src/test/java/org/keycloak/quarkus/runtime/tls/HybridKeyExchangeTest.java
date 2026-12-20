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

package org.keycloak.quarkus.runtime.tls;

import java.util.List;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.equalToIgnoringCase;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class HybridKeyExchangeTest {

    private String originalGroups;

    @Before
    public void storeGroups() {
        originalGroups = System.getProperty(HybridKeyExchange.NAMED_GROUPS_PROPERTY);
    }

    @After
    public void restoreGroups() {
        if (originalGroups == null) {
            System.clearProperty(HybridKeyExchange.NAMED_GROUPS_PROPERTY);
        } else {
            System.setProperty(HybridKeyExchange.NAMED_GROUPS_PROPERTY, originalGroups);
        }
    }

    @Test
    public void hybridGroupsArePreferred() {
        System.clearProperty(HybridKeyExchange.NAMED_GROUPS_PROPERTY);

        HybridKeyExchange.configure();

        // The groups are defined by Vert.x and listed in docs/guides/server/post-quantum-cryptography.adoc.
        // If this assertion fails because the groups changed, update the guide as well. Bear in mind that
        // might be considered a breaking change.
        assertEquals(List.of("X25519MLKEM768", "SecP256r1MLKEM768", "SecP384r1MLKEM1024"), HybridKeyExchange.getHybridGroups());
        // Vert.x 4 and 5 differ in the casing of secp256r1. JSSE matches group names case-insensitively.
        assertThat(System.getProperty(HybridKeyExchange.NAMED_GROUPS_PROPERTY),
                equalToIgnoringCase("X25519MLKEM768,SecP256r1MLKEM768,SecP384r1MLKEM1024,X25519,secp256r1,x448,secp384r1,secp521r1"));
    }

    @Test
    public void userDefinedGroupsAreRespected() {
        System.setProperty(HybridKeyExchange.NAMED_GROUPS_PROPERTY, "x25519,X25519MLKEM768");

        HybridKeyExchange.configure();

        assertEquals("x25519,X25519MLKEM768", System.getProperty(HybridKeyExchange.NAMED_GROUPS_PROPERTY));
    }

    @Test
    public void offeredGroupsAreDetermined() {
        for (boolean tls13 : new boolean[] {true, false}) {
            List<String> groups = HybridKeyExchange.getOfferedGroups(tls13);

            // offered by every supported Java runtime
            assertTrue("Unexpected groups: " + groups, groups.contains("secp256r1"));
            assertTrue("Unexpected groups: " + groups, groups.stream().noneMatch(group -> group.startsWith("0x")));
        }
    }
}
