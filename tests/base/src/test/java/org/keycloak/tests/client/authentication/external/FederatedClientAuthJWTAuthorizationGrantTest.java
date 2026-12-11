package org.keycloak.tests.client.authentication.external;

import java.security.KeyPair;
import java.util.UUID;

import org.keycloak.authentication.authenticators.client.FederatedJWTClientAuthenticator;
import org.keycloak.broker.jwtauthorizationgrant.JWTAuthorizationGrantConfig;
import org.keycloak.broker.jwtauthorizationgrant.JWTAuthorizationGrantIdentityProviderFactory;
import org.keycloak.broker.oidc.OIDCIdentityProviderConfig;
import org.keycloak.common.util.KeyUtils;
import org.keycloak.common.util.Time;
import org.keycloak.crypto.Algorithm;
import org.keycloak.crypto.AsymmetricSignatureSignerContext;
import org.keycloak.crypto.KeyType;
import org.keycloak.crypto.KeyWrapper;
import org.keycloak.jose.jwk.JSONWebKeySet;
import org.keycloak.jose.jwk.JWK;
import org.keycloak.jose.jwk.JWKBuilder;
import org.keycloak.jose.jws.JWSBuilder;
import org.keycloak.models.IdentityProviderModel;
import org.keycloak.representations.JsonWebToken;
import org.keycloak.testframework.annotations.InjectRealm;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.oauth.OAuthIdentityProvider;
import org.keycloak.testframework.oauth.annotations.InjectOAuthIdentityProvider;
import org.keycloak.testframework.realm.ClientBuilder;
import org.keycloak.testframework.realm.IdentityProviderBuilder;
import org.keycloak.testframework.realm.ManagedRealm;
import org.keycloak.testframework.realm.RealmBuilder;
import org.keycloak.testframework.realm.RealmConfig;
import org.keycloak.util.JsonSerialization;

import org.junit.jupiter.api.Test;

@KeycloakIntegrationTest
public class FederatedClientAuthJWTAuthorizationGrantTest extends AbstractBaseClientAuthTest {

    private static final String IDP_ALIAS = "jwt-grant-idp";

    private static final String TOKEN_ISSUER = "http://127.0.0.1:8500";
    private static final String INTERNAL_CLIENT_ID = "internal-myclient";
    private static final String EXTERNAL_CLIENT_ID = "external-myclient";

    @InjectRealm(config = JWTAuthorizationGrantClientAuthRealmConfig.class)
    protected ManagedRealm realm;

    @InjectOAuthIdentityProvider
    OAuthIdentityProvider identityProvider;

    public FederatedClientAuthJWTAuthorizationGrantTest() {
        super(TOKEN_ISSUER, INTERNAL_CLIENT_ID, EXTERNAL_CLIENT_ID, IDP_ALIAS);
    }

    @Test
    public void testClientAssertionsDisabledByDefault() {
        realm.updateIdentityProvider(IDP_ALIAS, rep -> rep.getConfig().remove(OIDCIdentityProviderConfig.SUPPORTS_CLIENT_ASSERTIONS));

        JsonWebToken jwt = createDefaultToken();
        assertFailure(doClientGrant(jwt));
        assertFailure(null, TOKEN_ISSUER, EXTERNAL_CLIENT_ID, jwt.getId(), "client_not_found", events.poll());
    }

    @Test
    public void testClientAssertionsDisabled() {
        realm.updateIdentityProvider(IDP_ALIAS, rep -> rep.getConfig().put(OIDCIdentityProviderConfig.SUPPORTS_CLIENT_ASSERTIONS, "false"));

        JsonWebToken jwt = createDefaultToken();
        assertFailure(doClientGrant(jwt));
        assertFailure(null, TOKEN_ISSUER, EXTERNAL_CLIENT_ID, jwt.getId(), "client_not_found", events.poll());
    }

    @Test
    public void testClientAssertionReuseNotAllowed() {
        String jws = identityProvider.encodeToken(createDefaultToken());
        assertSuccess(INTERNAL_CLIENT_ID, doClientGrant(jws));
        assertFailure("Token reuse detected", doClientGrant(jws));
    }

    @Test
    public void testClientAssertionReuseAllowed() {
        realm.updateIdentityProvider(IDP_ALIAS, rep -> rep.getConfig().put(OIDCIdentityProviderConfig.SUPPORTS_CLIENT_ASSERTION_REUSE, "true"));

        String jws = identityProvider.encodeToken(createDefaultToken());
        assertSuccess(INTERNAL_CLIENT_ID, doClientGrant(jws));
        assertSuccess(INTERNAL_CLIENT_ID, doClientGrant(jws));
    }

    @Test
    public void testAllowedClockSkew() {
        realm.updateIdentityProvider(IDP_ALIAS, rep -> rep.getConfig().put(JWTAuthorizationGrantConfig.JWT_AUTHORIZATION_GRANT_ALLOWED_CLOCK_SKEW, "30"));

        // nbf and iat within the allowed clock skew
        JsonWebToken jwt = createDefaultToken();
        jwt.nbf((long) (Time.currentTime() + 20));
        jwt.iat((long) (Time.currentTime() + 20));
        assertSuccess(INTERNAL_CLIENT_ID, doClientGrant(jwt));
        assertSuccess(INTERNAL_CLIENT_ID, jwt.getId(), TOKEN_ISSUER, EXTERNAL_CLIENT_ID, events.poll());

        // nbf outside the allowed clock skew
        jwt = createDefaultToken();
        jwt.nbf((long) (Time.currentTime() + 60));
        assertFailure("Token is not active", doClientGrant(jwt));
        assertFailure(INTERNAL_CLIENT_ID, TOKEN_ISSUER, EXTERNAL_CLIENT_ID, jwt.getId(), events.poll());

        // iat outside the allowed clock skew
        jwt = createDefaultToken();
        jwt.iat((long) (Time.currentTime() + 60));
        assertFailure("Token was issued in the future", doClientGrant(jwt));
        assertFailure(INTERNAL_CLIENT_ID, TOKEN_ISSUER, EXTERNAL_CLIENT_ID, jwt.getId(), events.poll());
    }

    @Test
    public void testNoClockSkewByDefault() {
        // nbf and iat that the allowed clock skew would accept are rejected when no clock skew is configured
        JsonWebToken jwt = createDefaultToken();
        jwt.nbf((long) (Time.currentTime() + 20));
        assertFailure("Token is not active", doClientGrant(jwt));
        assertFailure(INTERNAL_CLIENT_ID, TOKEN_ISSUER, EXTERNAL_CLIENT_ID, jwt.getId(), events.poll());

        jwt = createDefaultToken();
        jwt.iat((long) (Time.currentTime() + 20));
        assertFailure("Token was issued in the future", doClientGrant(jwt));
        assertFailure(INTERNAL_CLIENT_ID, TOKEN_ISSUER, EXTERNAL_CLIENT_ID, jwt.getId(), events.poll());
    }

    @Test
    public void testRS384WithJwkWithoutAlg() throws Exception {
        KeyPair keyPair = KeyUtils.generateRsaKeyPair(2048);
        JWK jwk = JWKBuilder.create().rsa(keyPair.getPublic());
        // "alg" is optional in a JWK (RFC 7517)
        jwk.setAlgorithm(null);
        JSONWebKeySet jwks = new JSONWebKeySet();
        jwks.setKeys(new JWK[] { jwk });
        String jwksWithoutAlg = JsonSerialization.writeValueAsString(jwks);

        realm.updateIdentityProvider(IDP_ALIAS, rep -> {
            rep.getConfig().put(OIDCIdentityProviderConfig.USE_JWKS_URL, Boolean.FALSE.toString());
            rep.getConfig().put(OIDCIdentityProviderConfig.JWKS_URL, "");
            rep.getConfig().put(OIDCIdentityProviderConfig.PUBLIC_KEY_SIGNATURE_VERIFIER, jwksWithoutAlg);
        });

        KeyWrapper signingKey = new KeyWrapper();
        signingKey.setKid(jwk.getKeyId());
        signingKey.setType(KeyType.RSA);
        signingKey.setAlgorithm(Algorithm.RS384);
        signingKey.setPrivateKey(keyPair.getPrivate());
        signingKey.setPublicKey(keyPair.getPublic());

        JsonWebToken jwt = createDefaultToken();
        String jws = new JWSBuilder().type("JWT").jsonContent(jwt).sign(new AsymmetricSignatureSignerContext(signingKey));
        assertSuccess(INTERNAL_CLIENT_ID, doClientGrant(jws));
        assertSuccess(INTERNAL_CLIENT_ID, jwt.getId(), TOKEN_ISSUER, EXTERNAL_CLIENT_ID, events.poll());
    }

    @Override
    protected OAuthIdentityProvider getIdentityProvider() {
        return identityProvider;
    }

    @Override
    protected JsonWebToken createDefaultToken() {
        JsonWebToken token = new JsonWebToken();
        token.id(UUID.randomUUID().toString());
        token.issuer(TOKEN_ISSUER);
        token.audience(oAuthClient.getEndpoints().getIssuer());
        token.iat((long) Time.currentTime());
        token.exp((long) (Time.currentTime() + 300));
        token.subject(EXTERNAL_CLIENT_ID);
        return token;
    }

    @Override
    public ManagedRealm getRealm() {
        return realm;
    }

    public static class JWTAuthorizationGrantClientAuthRealmConfig implements RealmConfig {

        @Override
        public RealmBuilder configure(RealmBuilder realm) {
            realm.identityProviders(
                    IdentityProviderBuilder.create()
                            .providerId(JWTAuthorizationGrantIdentityProviderFactory.PROVIDER_ID)
                            .alias(IDP_ALIAS)
                            .attribute(IdentityProviderModel.ISSUER, TOKEN_ISSUER)
                            .attribute(OIDCIdentityProviderConfig.USE_JWKS_URL, "true")
                            .attribute(OIDCIdentityProviderConfig.JWKS_URL, TOKEN_ISSUER + "/idp/jwks")
                            .attribute(OIDCIdentityProviderConfig.SUPPORTS_CLIENT_ASSERTIONS, "true")
                            .build());

            realm.clients(ClientBuilder.create(INTERNAL_CLIENT_ID)
                    .serviceAccountsEnabled(true)
                    .authenticatorType(FederatedJWTClientAuthenticator.PROVIDER_ID)
                    .attribute(FederatedJWTClientAuthenticator.JWT_CREDENTIAL_ISSUER_KEY, IDP_ALIAS)
                    .attribute(FederatedJWTClientAuthenticator.JWT_CREDENTIAL_SUBJECT_KEY, EXTERNAL_CLIENT_ID));

            return realm;
        }
    }
}
