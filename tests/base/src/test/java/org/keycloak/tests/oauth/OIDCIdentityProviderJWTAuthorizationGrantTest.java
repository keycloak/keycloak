package org.keycloak.tests.oauth;

import java.util.concurrent.atomic.AtomicBoolean;

import jakarta.ws.rs.core.Response;

import org.keycloak.admin.client.resource.ClientResource;
import org.keycloak.admin.client.resource.OrganizationResource;
import org.keycloak.broker.oidc.OIDCIdentityProviderConfig;
import org.keycloak.broker.oidc.OIDCIdentityProviderFactory;
import org.keycloak.events.Details;
import org.keycloak.models.IdentityProviderModel;
import org.keycloak.protocol.oidc.OIDCConfigAttributes;
import org.keycloak.representations.JsonWebToken;
import org.keycloak.representations.idm.FederatedIdentityRepresentation;
import org.keycloak.representations.idm.IdentityProviderRepresentation;
import org.keycloak.representations.idm.MembershipType;
import org.keycloak.representations.idm.OrganizationRepresentation;
import org.keycloak.testframework.annotations.InjectRealm;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.events.EventAssertion;
import org.keycloak.testframework.realm.IdentityProviderBuilder;
import org.keycloak.testframework.realm.ManagedClient;
import org.keycloak.testframework.realm.ManagedRealm;
import org.keycloak.testframework.realm.RealmBuilder;
import org.keycloak.testframework.util.ApiUtil;
import org.keycloak.tests.utils.admin.AdminApiUtil;
import org.keycloak.testsuite.util.oauth.AccessTokenResponse;

import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;

import static org.junit.jupiter.api.Assertions.assertEquals;

@KeycloakIntegrationTest
@TestMethodOrder(MethodOrderer.MethodName.class)
public class OIDCIdentityProviderJWTAuthorizationGrantTest extends AbstractJWTAuthorizationGrantTest {

    @InjectRealm(config = OIDCIdentityProviderJWTAuthorizationGrantTest.JWTAuthorizationGrantRealmConfig.class)
    protected ManagedRealm realm;

    @Test
    public void testNotAllowedIdentityProvider() {
        realm.updateIdentityProvider(IDP_ALIAS, rep -> {
            rep.getConfig().put(OIDCIdentityProviderConfig.JWT_AUTHORIZATION_GRANT_ENABLED, "false");
        });

        String jwt = getIdentityProvider().encodeToken(createAuthorizationGrantToken("basic-user-id", oAuthClient.getEndpoints().getIssuer(), IDP_ISSUER));
        AccessTokenResponse response = oAuthClient.jwtAuthorizationGrantRequest(jwt).send();
        EventAssertion event = assertFailure("No Identity Provider for provided issuer", response, events.poll());
        event.details(Details.IDENTITY_PROVIDER_ISSUER, IDP_ISSUER);
        event.details(Details.IDENTITY_PROVIDER_USER_ID, "basic-user-id");
    }

    @Test
    public void testValidateSignatureDisabled() {
        realm.updateIdentityProvider(IDP_ALIAS, rep -> {
            rep.getConfig().put(OIDCIdentityProviderConfig.VALIDATE_SIGNATURE, "false");
        });

        // Test with JWT signed by invalid key. It tests that signature validation is triggered even if "validate signature" switch on OIDC provider is false
        testInvalidSignature();

        // Test with correct signature
        String jwt = getIdentityProvider().encodeToken(createAuthorizationGrantToken("basic-user-id", oAuthClient.getEndpoints().getIssuer(), IDP_ISSUER));
        AccessTokenResponse response = oAuthClient.jwtAuthorizationGrantRequest(jwt).send();
        assertSuccess("test-app", response);
    }

    @Test
    public void testClientIdAllowedAsAudience() {
        String jwt = getIdentityProvider().encodeToken(createAuthorizationGrantToken("basic-user-id", "test-client", IDP_ISSUER));
        AccessTokenResponse response = oAuthClient.jwtAuthorizationGrantRequest(jwt).send();
        assertFailure("Invalid token audience", response, events.poll());

        realm.updateIdentityProvider(IDP_ALIAS, rep -> {
            rep.getConfig().put(OIDCIdentityProviderConfig.ALLOW_CLIENT_ID_AS_AUDIENCE, Boolean.TRUE.toString());
        });

        jwt = getIdentityProvider().encodeToken(createAuthorizationGrantToken("basic-user-id", "test-client", IDP_ISSUER));
        response = oAuthClient.jwtAuthorizationGrantRequest(jwt).send();
        assertSuccess("test-app", response);

        jwt = getIdentityProvider().encodeToken(createDefaultAuthorizationGrantToken());
        response = oAuthClient.jwtAuthorizationGrantRequest(jwt).send();
        assertFailure("Invalid token audience", response, events.poll());
    }

    @Test
    public void testCustomAudiencesWithClientId() {
        // set attribute for custom audiences
        ClientResource clientResource = AdminApiUtil.findClientByClientId(realm.admin(), "test-app");
        ManagedClient client = new ManagedClient(clientResource.toRepresentation(), clientResource);
        client.updateWithCleanup(c -> c.attribute(OIDCConfigAttributes.JWT_AUTHORIZATION_GRANT_AUDIENCE,
                String.format("[{\"key\":\"%s\",\"value\":\"allowed-aud1\"},{\"key\":\"%s\",\"value\":\"allowed-aud2\"}]", IDP_ALIAS, IDP_ALIAS)));

        // update to use client-id
        realm.updateIdentityProvider(IDP_ALIAS, rep -> {
            rep.getConfig().put(OIDCIdentityProviderConfig.ALLOW_CLIENT_ID_AS_AUDIENCE, Boolean.TRUE.toString());
        });

        // test normal client-id is not working anymore
        String jwt = getIdentityProvider().encodeToken(createAuthorizationGrantToken("basic-user-id", "test-client", IDP_ISSUER));
        AccessTokenResponse response = oAuthClient.jwtAuthorizationGrantRequest(jwt).send();
        assertFailure("Invalid token audience", response, events.poll());

        // test allowed-aud1 is valid
        jwt = getIdentityProvider().encodeToken(createAuthorizationGrantToken("basic-user-id", "allowed-aud1", IDP_ISSUER));
        response = oAuthClient.jwtAuthorizationGrantRequest(jwt).send();
        assertSuccess("test-app", response);

        // test allowed-aud2 is valid
        jwt = identityProvider.encodeToken(createAuthorizationGrantToken("basic-user-id", "allowed-aud2", IDP_ISSUER));
        response = oAuthClient.jwtAuthorizationGrantRequest(jwt).send();
        assertSuccess("test-app", response);

        // test any other audience is wrong
        jwt = identityProvider.encodeToken(createAuthorizationGrantToken("basic-user-id", "other-aud", IDP_ISSUER));
        response = oAuthClient.jwtAuthorizationGrantRequest(jwt).send();
        assertFailure("Invalid token audience", response, events.poll());

        // test issuer audience is wrong
        jwt = getIdentityProvider().encodeToken(createDefaultAuthorizationGrantToken());
        response = oAuthClient.jwtAuthorizationGrantRequest(jwt).send();
        assertFailure("Invalid token audience", response, events.poll());

        // test two audiences are always wrong
        JsonWebToken jwtToken = createAuthorizationGrantToken("basic-user-id", "test-client", IDP_ISSUER);
        jwtToken.addAudience("allowed-aud2");
        jwt = getIdentityProvider().encodeToken(jwtToken);
        response = oAuthClient.jwtAuthorizationGrantRequest(jwt).send();
        assertFailure("Multiple audiences not allowed", response, events.poll());
    }

    @Test
    public void testFilteredByClaims() {
        realm.updateIdentityProvider(IDP_ALIAS, rep -> {
            rep.getConfig().put(IdentityProviderModel.FILTERED_BY_CLAIMS, Boolean.TRUE.toString());
            rep.getConfig().put(IdentityProviderModel.CLAIM_FILTER_NAME, "hd");
            rep.getConfig().put(IdentityProviderModel.CLAIM_FILTER_VALUE, "allowed.example");
        });

        // the claim value excluded by the filter is rejected
        JsonWebToken token = createDefaultAuthorizationGrantToken();
        token.setOtherClaims("hd", "other.example");
        String jwt = getIdentityProvider().encodeToken(token);
        AccessTokenResponse response = oAuthClient.jwtAuthorizationGrantRequest(jwt).send();
        assertFailure("Unmatched claim value for hd.", response, events.poll());

        // the assertion without the filtered claim is rejected
        jwt = getIdentityProvider().encodeToken(createDefaultAuthorizationGrantToken());
        response = oAuthClient.jwtAuthorizationGrantRequest(jwt).send();
        assertFailure("Claim hd not found", response, events.poll());

        // the claim value allowed by the filter is accepted
        token = createDefaultAuthorizationGrantToken();
        token.setOtherClaims("hd", "allowed.example");
        jwt = getIdentityProvider().encodeToken(token);
        response = oAuthClient.jwtAuthorizationGrantRequest(jwt).send();
        assertSuccess("test-app", response);
    }

    @Test
    public void testManagedMemberLinkEligibility() {
        OrganizationRepresentation representation = new OrganizationRepresentation();
        representation.setName("grant-organization");
        representation.setAlias("grant-organization");
        String organizationId;
        try (Response response = realm.admin().organizations().create(representation)) {
            assertEquals(Response.Status.CREATED.getStatusCode(), response.getStatus());
            organizationId = ApiUtil.getCreatedId(response);
        }
        OrganizationResource organization = realm.admin().organizations().get(organizationId);
        AtomicBoolean managed = new AtomicBoolean();
        realm.cleanup().add(r -> {
            if (managed.get()) {
                try (Response response = r.organizations().get(organizationId).members().member(user.getId()).updateMembershipType(MembershipType.UNMANAGED)) {
                    assertEquals(Response.Status.NO_CONTENT.getStatusCode(), response.getStatus());
                }
                managed.set(false);
            }
        });
        realm.cleanup().add(r -> {
            if (managed.get()) {
                throw new IllegalStateException("Cannot delete the organization while the test user is managed");
            }

            try (Response response = r.organizations().get(organizationId).delete()) {
                assertEquals(Response.Status.NO_CONTENT.getStatusCode(), response.getStatus());
            }
        });

        String secondIdpAlias = "other-authorization-grant-idp";
        IdentityProviderRepresentation secondIdp = realm.admin().identityProviders().get(IDP_ALIAS).toRepresentation();
        secondIdp.setInternalId(null);
        secondIdp.setAlias(secondIdpAlias);
        secondIdp.getConfig().put(IdentityProviderModel.ISSUER, "https://other-authorization-grant-issuer");
        try (Response response = realm.admin().identityProviders().create(secondIdp)) {
            assertEquals(Response.Status.CREATED.getStatusCode(), response.getStatus());
        }
        AtomicBoolean secondLinkExists = new AtomicBoolean();
        realm.cleanup().add(r -> {
            if (secondLinkExists.get()) {
                r.users().get(user.getId()).removeFederatedIdentity(secondIdpAlias);
            }
        });
        realm.cleanup().add(r -> r.identityProviders().get(secondIdpAlias).remove());

        FederatedIdentityRepresentation secondLink = new FederatedIdentityRepresentation();
        secondLink.setUserId("other-user-id");
        secondLink.setUserName("basic-user");
        try (Response response = realm.admin().users().get(user.getId()).addFederatedIdentity(secondIdpAlias, secondLink)) {
            assertEquals(Response.Status.NO_CONTENT.getStatusCode(), response.getStatus());
        }
        secondLinkExists.set(true);

        try (Response response = organization.members().addMember(user.getId())) {
            assertEquals(Response.Status.CREATED.getStatusCode(), response.getStatus());
        }
        try (Response response = organization.members().member(user.getId()).updateMembershipType(MembershipType.MANAGED)) {
            assertEquals(Response.Status.NO_CONTENT.getStatusCode(), response.getStatus());
        }
        managed.set(true);

        assertIneligibleManagedMemberGrant();

        try (Response response = organization.identityProviders().addIdentityProvider(IDP_ALIAS)) {
            assertEquals(Response.Status.NO_CONTENT.getStatusCode(), response.getStatus());
        }
        assertIneligibleManagedMemberGrant();

        realm.admin().users().get(user.getId()).removeFederatedIdentity(secondIdpAlias);
        secondLinkExists.set(false);
        assertSuccess("test-app", sendDefaultGrant());

        try (Response response = organization.identityProviders().get(IDP_ALIAS).delete()) {
            assertEquals(Response.Status.NO_CONTENT.getStatusCode(), response.getStatus());
        }
        assertIneligibleManagedMemberGrant();

        try (Response response = organization.members().member(user.getId()).updateMembershipType(MembershipType.UNMANAGED)) {
            assertEquals(Response.Status.NO_CONTENT.getStatusCode(), response.getStatus());
        }
        managed.set(false);
        assertSuccess("test-app", sendDefaultGrant());
    }

    private void assertIneligibleManagedMemberGrant() {
        assertFailure("Identity Provider is not allowed for managed organization member", sendDefaultGrant(), events.poll())
                .userId(user.getId())
                .details(Details.IDENTITY_PROVIDER, IDP_ALIAS)
                .details(Details.IDENTITY_PROVIDER_USER_ID, "basic-user-id");
    }

    private AccessTokenResponse sendDefaultGrant() {
        String jwt = getIdentityProvider().encodeToken(createDefaultAuthorizationGrantToken());
        return oAuthClient.jwtAuthorizationGrantRequest(jwt).send();
    }

    public static class JWTAuthorizationGrantRealmConfig extends AbstractJWTAuthorizationGrantTest.JWTAuthorizationGrantRealmConfig {

        @Override
        public RealmBuilder configure(RealmBuilder realm) {
            super.configure(realm);
            realm.organizationsEnabled(true);
            realm.identityProviders(
                    IdentityProviderBuilder.create()
                            .providerId(OIDCIdentityProviderFactory.PROVIDER_ID)
                            .alias(IDP_ALIAS)
                            .attribute("clientId", "test-client")
                            .attribute(IdentityProviderModel.ISSUER, IDP_ISSUER)
                            .attribute(OIDCIdentityProviderConfig.VALIDATE_SIGNATURE, Boolean.TRUE.toString())
                            .attribute(OIDCIdentityProviderConfig.JWKS_URL, "http://127.0.0.1:8500/idp/jwks")
                            .attribute(OIDCIdentityProviderConfig.USE_JWKS_URL, Boolean.TRUE.toString())
                            .attribute(OIDCIdentityProviderConfig.JWT_AUTHORIZATION_GRANT_ENABLED, Boolean.TRUE.toString())
                            .build());
            return realm;
        }
    }
}
