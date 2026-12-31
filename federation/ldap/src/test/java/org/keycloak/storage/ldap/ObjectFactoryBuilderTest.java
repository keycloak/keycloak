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

package org.keycloak.storage.ldap;

import java.util.Hashtable;
import javax.naming.CommunicationException;
import javax.naming.Context;
import javax.naming.Reference;
import javax.naming.StringRefAddr;
import javax.naming.spi.ObjectFactory;

import org.keycloak.models.LDAPConstants;

import org.junit.Assert;
import org.junit.Test;

/**
 * Tests which referral references {@link ObjectFactoryBuilder} follows. The environment of the referring context is
 * reused for the referral, so a referral to a host that is not configured would bind with the credentials configured
 * for the configured server.
 */
public class ObjectFactoryBuilderTest {

    private static final String BIND_DN = "cn=admin,dc=keycloak,dc=org";
    private static final String BIND_CREDENTIAL = "secret";

    private static Hashtable<Object, Object> environment(String connectionUrl) {
        // JNDI narrows the provider URL of a failover list to the server it selected, and the referral context
        // replaces it with the referral URL, so the configured list is carried separately.
        return environment(connectionUrl, connectionUrl.trim().split("\\s+")[0]);
    }

    private static Hashtable<Object, Object> environment(String connectionUrl, String providerUrl) {
        Hashtable<Object, Object> env = new Hashtable<>();
        if (connectionUrl != null) {
            env.put(LDAPConstants.PROVIDER_CONNECTION_URL, connectionUrl);
        }
        env.put(Context.PROVIDER_URL, providerUrl);
        env.put(Context.SECURITY_AUTHENTICATION, "simple");
        env.put(Context.SECURITY_PRINCIPAL, BIND_DN);
        env.put(Context.SECURITY_CREDENTIALS, BIND_CREDENTIAL);
        return env;
    }

    private static Reference referral(String url) {
        // The reference the LDAP provider creates for a referral, see com.sun.jndi.ldap.LdapReferralContext
        return new Reference("javax.naming.directory.DirContext", new StringRefAddr("URL", url));
    }

    private static void assertFollowed(String connectionUrl, String referralUrl) throws Exception {
        assertFollowed(environment(connectionUrl), referralUrl);
    }

    private static void assertFollowed(Hashtable<Object, Object> environment, String referralUrl) throws Exception {
        ObjectFactory factory = new ObjectFactoryBuilder().createObjectFactory(referral(referralUrl), environment);
        Assert.assertNotNull(factory);
    }

    private static void assertNotFollowed(String connectionUrl, String referralUrl) {
        assertNotFollowed(environment(connectionUrl), referralUrl);
    }

    private static void assertNotFollowed(Hashtable<Object, Object> environment, String referralUrl) {
        ObjectFactoryBuilder builder = new ObjectFactoryBuilder();
        Assert.assertThrows(CommunicationException.class,
                () -> builder.createObjectFactory(referral(referralUrl), environment));
    }

    @Test
    public void followsReferralToTheConfiguredServer() throws Exception {
        assertFollowed("ldap://ldap.keycloak.org:389", "ldap://ldap.keycloak.org:389/dc=keycloak,dc=org");
    }

    @Test
    public void followsReferralWithTheDefaultPortAndADifferentCase() throws Exception {
        assertFollowed("ldap://ldap.keycloak.org:389", "ldap://LDAP.Keycloak.ORG/ou=people,dc=keycloak,dc=org");
    }

    @Test
    public void followsReferralToAnyServerOfTheConnectionUrl() throws Exception {
        assertFollowed("ldap://ldap1.keycloak.org:389 ldap://ldap2.keycloak.org:389", "ldap://ldap2.keycloak.org/dc=keycloak,dc=org");
    }

    @Test
    public void followsReferralToAnotherServerOfTheConnectionUrlOnASecondHop() throws Exception {
        // The referral context replaces the provider URL with the referral it is following, so a referral returned by
        // the referred server must still be checked against the whole configured connection URL.
        assertFollowed(environment("ldap://ldap1.keycloak.org:389 ldap://ldap2.keycloak.org:389", "ldap://ldap2.keycloak.org:389/dc=keycloak,dc=org"),
                "ldap://ldap1.keycloak.org/ou=people,dc=keycloak,dc=org");
    }

    @Test
    public void doesNotFollowReferralToAnotherHost() {
        assertNotFollowed("ldap://ldap.keycloak.org:389", "ldap://attacker.example/dc=keycloak,dc=org");
    }

    @Test
    public void doesNotFollowReferralToAnotherPort() {
        assertNotFollowed("ldap://ldap.keycloak.org:389", "ldap://ldap.keycloak.org:1389/dc=keycloak,dc=org");
    }

    @Test
    public void doesNotFollowPlainReferralOfASecureConnection() {
        assertNotFollowed("ldaps://ldap.keycloak.org", "ldap://ldap.keycloak.org/dc=keycloak,dc=org");
    }

    @Test
    public void doesNotFollowReferralNamingTheConfiguredServerAsUserInfo() {
        assertNotFollowed("ldap://ldap.keycloak.org:389", "ldap://ldap.keycloak.org@attacker.example/dc=keycloak,dc=org");
    }

    @Test
    public void doesNotFollowReferralWithoutAHost() {
        assertNotFollowed("ldap://ldap.keycloak.org:389", "ldap:///dc=keycloak,dc=org");
    }

    @Test
    public void doesNotFollowReferralWhereOneOfSeveralUrlsIsNotConfigured() {
        assertNotFollowed("ldap://ldap.keycloak.org:389", "ldap://ldap.keycloak.org/dc=keycloak,dc=org ldap://attacker.example/dc=keycloak,dc=org");
    }

    @Test
    public void doesNotFollowPlainReferralOfASecureConnectionOnTheSamePort() {
        // Without the scheme in the comparison, ldaps://host and ldap://host:636 would look like the same server and
        // the bind would be downgraded to cleartext.
        assertNotFollowed("ldaps://ldap.keycloak.org:636", "ldap://ldap.keycloak.org:636/dc=keycloak,dc=org");
    }

    @Test
    public void doesNotFollowReferralWithoutAConfiguredConnectionUrl() {
        assertNotFollowed(environment(null, "ldap://ldap.keycloak.org:389"), "ldap://ldap.keycloak.org:389/dc=keycloak,dc=org");
    }

    @Test
    public void doesNotFollowReferenceWithAnotherScheme() {
        assertNotFollowed("ldap://ldap.keycloak.org:389", "rmi://attacker.example/payload");
    }
}
