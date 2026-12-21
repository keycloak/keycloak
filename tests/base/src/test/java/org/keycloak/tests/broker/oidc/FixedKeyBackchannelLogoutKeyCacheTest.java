package org.keycloak.tests.broker.oidc;

import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;

import jakarta.ws.rs.core.Response;

import org.keycloak.broker.jwtauthorizationgrant.JWTAuthorizationGrantConfig;
import org.keycloak.broker.oidc.OIDCIdentityProviderConfig;
import org.keycloak.broker.oidc.OIDCIdentityProviderFactory;
import org.keycloak.common.util.PemUtils;
import org.keycloak.common.util.Time;
import org.keycloak.crypto.KeyWrapper;
import org.keycloak.keys.loader.PublicKeyStorageManager;
import org.keycloak.models.IdentityProviderModel;
import org.keycloak.models.RealmModel;
import org.keycloak.representations.idm.IdentityProviderRepresentation;
import org.keycloak.testframework.annotations.InjectRealm;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.oauth.OAuthClient;
import org.keycloak.testframework.oauth.annotations.InjectOAuthClient;
import org.keycloak.testframework.realm.ManagedRealm;
import org.keycloak.testframework.remote.runonserver.InjectRunOnServer;
import org.keycloak.testframework.remote.runonserver.RunOnServerClient;
import org.keycloak.testframework.remote.timeoffset.InjectTimeOffSet;
import org.keycloak.testframework.remote.timeoffset.TimeOffSet;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

@KeycloakIntegrationTest
public class FixedKeyBackchannelLogoutKeyCacheTest {

    private static final String IDP_ALIAS = "fixed-key-oidc";
    private static final String ISSUER = "https://fixed-key-issuer.example.test";
    private static final String CLIENT_ID = "fixed-key-client";
    private static final String KID = "real-kid";

    @InjectRealm
    ManagedRealm realm;

    @InjectOAuthClient
    OAuthClient oAuthClient;

    @InjectRunOnServer
    RunOnServerClient runOnServer;

    @InjectTimeOffSet
    TimeOffSet timeOffSet;

    @BeforeEach
    public void configureIdentityProvider() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        KeyPair keyPair = generator.generateKeyPair();
        String pem = PemUtils.encodeKey(keyPair.getPublic());

        IdentityProviderRepresentation idp = new IdentityProviderRepresentation();
        idp.setAlias(IDP_ALIAS);
        idp.setProviderId(OIDCIdentityProviderFactory.PROVIDER_ID);
        idp.setEnabled(true);
        idp.setConfig(Map.of(
                "clientId", CLIENT_ID,
                IdentityProviderModel.ISSUER, ISSUER,
                OIDCIdentityProviderConfig.USE_JWKS_URL, Boolean.FALSE.toString(),
                OIDCIdentityProviderConfig.VALIDATE_SIGNATURE, Boolean.TRUE.toString(),
                OIDCIdentityProviderConfig.PUBLIC_KEY_SIGNATURE_VERIFIER, pem));

        try (Response response = realm.admin().identityProviders().create(idp)) {
            Assertions.assertEquals(Response.Status.CREATED.getStatusCode(), response.getStatus());
        }
    }

    @AfterEach
    public void cleanup() {
        runOnServer.run(session -> {
            RealmModel realmModel = session.getContext().getRealm();
            realmModel.removeIdentityProviderByAlias(IDP_ALIAS);
        });
    }

    @Test
    public void testUnauthenticatedLogoutTokenWithUnsupportedAlgDoesNotPoisonEmptyCache() {
        // Unsigned token: only the claims checked before signature validation are valid
        postLogoutToken(unsignedLogoutToken("{\"alg\":\"HS256\",\"kid\":\"junk\"}"), 400);

        assertFixedKeyResolvable("after the unauthenticated logout request");
    }

    @Test
    public void testUnauthenticatedLogoutTokenWithUnsupportedKidDoesNotPoisonEmptyCache() {
        postLogoutToken(unsignedLogoutToken("{\"alg\":\"RS256\",\"kid\":\"junk\"}"), 400);

        assertFixedKeyResolvable("after the unauthenticated logout request");
    }

    @Test
    public void testFixedKeyLookupRejectsMismatchedConfiguredKid() {
        runOnServer.run(session -> {
            RealmModel realmModel = session.getContext().getRealm();
            OIDCIdentityProviderConfig config = new OIDCIdentityProviderConfig(realmModel.getIdentityProviderByAlias(IDP_ALIAS));
            config.setPublicKeySignatureVerifierKeyId(KID);

            Assertions.assertNull(PublicKeyStorageManager.getIdentityProviderKeyWrapper(session, realmModel, config, "other-kid", "RS256"));
            Assertions.assertNotNull(PublicKeyStorageManager.getIdentityProviderKeyWrapper(session, realmModel, config, KID, "RS256"));
        });
    }

    @Test
    public void testUnauthenticatedLogoutTokenWithRealKidAndDifferentAlgDoesNotRelabelFixedKey() {
        runOnServer.run(session -> {
            RealmModel realmModel = session.getContext().getRealm();
            IdentityProviderModel model = realmModel.getIdentityProviderByAlias(IDP_ALIAS);
            Map<String, String> config = new HashMap<>(model.getConfig());
            config.put(JWTAuthorizationGrantConfig.PUBLIC_KEY_SIGNATURE_VERIFIER_KEY_ID, KID);
            model.setConfig(config);
            realmModel.updateIdentityProvider(model);
        });

        timeOffSet.set(Time.getOffset() + 20);

        postLogoutToken(unsignedLogoutToken("{\"alg\":\"RS512\",\"kid\":\"" + KID + "\"}"), 400);

        String resolvedAlgorithm = runOnServer.fetch(session -> {
            RealmModel realmModel = session.getContext().getRealm();
            OIDCIdentityProviderConfig config = new OIDCIdentityProviderConfig(realmModel.getIdentityProviderByAlias(IDP_ALIAS));
            KeyWrapper key = PublicKeyStorageManager.getIdentityProviderKeyWrapper(session, realmModel, config, KID, "RS256");
            return key == null ? null : key.getAlgorithm();
        }, String.class);

        Assertions.assertEquals("RS256", resolvedAlgorithm);
    }

    @Test
    public void testRepeatedLogoutTokensDoNotMakeFixedKeyUnavailable() {
        assertFixedKeyResolvable("before");

        for (int i = 0; i < 5; i++) {
            timeOffSet.set(Time.getOffset() + 11);
            postLogoutToken(unsignedLogoutToken("{\"alg\":\"HS256\",\"kid\":\"junk\"}"), 400);
            Assertions.assertTrue(isFixedKeyResolvable(), "Fixed key must stay resolvable in round " + i);
        }
    }

    private boolean isFixedKeyResolvable() {
        return runOnServer.fetch(session -> {
            RealmModel realmModel = session.getContext().getRealm();
            OIDCIdentityProviderConfig config = new OIDCIdentityProviderConfig(realmModel.getIdentityProviderByAlias(IDP_ALIAS));
            return PublicKeyStorageManager.getIdentityProviderKeyWrapper(session, realmModel, config, KID, "RS256") != null;
        }, Boolean.class);
    }

    private void assertFixedKeyResolvable(String when) {
        runOnServer.run(session -> {
            RealmModel realmModel = session.getContext().getRealm();
            OIDCIdentityProviderConfig config = new OIDCIdentityProviderConfig(realmModel.getIdentityProviderByAlias(IDP_ALIAS));
            Assertions.assertNotNull(
                    PublicKeyStorageManager.getIdentityProviderKeyWrapper(session, realmModel, config, KID, "RS256"),
                    "Fixed key must be resolvable for the legitimate kid and alg " + when);
        });
    }

    private String unsignedLogoutToken(String header) {
        long now = Time.currentTime();
        String payload = "{\"iss\":\"" + ISSUER + "\",\"aud\":\"" + CLIENT_ID + "\",\"iat\":" + now + ",\"exp\":" + (now + 300)
                + ",\"jti\":\"" + java.util.UUID.randomUUID() + "\",\"sid\":\"sid\","
                + "\"events\":{\"http://schemas.openid.net/event/backchannel-logout\":{}}}";
        Base64.Encoder encoder = Base64.getUrlEncoder().withoutPadding();
        return encoder.encodeToString(header.getBytes(StandardCharsets.UTF_8)) + "."
                + encoder.encodeToString(payload.getBytes(StandardCharsets.UTF_8)) + ".c2ln";
    }

    private void postLogoutToken(String token, int expectedStatus) {
        Assertions.assertEquals(expectedStatus, oAuthClient.doBackchannelLogout(token).getStatusCode());
    }
}
