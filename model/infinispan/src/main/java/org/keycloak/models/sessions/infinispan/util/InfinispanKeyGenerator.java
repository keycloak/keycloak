/*
 * Copyright 2017 Red Hat, Inc. and/or its affiliates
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

package org.keycloak.models.sessions.infinispan.util;

import java.util.UUID;

import org.keycloak.common.util.SecretGenerator;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.sessions.infinispan.changes.CacheHolder;

import org.infinispan.Cache;
import org.infinispan.affinity.KeyGenerator;

/**
 * @author <a href="mailto:mposolda@redhat.com">Marek Posolda</a>
 * @deprecated not supported and to be removed. Check {@link CacheHolder#keyGenerator()}
 */
@Deprecated(since = "26.4", forRemoval = true)
public class InfinispanKeyGenerator {

    public String generateKeyString(KeycloakSession session, Cache<String, ?> cache) {
        return new StringKeyGenerator().getKey();
    }

    public UUID generateKeyUUID(KeycloakSession session, Cache<UUID, ?> cache) {
        return new UUIDKeyGenerator().getKey();
    }

    private static class UUIDKeyGenerator implements KeyGenerator<UUID> {

        @Override
        public UUID getKey() {
            return SecretGenerator.getInstance().generateSecureUUID();
        }
    }

    private static class StringKeyGenerator implements KeyGenerator<String> {

        @Override
        public String getKey() {
            return SecretGenerator.getInstance().generateSecureID();
        }
    }
}
