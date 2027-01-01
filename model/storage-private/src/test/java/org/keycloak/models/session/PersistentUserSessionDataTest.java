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

package org.keycloak.models.session;

import org.keycloak.util.JsonSerialization;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;

public class PersistentUserSessionDataTest {

    @Test
    public void ignoresLegacyPropertiesWhenLoadingAndSaving() throws Exception {
        String legacy = "{\"rememberMe\":true,\"started\":123,\"authMethod\":\"openid-connect\"}";
        PersistentUserSessionAdapter.PersistentUserSessionData data =
                JsonSerialization.readValue(legacy, PersistentUserSessionAdapter.PersistentUserSessionData.class);

        assertEquals("openid-connect", data.getAuthMethod());
        JsonNode updated = JsonSerialization.mapper.readTree(JsonSerialization.writeValueAsString(data));
        assertFalse(updated.has("rememberMe"));
        assertFalse(updated.has("started"));
        assertEquals("openid-connect", updated.get("authMethod").asText());
    }
}
