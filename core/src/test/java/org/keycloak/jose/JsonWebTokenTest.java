/*
 * Copyright 2016 Red Hat, Inc. and/or its affiliates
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

package org.keycloak.jose;

import java.io.IOException;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import org.keycloak.common.util.Time;
import org.keycloak.representations.AccessToken;
import org.keycloak.representations.JsonWebToken;
import org.keycloak.util.JsonSerialization;
import org.keycloak.util.TokenUtil;

import org.junit.Assert;
import org.junit.Test;

import static org.keycloak.representations.AccessToken.REALM_ACCESS;
import static org.keycloak.representations.AccessToken.RESOURCE_ACCESS;
import static org.keycloak.representations.AccessToken.ROLES;

import static junit.framework.TestCase.assertFalse;
import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertTrue;

/**
 * Created by st on 20.08.15.
 */
public class JsonWebTokenTest {

    @Test
    public void testAudSingle() throws IOException {
        String single = "{ \"aud\": \"test\" }";
        JsonWebToken s = JsonSerialization.readValue(single, JsonWebToken.class);
        assertArrayEquals(new String[]{"test"}, s.getAudience());
    }

    @Test
    public void testAudArray() throws IOException {
        String single = "{ \"aud\": [\"test\"] }";
        JsonWebToken s = JsonSerialization.readValue(single, JsonWebToken.class);
        assertArrayEquals(new String[]{"test"}, s.getAudience());
    }

    @Test
    public void testAddAudience() {
        // Token with no audience
        JsonWebToken s = new JsonWebToken();
        s.addAudience("audience-1");
        assertArrayEquals(new String[] { "audience-1"}, s.getAudience());

        // Add to existing
        s.addAudience("audience-2");
        assertArrayEquals(new String[]{"audience-1", "audience-2"}, s.getAudience());

        s.addAudience("audience-3");
        assertArrayEquals(new String[]{"audience-1", "audience-2", "audience-3"}, s.getAudience());

        // Add existing. Shouldn't be added as it's already there
        s.addAudience("audience-2");
        assertArrayEquals(new String[]{"audience-1", "audience-2", "audience-3"}, s.getAudience());
    }

    @Test
    public void test() throws IOException {
        JsonWebToken jsonWebToken = new JsonWebToken();
        jsonWebToken.audience("test");
        assertTrue(JsonSerialization.writeValueAsPrettyString(jsonWebToken).contains("\"aud\" : \"test\""));
    }

    @Test
    public void testArray() throws IOException {
        JsonWebToken jsonWebToken = new JsonWebToken();
        jsonWebToken.audience("test", "test2");
        assertTrue(JsonSerialization.writeValueAsPrettyString(jsonWebToken).contains("\"aud\" : [ \"test\", \"test2\" ]"));
    }

    @Test
    public void isActiveReturnFalseWhenBeforeTimeInFuture() {
        long currentTime = Time.currentTime();
        long futureTime = currentTime + 12; // default allowed clock skew is 10 seconds
        JsonWebToken jsonWebToken = new JsonWebToken();
        jsonWebToken.nbf(futureTime);
        assertFalse(jsonWebToken.isActive());
    }

    @Test
    public void isActiveReturnTrueWhenBeforeTimeInPast() {
        long currentTime = Time.currentTime();
        long pastTime = currentTime - 10;
        JsonWebToken jsonWebToken = new JsonWebToken();
        jsonWebToken.nbf(pastTime);
        assertTrue(jsonWebToken.isActive());
    }

    @Test
    public void isActiveShouldReturnTrueWhenBeforeTimeInFutureWithinTimeSkew() {
        long notBeforeTime = Time.currentTime() + 5;
        int allowedClockSkew = 10;
        JsonWebToken jsonWebToken = new JsonWebToken();
        jsonWebToken.nbf(notBeforeTime);
        assertTrue(jsonWebToken.isActive(allowedClockSkew));
    }

    @Test
    public void isActiveShouldReturnFalseWhenWhenBeforeTimeInFutureOutsideTimeSkew() {
        long notBeforeTime = Time.currentTime() + 10;
        int allowedClockSkew = 5;
        JsonWebToken jsonWebToken = new JsonWebToken();
        jsonWebToken.nbf(notBeforeTime);
        assertFalse(jsonWebToken.isActive(allowedClockSkew));
    }

    @Test
    public void testRealmAccessMerge() {
        Set<String> role1Set = new HashSet<>(Collections.singleton("role1"));
        Map<String, Object> map1 = new HashMap<>();
        map1.put(ROLES, role1Set);

        Set<String> role2Set = new HashSet<>(Collections.singleton("role2"));
        Set<String> rolesSet = new HashSet<>(role1Set);
        rolesSet.addAll(role2Set);

        // No "otherClaims"
        AccessToken at = new AccessToken();
        at.setRealmAccess(new AccessToken.Access());
        at.getRealmAccess().roles(role1Set);
        TokenUtil.convertTokenRolesFromOtherClaims(at);
        Assert.assertEquals(at.getRealmAccess().getRoles(), role1Set);
        Assert.assertNull(at.getOtherClaims().get(REALM_ACCESS));

        // Just "otherClaims"
        at = new AccessToken();
        at.getOtherClaims().put(REALM_ACCESS, map1);
        TokenUtil.convertTokenRolesFromOtherClaims(at);
        Assert.assertEquals(at.getRealmAccess().getRoles(), role1Set);
        Assert.assertNull(at.getOtherClaims().get(REALM_ACCESS));

        // Both
        at = new AccessToken();
        at.setRealmAccess(new AccessToken.Access());
        at.getRealmAccess().roles(role2Set);
        at.getOtherClaims().put(REALM_ACCESS, map1);
        TokenUtil.convertTokenRolesFromOtherClaims(at);
        Assert.assertEquals(at.getRealmAccess().getRoles(), rolesSet);
        Assert.assertNull(at.getOtherClaims().get(REALM_ACCESS));

        // Invalid stuff in "otherClaims"
        at = new AccessToken();
        at.setRealmAccess(new AccessToken.Access());
        at.getRealmAccess().roles(role2Set);
        at.getOtherClaims().put(REALM_ACCESS, role1Set);
        TokenUtil.convertTokenRolesFromOtherClaims(at);
        Assert.assertEquals(at.getRealmAccess().getRoles(), role2Set);
        // Removed, as it would otherwise be serialized as a second "realm_access" member
        Assert.assertNull(at.getOtherClaims().get(REALM_ACCESS));
    }

    @Test
    public void testRealmAccessMergeWithNonRolesClaim() throws IOException {
        // A protocol mapper with the claim name "realm_access.attributes.customer_id"
        Map<String, Object> attributes = new HashMap<>();
        attributes.put("customer_id", "12345");
        Map<String, Object> realmAccessClaim = new HashMap<>();
        realmAccessClaim.put("attributes", attributes);

        AccessToken at = new AccessToken();
        at.setRealmAccess(new AccessToken.Access().addRole("role1"));
        at.getOtherClaims().put(REALM_ACCESS, realmAccessClaim);
        TokenUtil.convertTokenRolesFromOtherClaims(at);
        Assert.assertNull(at.getOtherClaims().get(REALM_ACCESS));
        Assert.assertEquals(Collections.singleton("role1"), at.getRealmAccess().getRoles());
        Assert.assertEquals(attributes, at.getRealmAccess().getOtherClaims().get("attributes"));

        String json = JsonSerialization.writeValueAsString(at);
        Assert.assertEquals(json, 1, countOccurrences(json, "\"" + REALM_ACCESS + "\""));

        AccessToken parsed = JsonSerialization.readValue(json, AccessToken.class);
        Assert.assertEquals(Collections.singleton("role1"), parsed.getRealmAccess().getRoles());
        Assert.assertEquals(attributes, parsed.getRealmAccess().getOtherClaims().get("attributes"));

        // Typed realm access without roles
        at = new AccessToken();
        at.setRealmAccess(new AccessToken.Access());
        Map<String, Object> rolesClaim = new HashMap<>();
        rolesClaim.put(ROLES, Collections.singleton("role2"));
        at.getOtherClaims().put(REALM_ACCESS, rolesClaim);
        TokenUtil.convertTokenRolesFromOtherClaims(at);
        Assert.assertEquals(Collections.singleton("role2"), at.getRealmAccess().getRoles());
        Assert.assertNull(at.getOtherClaims().get(REALM_ACCESS));
    }

    @Test
    public void testResourceAccessMergeWithNonRolesClaim() throws IOException {
        // A protocol mapper with the claim name "resource_access.client1.attributes.customer_id"
        Map<String, Object> attributes = new HashMap<>();
        attributes.put("customer_id", "12345");
        Map<String, Object> clientClaim = new HashMap<>();
        clientClaim.put("attributes", attributes);
        Map<String, Object> resourceAccessClaim = new HashMap<>();
        resourceAccessClaim.put("client1", clientClaim);

        AccessToken at = new AccessToken();
        at.addAccess("client1").addRole("role1");
        at.getOtherClaims().put(RESOURCE_ACCESS, resourceAccessClaim);
        TokenUtil.convertTokenRolesFromOtherClaims(at);
        Assert.assertNull(at.getOtherClaims().get(RESOURCE_ACCESS));
        Assert.assertEquals(Collections.singleton("role1"), at.getResourceAccess("client1").getRoles());
        Assert.assertEquals(attributes, at.getResourceAccess("client1").getOtherClaims().get("attributes"));

        String json = JsonSerialization.writeValueAsString(at);
        Assert.assertEquals(json, 1, countOccurrences(json, "\"" + RESOURCE_ACCESS + "\""));

        AccessToken parsed = JsonSerialization.readValue(json, AccessToken.class);
        Assert.assertEquals(Collections.singleton("role1"), parsed.getResourceAccess("client1").getRoles());
        Assert.assertEquals(attributes, parsed.getResourceAccess("client1").getOtherClaims().get("attributes"));

        // Unconvertible claim next to an empty typed resource access
        at = new AccessToken();
        at.setResourceAccess(new HashMap<>());
        Map<String, Object> unconvertible = new HashMap<>();
        unconvertible.put("client1", "{\"roles\":[\"role1\"]}");
        at.getOtherClaims().put(RESOURCE_ACCESS, unconvertible);
        TokenUtil.convertTokenRolesFromOtherClaims(at);
        json = JsonSerialization.writeValueAsString(at);
        Assert.assertEquals(json, 1, countOccurrences(json, "\"" + RESOURCE_ACCESS + "\""));
        assertTrue(json.contains("role1"));
    }

    @Test
    public void testAccessMergeKeepsVerifyCaller() throws IOException {
        // A protocol mapper writing "realm_access.verify_caller" and "realm_access.attributes"
        Map<String, Object> realmAccessClaim = new HashMap<>();
        realmAccessClaim.put("verify_caller", true);
        realmAccessClaim.put("attributes", Collections.singletonMap("customer_id", "12345"));

        AccessToken at = new AccessToken();
        at.setRealmAccess(new AccessToken.Access().addRole("role1"));
        at.getOtherClaims().put(REALM_ACCESS, realmAccessClaim);
        TokenUtil.convertTokenRolesFromOtherClaims(at);
        Assert.assertEquals(Boolean.TRUE, at.getRealmAccess().getVerifyCaller());
        Assert.assertEquals(Collections.singleton("role1"), at.getRealmAccess().getRoles());

        // A value already set on the token is kept
        at = new AccessToken();
        at.setRealmAccess(new AccessToken.Access().addRole("role1").verifyCaller(false));
        at.getOtherClaims().put(REALM_ACCESS, realmAccessClaim);
        TokenUtil.convertTokenRolesFromOtherClaims(at);
        Assert.assertEquals(Boolean.FALSE, at.getRealmAccess().getVerifyCaller());
    }

    @Test
    public void testResourceAccessMergeWithNonRolesClaimNextToUnconvertibleClaim() throws IOException {
        // "client1" converts now that non-roles members are kept, "client2" still cannot be converted
        Map<String, Object> attributes = Collections.singletonMap("customer_id", "123");
        Map<String, Object> resourceAccessClaim = new HashMap<>();
        resourceAccessClaim.put("client1", Collections.singletonMap("attributes", attributes));
        resourceAccessClaim.put("client2", "opaque");

        // No client roles anywhere: the raw claim is kept with both entries
        AccessToken at = new AccessToken();
        at.getOtherClaims().put(RESOURCE_ACCESS, resourceAccessClaim);
        TokenUtil.convertTokenRolesFromOtherClaims(at);
        Assert.assertEquals(resourceAccessClaim, at.getOtherClaims().get(RESOURCE_ACCESS));
        Assert.assertTrue(at.getResourceAccess().isEmpty());

        String json = JsonSerialization.writeValueAsString(at);
        Assert.assertEquals(json, 1, countOccurrences(json, "\"" + RESOURCE_ACCESS + "\""));
        assertTrue(json.contains("opaque"));
        assertTrue(json.contains("customer_id"));

        // With client roles on the token, the convertible entry is merged and the other one is dropped,
        // so that "resource_access" is serialized once
        at = new AccessToken();
        at.addAccess("client3").addRole("role3");
        at.getOtherClaims().put(RESOURCE_ACCESS, resourceAccessClaim);
        TokenUtil.convertTokenRolesFromOtherClaims(at);
        Assert.assertNull(at.getOtherClaims().get(RESOURCE_ACCESS));
        Assert.assertEquals(attributes, at.getResourceAccess("client1").getOtherClaims().get("attributes"));
        Assert.assertNull(at.getResourceAccess("client2"));
        Assert.assertEquals(Collections.singleton("role3"), at.getResourceAccess("client3").getRoles());

        json = JsonSerialization.writeValueAsString(at);
        Assert.assertEquals(json, 1, countOccurrences(json, "\"" + RESOURCE_ACCESS + "\""));
    }

    private static int countOccurrences(String text, String token) {
        int count = 0;
        for (int i = text.indexOf(token); i >= 0; i = text.indexOf(token, i + token.length())) {
            count++;
        }
        return count;
    }

    @Test
    public void testResourceAccessMerge() throws IOException {
        Set<String> role1Set = new HashSet<>(Collections.singleton("role1"));
        Map<String, Object> map1 = new HashMap<>();
        map1.put(ROLES, role1Set);

        Set<String> role2Set = new HashSet<>(Collections.singleton("role2"));
        Map<String, Object> map2 = new HashMap<>();
        map2.put(ROLES, role2Set);

        Set<String> rolesSet = new HashSet<>(role1Set);
        rolesSet.addAll(role2Set);

        AccessToken.Access access1 = new AccessToken.Access();
        access1.roles(role1Set);
        Map<String, AccessToken.Access> access1Map = new HashMap<>();
        access1Map.put("client1", access1);

        // No "otherClaims"
        AccessToken at = new AccessToken();
        at.setResourceAccess(access1Map);
        TokenUtil.convertTokenRolesFromOtherClaims(at);
        Assert.assertEquals(1, at.getResourceAccess().size());
        Assert.assertEquals(role1Set, at.getResourceAccess().get("client1").getRoles());

        // Just "otherClaims"
        at = new AccessToken();
        Map<?,?> map = JsonSerialization.readValue(JsonSerialization.writeValueAsString(access1Map), Map.class);
        at.getOtherClaims().put(RESOURCE_ACCESS, map);
        TokenUtil.convertTokenRolesFromOtherClaims(at);
        Assert.assertEquals(1, at.getResourceAccess().size());
        Assert.assertEquals(role1Set, at.getResourceAccess().get("client1").getRoles());

        // Both - different clients
        at = new AccessToken();
        map = JsonSerialization.readValue(JsonSerialization.writeValueAsString(access1Map), Map.class);
        at.getOtherClaims().put(RESOURCE_ACCESS, map);
        Map<String, AccessToken.Access> accessMap = new HashMap<>();
        accessMap.put("client2", access1);
        at.setResourceAccess(accessMap);
        TokenUtil.convertTokenRolesFromOtherClaims(at);
        Assert.assertEquals(2, at.getResourceAccess().size());
        Assert.assertEquals(role1Set, at.getResourceAccess().get("client1").getRoles());
        Assert.assertEquals(role1Set, at.getResourceAccess().get("client2").getRoles());

        // Both - same client
        at = new AccessToken();
        map = JsonSerialization.readValue(JsonSerialization.writeValueAsString(access1Map), Map.class);
        at.getOtherClaims().put(RESOURCE_ACCESS, map);
        accessMap = new HashMap<>();
        AccessToken.Access access2 = new AccessToken.Access();
        access2.roles(role2Set);
        accessMap.put("client1", access2);
        at.setResourceAccess(accessMap);
        TokenUtil.convertTokenRolesFromOtherClaims(at);
        Assert.assertEquals(1, at.getResourceAccess().size());
        Assert.assertEquals(rolesSet, at.getResourceAccess().get("client1").getRoles());

        // Invalid
        at = new AccessToken();
        at.setResourceAccess(access1Map);
        at.getOtherClaims().put(RESOURCE_ACCESS, map1);
        TokenUtil.convertTokenRolesFromOtherClaims(at);
        Assert.assertEquals(1, at.getResourceAccess().size());
        Assert.assertEquals(role1Set, at.getResourceAccess().get("client1").getRoles());
    }

    @Test
    public void testResourceAccessMergeWithUnconvertibleClaim() throws IOException {
        // Regression test for GH issue #52087: a User Attribute protocol mapper can inject a
        // JSON *string* value directly under "resource_access.<client-id>". That value cannot be
        // converted to Access (writeValueAsString wraps it in quotes, readValue fails with
        // IOException). Previously the raw claim was unconditionally removed, leaving an empty
        // "resource_access": {} in the token. The raw claim must be preserved when nothing
        // could be merged.

        // All entries unconvertible -> original claim must be kept
        AccessToken at = new AccessToken();
        Map<String, Object> map = new HashMap<>();
        map.put("client1", "{\"roles\":[\"role1\"]}");
        at.getOtherClaims().put(RESOURCE_ACCESS, map);
        TokenUtil.convertTokenRolesFromOtherClaims(at);
        Assert.assertEquals(0, at.getResourceAccess().size());
        Assert.assertNotNull(at.getOtherClaims().get(RESOURCE_ACCESS));
        // The serialized token still carries the original content
        String json = JsonSerialization.writeValueAsString(at);
        assertTrue(json.contains("role1"));

        // Mixed: one convertible entry, one unconvertible -> raw claim consumed, convertible entry merged
        at = new AccessToken();
        Map<String, Object> mixedMap = new HashMap<>();
        Set<String> role1Set = new HashSet<>(Collections.singleton("role1"));
        Map<String, Object> map1 = new HashMap<>();
        map1.put(ROLES, role1Set);
        mixedMap.put("client1", map1);
        mixedMap.put("client2", "{\"roles\":[\"role2\"]}");
        at.getOtherClaims().put(RESOURCE_ACCESS, mixedMap);
        TokenUtil.convertTokenRolesFromOtherClaims(at);
        Assert.assertEquals(1, at.getResourceAccess().size());
        Assert.assertEquals(role1Set, at.getResourceAccess().get("client1").getRoles());
        Assert.assertNull(at.getOtherClaims().get(RESOURCE_ACCESS));

        // Unconvertible entry with an existing typed resourceAccess -> nothing lost, claim kept
        at = new AccessToken();
        Map<String, AccessToken.Access> accessMap = new HashMap<>();
        AccessToken.Access access1 = new AccessToken.Access();
        access1.roles(role1Set);
        accessMap.put("client2", access1);
        at.setResourceAccess(accessMap);
        at.getOtherClaims().put(RESOURCE_ACCESS, map);
        TokenUtil.convertTokenRolesFromOtherClaims(at);
        Assert.assertEquals(1, at.getResourceAccess().size());
        Assert.assertEquals(role1Set, at.getResourceAccess().get("client2").getRoles());
        // Removed, as it would otherwise be serialized as a second "resource_access" member
        Assert.assertNull(at.getOtherClaims().get(RESOURCE_ACCESS));
    }

}
