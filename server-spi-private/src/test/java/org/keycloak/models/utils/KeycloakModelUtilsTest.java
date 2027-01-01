/*
 * Copyright 2024 Red Hat, Inc. and/or its affiliates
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

package org.keycloak.models.utils;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Stream;

import org.keycloak.common.util.SecretGenerator;
import org.keycloak.crypto.Algorithm;
import org.keycloak.models.RoleContainerModel;
import org.keycloak.models.RoleModel;

import org.junit.Assert;
import org.junit.Test;

/**
 *
 * @author rmartinc
 */
public class KeycloakModelUtilsTest {

    @Test
    public void testSearchForDirectChild() {
        StubRole leaf = new StubRole("leaf");
        StubRole parent = new StubRole("parent", leaf);

        Assert.assertTrue(KeycloakModelUtils.searchFor(leaf, parent, new HashSet<>()));
    }

    @Test
    public void testSearchForNestedChild() {
        StubRole leaf = new StubRole("leaf");
        StubRole mid = new StubRole("mid", leaf);
        StubRole root = new StubRole("root", mid);

        Assert.assertTrue(KeycloakModelUtils.searchFor(leaf, root, new HashSet<>()));
    }

    @Test
    public void testSearchForMiss() {
        StubRole other = new StubRole("other");
        StubRole leaf = new StubRole("leaf");
        StubRole parent = new StubRole("parent", leaf);

        Assert.assertFalse(KeycloakModelUtils.searchFor(other, parent, new HashSet<>()));
    }

    @Test
    public void testSearchForCycle() {
        StubRole a = new StubRole("a");
        StubRole b = new StubRole("b", a);
        a.addCompositeRole(b);

        Assert.assertFalse(KeycloakModelUtils.searchFor(new StubRole("missing"), a, new HashSet<>()));
        Assert.assertTrue(KeycloakModelUtils.searchFor(b, a, new HashSet<>()));
    }

    @Test
    public void testGenerateId() {
        final String id = KeycloakModelUtils.generateId();
        Assert.assertEquals(36, id.length());
        final String shortId = KeycloakModelUtils.generateShortId(UUID.fromString(id));
        final UUID uuid = fromShortId(shortId);
        Assert.assertEquals(id, uuid.toString());
    }

    @Test
    public void testGetRequiredClientSecretLength() {
        Assert.assertEquals(
                SecretGenerator.equivalentEntropySize(SecretGenerator.SECRET_LENGTH_512_BITS, SecretGenerator.ALPHANUM.length),
                KeycloakModelUtils.getRequiredClientSecretLength());
    }

    @Test
    public void testGetSecretLengthByAuthenticationTypeAlwaysUsesHs512Entropy() {
        int requiredLength = KeycloakModelUtils.getRequiredClientSecretLength();
        Assert.assertEquals(requiredLength, KeycloakModelUtils.getSecretLengthByAuthenticationType("client-secret", null));
        Assert.assertEquals(requiredLength, KeycloakModelUtils.getSecretLengthByAuthenticationType("client-secret-jwt", Algorithm.HS256));
        Assert.assertEquals(requiredLength, KeycloakModelUtils.getSecretLengthByAuthenticationType("client-secret-jwt", Algorithm.HS512));
    }

    @Test
    public void testGenerateShortId() {
        final String shortId = KeycloakModelUtils.generateShortId();
        final UUID uuid = fromShortId(shortId);
        Assert.assertEquals(shortId, KeycloakModelUtils.generateShortId(uuid));
    }

    private UUID fromShortId(String shortId) {
        Assert.assertEquals(22, shortId.length());
        final byte[] bytes = Base64.getUrlDecoder().decode(shortId);
        Assert.assertEquals(Long.BYTES * 2, bytes.length);
        ByteBuffer bb = ByteBuffer.wrap(bytes);
        final long msb = bb.getLong();
        final long lsb = bb.getLong();
        return new UUID(msb, lsb);
    }

    /**
     * Minimal RoleModel stub for {@link KeycloakModelUtils#searchFor}; equality matches adapters (by id).
     */
    private static final class StubRole implements RoleModel {
        private final String id;
        private final List<RoleModel> composites = new ArrayList<>();

        StubRole(String id, RoleModel... composites) {
            this.id = id;
            for (RoleModel composite : composites) {
                this.composites.add(composite);
            }
        }

        @Override
        public String getId() {
            return id;
        }

        @Override
        public boolean isComposite() {
            return !composites.isEmpty();
        }

        @Override
        public void addCompositeRole(RoleModel role) {
            composites.add(role);
        }

        @Override
        public Stream<RoleModel> getCompositesStream(String search, Integer first, Integer max) {
            return composites.stream();
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) {
                return true;
            }
            if (!(o instanceof RoleModel)) {
                return false;
            }
            return Objects.equals(id, ((RoleModel) o).getId());
        }

        @Override
        public int hashCode() {
            return Objects.hashCode(id);
        }

        @Override
        public String getName() {
            return id;
        }

        @Override
        public String getDescription() {
            return null;
        }

        @Override
        public void setDescription(String description) {
        }

        @Override
        public void setName(String name) {
        }

        @Override
        public void removeCompositeRole(RoleModel role) {
        }

        @Override
        public boolean isClientRole() {
            return false;
        }

        @Override
        public String getContainerId() {
            return null;
        }

        @Override
        public RoleContainerModel getContainer() {
            return null;
        }

        @Override
        public boolean hasRole(RoleModel role) {
            return equals(role) || KeycloakModelUtils.searchFor(role, this, new HashSet<>());
        }

        @Override
        public void setSingleAttribute(String name, String value) {
        }

        @Override
        public void setAttribute(String name, List<String> values) {
        }

        @Override
        public void removeAttribute(String name) {
        }

        @Override
        public Stream<String> getAttributeStream(String name) {
            return Stream.empty();
        }

        @Override
        public Map<String, List<String>> getAttributes() {
            return Map.of();
        }
    }
}
