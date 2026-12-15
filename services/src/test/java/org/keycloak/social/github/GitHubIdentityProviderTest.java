/*
 * Copyright 2020 Red Hat, Inc. and/or its affiliates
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
package org.keycloak.social.github;

import java.lang.reflect.Proxy;

import org.keycloak.broker.oidc.OAuth2IdentityProviderConfig;
import org.keycloak.broker.oidc.mappers.AbstractJsonUserAttributeMapper;
import org.keycloak.broker.provider.AbstractIdentityProvider;
import org.keycloak.broker.provider.BrokeredIdentityContext;
import org.keycloak.models.UserModel;
import org.keycloak.models.utils.KeycloakModelUtils;
import org.keycloak.representations.IDToken;
import org.keycloak.services.resteasy.ResteasyKeycloakSession;
import org.keycloak.services.resteasy.ResteasyKeycloakSessionFactory;
import org.keycloak.sessions.AuthenticationSessionModel;
import org.keycloak.storage.adapter.InMemoryUserAdapter;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.Assert;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Unit test for {@link org.keycloak.social.github.GitHubIdentityProvider}.
 *
 * @author Neon Ngo
 */
public class GitHubIdentityProviderTest {

    private static final ResteasyKeycloakSessionFactory SESSION_FACTORY = new ResteasyKeycloakSessionFactory();

    /**
     * Test constructor with empty config (i.e. to use default values).
     * This also tests GitHubIdentityProvider.getProfileEndpointForValidation(null).
     */
    @Test
    public void testGitHubIdentityProvider() {
        OAuth2IdentityProviderConfig config = new OAuth2IdentityProviderConfig();
        GitHubIdentityProvider idp = new GitHubIdentityProvider(null, config);

        validateUrls(idp, GitHubIdentityProvider.DEFAULT_BASE_URL, GitHubIdentityProvider.DEFAULT_API_URL);
    }

    /**
     * Test constructor with config overrides of default base URL and API URL.
     */
    @Test
    public void testGitHubIdentityProviderOverrides() {
        OAuth2IdentityProviderConfig config = new OAuth2IdentityProviderConfig();
        String baseUrl = "https://test.com";
        String apiUrl  = "https://api.test.com";
        config.getConfig().put(GitHubIdentityProvider.BASE_URL_KEY, baseUrl);
        config.getConfig().put(GitHubIdentityProvider.API_URL_KEY, apiUrl);
        GitHubIdentityProvider idp = new GitHubIdentityProvider(null, config);

        validateUrls(idp, baseUrl, apiUrl);
    }

    protected void validateUrls(GitHubIdentityProvider idp, String baseUrl, String apiUrl) {
        OAuth2IdentityProviderConfig config = idp.getConfig();
        assertEquals(baseUrl + GitHubIdentityProvider.AUTH_FRAGMENT, config.getAuthorizationUrl());
        assertEquals(baseUrl + GitHubIdentityProvider.TOKEN_FRAGMENT, config.getTokenUrl());
        assertEquals(apiUrl + GitHubIdentityProvider.EMAIL_FRAGMENT, config.getConfig().get(GitHubIdentityProvider.EMAIL_URL_KEY));
        assertEquals(apiUrl + GitHubIdentityProvider.PROFILE_FRAGMENT, config.getUserInfoUrl());
        assertEquals(apiUrl + GitHubIdentityProvider.PROFILE_FRAGMENT, idp.getProfileEndpointForValidation(null));
    }

    /**
     * An account that keeps its e-mail address private has none in its profile; the address resolved from the
     * e-mail list reaches the brokered identity and the profile the mappers read alike.
     */
    @Test
    public void testResolvedEmailReachesMapperProfile() throws Exception {
        OAuth2IdentityProviderConfig config = new OAuth2IdentityProviderConfig();
        config.setEnabled(true);
        GitHubIdentityProvider idp = new GitHubIdentityProvider(null, config);
        JsonNode profile = new ObjectMapper().readTree("{\"id\": 1, \"login\": \"octocat\", \"email\": null}");
        BrokeredIdentityContext user = idp.extractIdentityFromProfile(null, profile);

        idp.setResolvedEmail(user, "octocat@example.com", true);

        assertEquals("octocat@example.com", user.getEmail());
        JsonNode stored = (JsonNode) user.getContextData().get(AbstractJsonUserAttributeMapper.CONTEXT_JSON_NODE);
        assertEquals("octocat@example.com", stored.get("email").asText());
        assertEquals(Boolean.TRUE, user.getContextData().get(IDToken.EMAIL_VERIFIED));
    }

    @Test
    public void resolvePrimaryEmail_primaryUnverified_isUnverified() throws Exception {
        JsonNode emails = new ObjectMapper().readTree("""
                [
                  {"email":"secondary@example.com","primary":false,"verified":true},
                  {"email":"primary@example.com","primary":true,"verified":false}
                ]
                """);

        GitHubIdentityProvider.PrimaryEmail primary = GitHubIdentityProvider.resolvePrimaryEmail(emails);

        assertEquals("primary@example.com", primary.email());
        assertFalse(primary.verified());
    }

    @Test
    public void resolvePrimaryEmail_primaryVerified_isVerified() throws Exception {
        JsonNode emails = new ObjectMapper().readTree("""
                [
                  {"email":"primary@example.com","primary":true,"verified":true}
                ]
                """);

        GitHubIdentityProvider.PrimaryEmail primary = GitHubIdentityProvider.resolvePrimaryEmail(emails);

        assertEquals("primary@example.com", primary.email());
        assertTrue(primary.verified());
    }

    @Test
    public void resolvePrimaryEmail_missingVerified_isUnverified() throws Exception {
        JsonNode emails = new ObjectMapper().readTree("""
                [
                  {"email":"primary@example.com","primary":true}
                ]
                """);

        GitHubIdentityProvider.PrimaryEmail primary = GitHubIdentityProvider.resolvePrimaryEmail(emails);

        assertEquals("primary@example.com", primary.email());
        assertFalse("unavailable verification status must not be treated as confirmed", primary.verified());
    }

    @Test
    public void resolvePrimaryEmail_noPrimary_returnsNull() throws Exception {
        JsonNode emails = new ObjectMapper().readTree("""
                [
                  {"email":"only@example.com","primary":false,"verified":true}
                ]
                """);

        assertNull(GitHubIdentityProvider.resolvePrimaryEmail(emails));
    }

    @Test
    public void setEmailVerified_trustEmail_primaryUnverified_staysUnverified() {
        Assert.assertFalse(applySetEmailVerified(true, false, true));
    }

    @Test
    public void setEmailVerified_trustEmail_primaryVerified_marksVerified() {
        Assert.assertTrue(applySetEmailVerified(true, true, false));
    }

    @Test
    public void setEmailVerified_trustEmailDisabled_ignoresGitHubVerified() {
        Assert.assertFalse(applySetEmailVerified(false, true, true));
    }

    @Test
    public void setEmailVerified_noGitHubStatus_fallsBackToTrustEmail() {
        TestGitHubIdentityProvider idp = createProvider(true);
        BrokeredIdentityContext context = new BrokeredIdentityContext("1", idp.getConfig());
        context.setEmail("public@example.com");
        context.setAuthenticationSession(authSession(true));

        UserModel user = createUser();
        user.setEmailVerified(false);
        idp.callSetEmailVerified(user, context);

        assertTrue("public profile e-mail has no GitHub verified flag; Trust Email default still applies",
                user.isEmailVerified());
    }

    private boolean applySetEmailVerified(boolean trustEmail, boolean githubVerified, boolean initialUserVerified) {
        TestGitHubIdentityProvider idp = createProvider(trustEmail);
        BrokeredIdentityContext context = new BrokeredIdentityContext("1", idp.getConfig());
        context.setEmail("primary@example.com");
        context.getContextData().put(IDToken.EMAIL_VERIFIED, githubVerified);
        context.setAuthenticationSession(authSession(true));

        UserModel user = createUser();
        user.setEmailVerified(initialUserVerified);
        idp.callSetEmailVerified(user, context);
        return user.isEmailVerified();
    }

    private TestGitHubIdentityProvider createProvider(boolean trustEmail) {
        OAuth2IdentityProviderConfig config = new OAuth2IdentityProviderConfig();
        config.setAlias("github");
        config.setEnabled(true);
        config.setTrustEmail(trustEmail);
        return new TestGitHubIdentityProvider(config);
    }

    private AuthenticationSessionModel authSession(boolean newUser) {
        return (AuthenticationSessionModel) Proxy.newProxyInstance(
                AuthenticationSessionModel.class.getClassLoader(), new Class<?>[] { AuthenticationSessionModel.class },
                (proxy, method, args) -> "getAuthNote".equals(method.getName())
                        && AbstractIdentityProvider.BROKER_REGISTERED_NEW_USER.equals(args[0])
                        ? String.valueOf(newUser) : null);
    }

    private UserModel createUser() {
        return new InMemoryUserAdapter(new ResteasyKeycloakSession(SESSION_FACTORY), null, KeycloakModelUtils.generateId());
    }

    private static class TestGitHubIdentityProvider extends GitHubIdentityProvider {

        TestGitHubIdentityProvider(OAuth2IdentityProviderConfig config) {
            super(null, config);
        }

        void callSetEmailVerified(UserModel user, BrokeredIdentityContext context) {
            setEmailVerified(user, context);
        }
    }

}
