/*
 * Copyright 2025 Red Hat, Inc. and/or its affiliates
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
 *
 */

package org.keycloak.tests.oid4vc;

import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.core.Response;

import org.keycloak.admin.client.resource.ClientScopeResource;
import org.keycloak.admin.client.resource.ClientScopesResource;
import org.keycloak.admin.client.resource.RealmResource;
import org.keycloak.admin.client.resource.RealmsResource;
import org.keycloak.models.ClientScopeModel;
import org.keycloak.models.RealmModel;
import org.keycloak.models.oid4vci.CredentialScopeModel;
import org.keycloak.protocol.oid4vc.model.CredentialScopeRepresentation;
import org.keycloak.protocol.oid4vc.model.DisplayObject;
import org.keycloak.protocol.oid4vc.model.ProofType;
import org.keycloak.protocol.oidc.OIDCLoginProtocol;
import org.keycloak.representations.idm.ClientScopeRepresentation;
import org.keycloak.representations.idm.RealmRepresentation;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.util.ApiUtil;
import org.keycloak.tests.suites.DatabaseTest;
import org.keycloak.util.JsonSerialization;

import com.fasterxml.jackson.core.type.TypeReference;
import org.junit.Assert;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.keycloak.OID4VCConstants.CRYPTOGRAPHIC_BINDING_METHOD_COSE_KEY;
import static org.keycloak.OID4VCConstants.CRYPTOGRAPHIC_BINDING_METHOD_JWK;
import static org.keycloak.OID4VCConstants.FORMAT_SD_JWT_VC;
import static org.keycloak.VCFormat.JWT_VC;
import static org.keycloak.VCFormat.SD_JWT_VC;
import static org.keycloak.constants.OID4VCIConstants.OID4VC_PROTOCOL;
import static org.keycloak.models.ClientScopeModel.CONSENT_SCREEN_TEXT;
import static org.keycloak.models.ClientScopeModel.DISPLAY_ON_CONSENT_SCREEN;
import static org.keycloak.models.ClientScopeModel.INCLUDE_IN_TOKEN_SCOPE;
import static org.keycloak.models.oid4vci.CredentialScopeModel.CRYPTOGRAPHIC_BINDING_METHODS_DEFAULT;
import static org.keycloak.models.oid4vci.CredentialScopeModel.VCT;
import static org.keycloak.models.oid4vci.CredentialScopeModel.VC_BINDING_REQUIRED;
import static org.keycloak.models.oid4vci.CredentialScopeModel.VC_BINDING_REQUIRED_PROOF_TYPES;
import static org.keycloak.models.oid4vci.CredentialScopeModel.VC_BUILD_CONFIG_HASH_ALGORITHM;
import static org.keycloak.models.oid4vci.CredentialScopeModel.VC_BUILD_CONFIG_HASH_ALGORITHM_DEFAULT;
import static org.keycloak.models.oid4vci.CredentialScopeModel.VC_BUILD_CONFIG_SD_JWT_VISIBLE_CLAIMS;
import static org.keycloak.models.oid4vci.CredentialScopeModel.VC_BUILD_CONFIG_SD_JWT_VISIBLE_CLAIMS_DEFAULT;
import static org.keycloak.models.oid4vci.CredentialScopeModel.VC_BUILD_CONFIG_TOKEN_JWS_TYPE;
import static org.keycloak.models.oid4vci.CredentialScopeModel.VC_BUILD_CONFIG_TOKEN_JWS_TYPE_DEFAULT_JWT_VC;
import static org.keycloak.models.oid4vci.CredentialScopeModel.VC_BUILD_CONFIG_TOKEN_JWS_TYPE_DEFAULT_SD_JWT_VC;
import static org.keycloak.models.oid4vci.CredentialScopeModel.VC_CONFIGURATION_ID;
import static org.keycloak.models.oid4vci.CredentialScopeModel.VC_CONTEXTS;
import static org.keycloak.models.oid4vci.CredentialScopeModel.VC_CRYPTOGRAPHIC_BINDING_METHODS;
import static org.keycloak.models.oid4vci.CredentialScopeModel.VC_DISPLAY;
import static org.keycloak.models.oid4vci.CredentialScopeModel.VC_EXPIRY_IN_SECONDS;
import static org.keycloak.models.oid4vci.CredentialScopeModel.VC_EXPIRY_IN_SECONDS_DEFAULT;
import static org.keycloak.models.oid4vci.CredentialScopeModel.VC_FORMAT;
import static org.keycloak.models.oid4vci.CredentialScopeModel.VC_FORMAT_DEFAULT;
import static org.keycloak.models.oid4vci.CredentialScopeModel.VC_INCLUDE_IN_METADATA;
import static org.keycloak.models.oid4vci.CredentialScopeModel.VC_ISSUER_DID;
import static org.keycloak.models.oid4vci.CredentialScopeModel.VC_SD_JWT_NUMBER_OF_DECOYS;
import static org.keycloak.models.oid4vci.CredentialScopeModel.VC_SD_JWT_NUMBER_OF_DECOYS_DEFAULT;
import static org.keycloak.models.oid4vci.CredentialScopeModel.VC_SUPPORTED_TYPES;
import static org.keycloak.protocol.oid4vc.OID4VCLoginProtocolFactory.NATURAL_PERSON_SCOPE_CONSENT_TEXT;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author Pascal Knüppel
 */
@KeycloakIntegrationTest(config = OID4VCIssuerTestBase.VCTestServerConfig.class)
public class OID4VCClientScopeTest extends OID4VCIssuerTestBase {

    @DisplayName("Verify default values are correctly set")
    @Test
    public void testCredentialScopeDefaultAttributes() {

        ClientScopeRepresentation clientScope = new ClientScopeRepresentation();
        clientScope.setName("test-client-scope");
        clientScope.setDescription("test-client-scope-description");
        clientScope.setProtocol(OID4VC_PROTOCOL);
        clientScope.setAttributes(Map.of(
                "test-attribute", "test-value",
                VC_CONFIGURATION_ID, "   "));

        String clientScopeId = null;
        ClientScopesResource clientScopes = testRealm.admin().clientScopes();
        try {
            clientScopeId = assertClientScopeCreateSuccess(clientScope);

            clientScope = clientScopes.get(clientScopeId).toRepresentation();
            assertNotNull(clientScope);

            Map<String, String> attrs = new HashMap<>(clientScope.getAttributes());
            assertEquals("test-value", attrs.remove("test-attribute"));
            assertEquals("true", attrs.remove(INCLUDE_IN_TOKEN_SCOPE));

            assertEquals(VC_BUILD_CONFIG_SD_JWT_VISIBLE_CLAIMS_DEFAULT, attrs.remove(VC_BUILD_CONFIG_SD_JWT_VISIBLE_CLAIMS));
            assertEquals(String.valueOf(VC_SD_JWT_NUMBER_OF_DECOYS_DEFAULT), attrs.remove(VC_SD_JWT_NUMBER_OF_DECOYS));
            assertEquals(VC_FORMAT_DEFAULT, attrs.remove(VC_FORMAT));
            assertEquals(VC_BUILD_CONFIG_HASH_ALGORITHM_DEFAULT, attrs.remove(VC_BUILD_CONFIG_HASH_ALGORITHM));
            assertEquals(VC_BUILD_CONFIG_TOKEN_JWS_TYPE_DEFAULT_SD_JWT_VC, attrs.remove(VC_BUILD_CONFIG_TOKEN_JWS_TYPE));
            assertEquals(String.valueOf(VC_EXPIRY_IN_SECONDS_DEFAULT), attrs.remove(VC_EXPIRY_IN_SECONDS));
            assertEquals(CRYPTOGRAPHIC_BINDING_METHODS_DEFAULT, attrs.remove(VC_CRYPTOGRAPHIC_BINDING_METHODS));
            assertEquals(clientScope.getName(), attrs.remove(VC_CONFIGURATION_ID));
            assertEquals(clientScope.getName(), attrs.remove(VC_SUPPORTED_TYPES));
            assertEquals(clientScope.getName(), attrs.remove(VC_CONTEXTS));
            assertEquals(clientScope.getName(), attrs.remove(VCT));
            assertEquals("true", attrs.remove(VC_INCLUDE_IN_METADATA));

            assertEquals(Set.of(), attrs.keySet(), "Untested attributes");

            // Note: ISSUER_DID is intentionally not set by default, as there's no sensible default
            // The implementation leaves it undefined so the realm's URL will be used as the Issuer's ID

        } finally {
            assertNotNull(clientScopeId);
            clientScopes.get(clientScopeId).remove();
        }
    }

    @Test
    public void testCredentialConfigurationIdDoesNotFallbackToScopeName() {
        runOnServer.run(session -> {
            RealmModel realm = session.realms().getRealmByName(VCTestRealmConfig.TEST_REALM_NAME);
            ClientScopeModel clientScope = realm.addClientScope("issue-51185-no-fallback");
            clientScope.setProtocol(OID4VC_PROTOCOL);
            try {
                assertNull(new CredentialScopeModel(clientScope).getCredentialConfigurationId());
            } finally {
                realm.removeClientScope(clientScope.getId());
            }
        });
    }

    @Test
    public void testCredentialConfigurationIdMustBeUnique() {
        ClientScopesResource clientScopes = testRealm.admin().clientScopes();
        String firstScopeId = createCredentialScope(clientScopes, "issue-51185-first", "issue-51185-shared-id");
        String secondScopeId = null;

        try {
            CredentialScopeRepresentation explicitDuplicate = new CredentialScopeRepresentation("issue-51185-explicit-duplicate");
            explicitDuplicate.setCredentialConfigurationId("issue-51185-shared-id");
            try (Response response = clientScopes.create(explicitDuplicate)) {
                assertEquals(Response.Status.CONFLICT.getStatusCode(), response.getStatus());
                assertTrue(response.readEntity(String.class).contains("issue-51185-shared-id"));
            }

            CredentialScopeRepresentation implicitDuplicate = new CredentialScopeRepresentation("issue-51185-shared-id");
            implicitDuplicate.setCredentialConfigurationId(null);
            try (Response response = clientScopes.create(implicitDuplicate)) {
                assertEquals(Response.Status.CONFLICT.getStatusCode(), response.getStatus());
            }

            secondScopeId = createCredentialScope(clientScopes, "issue-51185-second", "issue-51185-second-id");
            ClientScopeResource secondScope = clientScopes.get(secondScopeId);
            CredentialScopeRepresentation duplicateUpdate = new CredentialScopeRepresentation(secondScope.toRepresentation());
            duplicateUpdate.setCredentialConfigurationId("issue-51185-shared-id");
            duplicateUpdate.setProtocol(null);

            WebApplicationException exception = assertThrows(WebApplicationException.class,
                    () -> secondScope.update(duplicateUpdate));
            assertEquals(Response.Status.CONFLICT.getStatusCode(), exception.getResponse().getStatus());

            CredentialScopeRepresentation update = new CredentialScopeRepresentation(secondScope.toRepresentation());
            update.setId(null);
            update.setDescription("self update without representation ID");
            secondScope.update(update);
            assertEquals("issue-51185-second-id",
                    secondScope.toRepresentation().getAttributes().get(VC_CONFIGURATION_ID));
        } finally {
            if (secondScopeId != null) {
                clientScopes.get(secondScopeId).remove();
            }
            clientScopes.get(firstScopeId).remove();
        }
    }

    @Test
    public void testUpdatingProtocolToOID4VCAppliesOID4VCDefaults() {
        ClientScopesResource clientScopes = testRealm.admin().clientScopes();
        ClientScopeRepresentation scope = new ClientScopeRepresentation();
        scope.setName("issue-51185-protocol-update");
        scope.setProtocol(OIDCLoginProtocol.LOGIN_PROTOCOL);

        String scopeId = null;
        try {
            scopeId = assertClientScopeCreateSuccess(scope);
            ClientScopeResource scopeResource = clientScopes.get(scopeId);
            ClientScopeRepresentation update = scopeResource.toRepresentation();
            update.setProtocol(OID4VC_PROTOCOL);
            scopeResource.update(update);

            ClientScopeRepresentation updatedScope = scopeResource.toRepresentation();
            assertEquals(OID4VC_PROTOCOL, updatedScope.getProtocol());
            assertEquals(updatedScope.getName(), updatedScope.getAttributes().get(VC_CONFIGURATION_ID));
        } finally {
            if (scopeId != null) {
                clientScopes.get(scopeId).remove();
            }
        }
    }

    /**
     * Issue #52421 - Case 1: binding_required=true but binding methods is null/blank should be rejected.
     */
    @Test
    public void testBindingRequiredWithNullBindingMethodsRejected() {
        CredentialScopeRepresentation scope = new CredentialScopeRepresentation("issue-52421-null-binding-methods");
        scope.setBindingRequired(true);
        // leave vc.cryptographic_binding_methods_supported absent (null)
        // leave vc.binding_required_proof_types absent (null)

        String error = assertClientScopeCreateFailure(scope);
        assertTrue(error.contains(VC_CRYPTOGRAPHIC_BINDING_METHODS));
    }

    /**
     * Issue #52421 - Case 2: binding_required=true but binding methods contains only invalid values should be rejected.
     */
    @Test
    public void testBindingRequiredWithInvalidBindingMethodsRejected() {
        CredentialScopeRepresentation scope = new CredentialScopeRepresentation("issue-52421-invalid-binding-methods");
        scope.setBindingRequired(true);
        scope.setCryptographicBindingMethods("incorrect-value");
        // leave vc.binding_required_proof_types absent so we catch the binding method error first

        String error = assertClientScopeCreateFailure(scope);
        assertTrue(error.contains(VC_CRYPTOGRAPHIC_BINDING_METHODS));
    }

    /**
     * Issue #52421 - Case 3: binding_required=true, invalid binding method for the proof type
     */
    @Test
    public void testBindingRequiredWithValidProofTypeButInvalidBindingMethodRejected() {
        CredentialScopeRepresentation scope = new CredentialScopeRepresentation("issue-52421-null-proof-types");
        scope.setFormat(FORMAT_SD_JWT_VC);
        scope.setBindingRequired(true);
        scope.setCryptographicBindingMethods(CRYPTOGRAPHIC_BINDING_METHOD_COSE_KEY); // This binding method is supported just for the "mdoc" format, but not for "sd-jwt"
        scope.setRequiredProofTypes(ProofType.JWT);

        String error = assertClientScopeCreateFailure(scope);
        assertTrue(error.contains(VC_CRYPTOGRAPHIC_BINDING_METHODS));
    }

    /**
     * Issue #52421 - Case 4: binding_required=true, valid binding method, but proof types contains invalid values should be rejected.
     */
    @Test
    public void testBindingRequiredWithInvalidProofTypesRejected() {
        CredentialScopeRepresentation scope = new CredentialScopeRepresentation("issue-52421-invalid-proof-types");
        scope.setBindingRequired(true);
        scope.setCryptographicBindingMethods(CRYPTOGRAPHIC_BINDING_METHOD_JWK);
        scope.setRequiredProofTypes("jwt,incorrect-value");

        String error = assertClientScopeCreateFailure(scope);
        assertTrue(error.contains(VC_BINDING_REQUIRED_PROOF_TYPES));
    }

    /**
     * Issue #52421 - Valid case: binding_required=true with valid binding methods and proof types should succeed.
     */
    @Test
    public void testBindingRequiredWithValidConfigAccepted() {
        CredentialScopeRepresentation scope = new CredentialScopeRepresentation("issue-52421-valid-binding");
        scope.setBindingRequired(true);
        scope.setCryptographicBindingMethods(CRYPTOGRAPHIC_BINDING_METHOD_JWK);
        scope.setRequiredProofTypes(ProofType.JWT);

        ClientScopesResource clientScopes = testRealm.admin().clientScopes();
        String scopeId = null;
        try {
            scopeId = assertClientScopeCreateSuccess(scope);
        } finally {
            if (scopeId != null) {
                clientScopes.get(scopeId).remove();
            }
        }
    }

    /**
     * Issue #52421 - binding_required=false , but cryptographic-binding-methods and proofTypes provided. Should be still rejected
     */
    @Test
    public void testBindingNotRequiredInvalidBindingMethodsAndProofType() {
        CredentialScopeRepresentation scope = new CredentialScopeRepresentation("issue-52421-no-binding");
        scope.setBindingRequired(false);
        scope.setCryptographicBindingMethods("incorrect-value");
        scope.setRequiredProofTypes("incorrect-value");

        String error = assertClientScopeCreateFailure(scope);
        assertTrue(error.contains(VC_CRYPTOGRAPHIC_BINDING_METHODS));
    }

    @Test
    public void testIncludeInTokenScopeMustBeEnabled() {
        ClientScopesResource clientScopes = testRealm.admin().clientScopes();

        CredentialScopeRepresentation scope = new CredentialScopeRepresentation("scope-with-disabled-iits");
        scope.setIncludeInTokenScope(false);
        String error = assertClientScopeCreateFailure(scope);
        assertTrue(error.contains("include in token scope"));

        // Successful create of client-scope with attribute filled
        scope = new CredentialScopeRepresentation("scope-with-enabled-iits");
        scope.setIncludeInTokenScope(true);
        String scopeId = null;
        try {
            scopeId = assertClientScopeCreateSuccess(scope);
            assertIncludeInTokenScopeEnabled(scopeId);
        } finally {
            if (scopeId != null) {
                clientScopes.get(scopeId).remove();
            }
        }

        // Successful create of client-scope with attribute filled. Should fallback to default value
        scopeId = null;
        scope = new CredentialScopeRepresentation("scope-with-unset-iits");
        scope.getAttributes().remove(INCLUDE_IN_TOKEN_SCOPE);
        try {
            scopeId = assertClientScopeCreateSuccess(scope);
            CredentialScopeRepresentation foundScope = assertIncludeInTokenScopeEnabled(scopeId);

            // Successful update without attribute filled. Should still have original value
            foundScope.getAttributes().remove(INCLUDE_IN_TOKEN_SCOPE);
            clientScopes.get(scopeId).update(foundScope);
            foundScope = assertIncludeInTokenScopeEnabled(scopeId);

            // Failed to update to false. Should still have original value
            foundScope.setIncludeInTokenScope(false);
            try {
                clientScopes.get(scopeId).update(foundScope);
                Assert.fail("Not expected to update client scope");
            } catch (BadRequestException bre) {
                // expected
            }
            assertIncludeInTokenScopeEnabled(scopeId);
        } finally {
            if (scopeId != null) {
                clientScopes.get(scopeId).remove();
            }
        }
    }

    private CredentialScopeRepresentation assertIncludeInTokenScopeEnabled(String scopeId) {
        ClientScopeRepresentation clientScopeRep = testRealm.admin().clientScopes().get(scopeId).toRepresentation();
        CredentialScopeRepresentation asCredScope = new CredentialScopeRepresentation(clientScopeRep);
        assertTrue(asCredScope.isIncludeInTokenScope());
        return asCredScope;
    }

    @Test
    public void testCredentialFormatWithoutBuilderRejected() {
        CredentialScopeRepresentation scope = new CredentialScopeRepresentation("issue-52515-unsupported-format");
        scope.setFormat("unsupported-format");

        String error = assertClientScopeCreateFailure(scope);
        assertTrue(error.contains("No credential builder found"), error);
        assertTrue(error.contains("unsupported-format"), error);
    }

    private String createCredentialScope(ClientScopesResource clientScopes, String name,
                                         String credentialConfigurationId) {
        CredentialScopeRepresentation scope = new CredentialScopeRepresentation(name);
        scope.setCredentialConfigurationId(credentialConfigurationId);
        try (Response response = clientScopes.create(scope)) {
            assertEquals(Response.Status.CREATED.getStatusCode(), response.getStatus());
            return ApiUtil.getCreatedId(response);
        }
    }

    /**
     * Assert creation of client scopes
     *
     * @return ID of newly created client scope
     */
    private String assertClientScopeCreateSuccess(ClientScopeRepresentation scope) {
        ClientScopesResource clientScopes = testRealm.admin().clientScopes();
        try (Response response = clientScopes.create(scope)) {
            assertEquals(Response.Status.CREATED.getStatusCode(), response.getStatus());
            return ApiUtil.getCreatedId(response);
        }
    }

    // Assert that creation of clientScope fails. Return the error message returned by the server
    private String assertClientScopeCreateFailure(CredentialScopeRepresentation scope) {
        ClientScopesResource clientScopes = testRealm.admin().clientScopes();
        try (Response response = clientScopes.create(scope)) {
            assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), response.getStatus(),
                    "Should reject invalid OID4VC client scope configuration");
            return response.readEntity(String.class);
        }
    }

    @DisplayName("Verify CRUD of clientScope when OID4VCI is disabled for the realm")
    @Test
    public void testCreateCredentialScopeForDisabledRealm() {
        RealmRepresentation realm = testRealm.admin().toRepresentation();
        ClientScopesResource clientScopes = testRealm.admin().clientScopes();
        try {
            // Create clientScope1 successfully
            ClientScopeRepresentation clientScopeRep = new ClientScopeRepresentation();
            clientScopeRep.setName("test-client-scope1");
            clientScopeRep.setDescription("test-client-scope-description");
            clientScopeRep.setProtocol(OID4VC_PROTOCOL);
            clientScopeRep.setAttributes(Map.of("test-attribute", "test-value"));

            String clientScopeId = assertClientScopeCreateSuccess(clientScopeRep);

            // Disable OID4VCI for the realm
            realm.setVerifiableCredentialsEnabled(false);
            testRealm.admin().update(realm);

            // Test not possible to update existing oid4vci client-scope
            ClientScopeResource clientScopeRes = clientScopes.get(clientScopeId);
            clientScopeRep = clientScopeRes.toRepresentation();
            clientScopeRep.setDescription("Foo");
            try {
                clientScopeRes.update(clientScopeRep);
                Assert.fail("Not expected to update client scope");
            } catch (BadRequestException bre) {
                // expected
            }

            // Still possible to delete oid4vci clientScope
            clientScopeRes.remove();

            // Not possible to create new oid4vci clientScope
            clientScopeRep = new ClientScopeRepresentation();
            clientScopeRep.setName("test-client-scope2");
            clientScopeRep.setDescription("test-client-scope-description");
            clientScopeRep.setProtocol(OID4VC_PROTOCOL);
            clientScopeRep.setAttributes(Map.of("test-attribute", "test-value"));
            try (Response response = clientScopes.create(clientScopeRep)) {
                assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), response.getStatus());
            }
        } finally {
            // Revert
            realm.setVerifiableCredentialsEnabled(true);
            testRealm.admin().update(realm);
        }
    }

    @Test
    public void testCreateRealmWithDefaultClientScopes() throws IOException {
        RealmsResource realms = keycloak.realms();
        String realmName = "aux-oid4vci-realm";
        try {
            RealmRepresentation realmRep = new RealmRepresentation();
            realmRep.setRealm(realmName);
            realmRep.setVerifiableCredentialsEnabled(true);
            realms.create(realmRep);

            RealmResource realm = realms.realm(realmName);
            realmRep = realm.toRepresentation();
            assertTrue(realmRep.isVerifiableCredentialsEnabled());

            List<CredentialScopeRepresentation> clientScopes = realm.clientScopes().findAll().stream()
                    .filter(cs -> OID4VC_PROTOCOL.equals(cs.getProtocol()))
                    .map(CredentialScopeRepresentation::new)
                    .toList();

            // expected: natural_person_jwt, natural_person_sd
            assertEquals(2, clientScopes.size());

            for (CredentialScopeRepresentation cs : clientScopes) {
                Map<String, String> attrs = new HashMap<>(cs.getAttributes());
                assertEquals("true", attrs.remove(INCLUDE_IN_TOKEN_SCOPE));
                assertEquals("true", attrs.remove(VC_INCLUDE_IN_METADATA));
                assertEquals("true", attrs.remove(VC_BINDING_REQUIRED));

                assertEquals(VC_BUILD_CONFIG_HASH_ALGORITHM_DEFAULT, attrs.remove(VC_BUILD_CONFIG_HASH_ALGORITHM));
                assertEquals(String.valueOf(VC_EXPIRY_IN_SECONDS_DEFAULT), attrs.remove(VC_EXPIRY_IN_SECONDS));
                assertEquals(CRYPTOGRAPHIC_BINDING_METHODS_DEFAULT, attrs.remove(VC_CRYPTOGRAPHIC_BINDING_METHODS));
                assertEquals("attestation,jwt", attrs.remove(VC_BINDING_REQUIRED_PROOF_TYPES));
                assertEquals("oid4vc_natural_person", attrs.remove(VC_SUPPORTED_TYPES));
                assertEquals("oid4vc_natural_person", attrs.remove(VC_CONTEXTS));
                assertEquals("oid4vc_natural_person", attrs.remove(VCT));
                assertEquals("true", attrs.remove(DISPLAY_ON_CONSENT_SCREEN));
                assertEquals(NATURAL_PERSON_SCOPE_CONSENT_TEXT, attrs.remove(CONSENT_SCREEN_TEXT));
                assertDisplay(attrs.remove(VC_DISPLAY));

                switch (attrs.remove(VC_FORMAT)) {
                    case JWT_VC: {
                        assertEquals("oid4vc_natural_person_jwt", attrs.remove(VC_CONFIGURATION_ID));
                        assertEquals(VC_BUILD_CONFIG_TOKEN_JWS_TYPE_DEFAULT_JWT_VC, attrs.remove(VC_BUILD_CONFIG_TOKEN_JWS_TYPE));
                        break;
                    }
                    case SD_JWT_VC: {
                        assertEquals("oid4vc_natural_person_sd", attrs.remove(VC_CONFIGURATION_ID));
                        assertEquals(VC_BUILD_CONFIG_TOKEN_JWS_TYPE_DEFAULT_SD_JWT_VC, attrs.remove(VC_BUILD_CONFIG_TOKEN_JWS_TYPE));
                        assertEquals(VC_BUILD_CONFIG_SD_JWT_VISIBLE_CLAIMS_DEFAULT, attrs.remove(VC_BUILD_CONFIG_SD_JWT_VISIBLE_CLAIMS));
                        assertEquals(String.valueOf(VC_SD_JWT_NUMBER_OF_DECOYS_DEFAULT), attrs.remove(VC_SD_JWT_NUMBER_OF_DECOYS));
                        break;
                    }
                }

                assertEquals(Set.of(), attrs.keySet(), "Untested attributes");
            }
        } finally {
            realms.realm(realmName).remove();
        }
    }

    @Test
    public void testRealmImportAppliesCredentialScopeDefaults() {
        RealmsResource realms = keycloak.realms();
        String realmName = "issue-51185-import-defaults";
        String scopeName = "issue-51185-imported-scope";

        RealmRepresentation realmRep = new RealmRepresentation();
        realmRep.setRealm(realmName);
        realmRep.setEnabled(true);
        realmRep.setVerifiableCredentialsEnabled(true);

        ClientScopeRepresentation clientScope = new ClientScopeRepresentation();
        clientScope.setName(scopeName);
        clientScope.setProtocol(OID4VC_PROTOCOL);
        realmRep.setClientScopes(List.of(clientScope));

        try {
            realms.create(realmRep);

            ClientScopeRepresentation importedScope = realms.realm(realmName).clientScopes().findAll().stream()
                    .filter(scope -> scopeName.equals(scope.getName()))
                    .findFirst()
                    .orElseThrow();
            assertEquals(scopeName, importedScope.getAttributes().get(VC_CONFIGURATION_ID));
        } finally {
            realms.realm(realmName).remove();
        }
    }

    @Test
    public void testRealmImportRejectsDuplicateCredentialConfigurationIds() {
        RealmsResource realms = keycloak.realms();
        String realmName = "issue-51185-import-duplicate";
        String credentialConfigurationId = "issue-51185-imported-shared-id";

        RealmRepresentation realmRep = new RealmRepresentation();
        realmRep.setRealm(realmName);
        realmRep.setEnabled(true);
        realmRep.setVerifiableCredentialsEnabled(true);

        CredentialScopeRepresentation firstScope = new CredentialScopeRepresentation("issue-51185-imported-first");
        firstScope.setCredentialConfigurationId(credentialConfigurationId);
        CredentialScopeRepresentation secondScope = new CredentialScopeRepresentation("issue-51185-imported-second");
        secondScope.setCredentialConfigurationId(credentialConfigurationId);
        realmRep.setClientScopes(List.of(firstScope, secondScope));

        try {
            WebApplicationException exception = assertThrows(WebApplicationException.class, () -> realms.create(realmRep));
            assertEquals(Response.Status.CONFLICT.getStatusCode(), exception.getResponse().getStatus());
        } finally {
            if (realms.findAll().stream().anyMatch(realm -> realmName.equals(realm.getRealm()))) {
                realms.realm(realmName).remove();
            }
        }
    }

    /**
     * Test that optional OID4VCI attributes can be unset through the admin client-scope update path.
     */
    @Test
    public void testUnsetOptionalOid4vciAttributeOnUpdate() {
        ClientScopesResource clientScopes = testRealm.admin().clientScopes();
        String issuerDid = "did:example:123";
        CredentialScopeRepresentation scope = new CredentialScopeRepresentation("test-unset-issuer-did");
        scope.setIssuerDid(issuerDid);

        String scopeId = null;
        try {
            scopeId = assertClientScopeCreateSuccess(scope);
            ClientScopeResource scopeResource = clientScopes.get(scopeId);
            assertEquals(issuerDid, scopeResource.toRepresentation().getAttributes().get(VC_ISSUER_DID));

            CredentialScopeRepresentation update = new CredentialScopeRepresentation(scopeResource.toRepresentation());
            update.getAttributes().put(VC_ISSUER_DID, "");
            scopeResource.update(update);

            assertNull(scopeResource.toRepresentation().getAttributes().get(VC_ISSUER_DID));
        } finally {
            if (scopeId != null) {
                clientScopes.get(scopeId).remove();
            }
        }
    }

    /**
     * Test that creating a client scope with invalid refresh interval is rejected
     */
    @Test
    public void testRefreshIntervalCannotExceedLifetime() {
        // Given: a credential scope with refresh interval > lifetime
        CredentialScopeRepresentation scope = new CredentialScopeRepresentation("test-invalid-refresh");
        scope.setExpiryInSeconds(86400); // 1 day
        scope.setRefreshIntervalInSeconds(604800); // 7 days - INVALID!

        ClientScopesResource clientScopes = testRealm.admin().clientScopes();

        // When/Then: creating the scope should fail
        String error = assertClientScopeCreateFailure(scope);
        assertTrue(error.contains("refresh interval") && error.contains("exceed"),
                "Error message should explain the validation failure");
    }

    /**
     * Test that updating a client scope to have invalid refresh interval is rejected
     */
    @Test
    public void testUpdateToInvalidRefreshIntervalRejected() throws IOException {
        CredentialScopeRepresentation scope = new CredentialScopeRepresentation("test-update-invalid");
        scope.setExpiryInSeconds(31536000); // 365 days
        scope.setRefreshIntervalInSeconds(604800); // 7 days - valid

        ClientScopesResource clientScopes = testRealm.admin().clientScopes();
        Response response = clientScopes.create(scope);
        String scopeId = ApiUtil.getCreatedId(response);
        response.close();

        try {
            // When: updating to invalid values
            CredentialScopeRepresentation retrieved = new CredentialScopeRepresentation(
                    clientScopes.get(scopeId).toRepresentation()
            );
            retrieved.setExpiryInSeconds(86400); // 1 day
            retrieved.setRefreshIntervalInSeconds(604800); // 7 days - now invalid!

            // Then: update should fail with BadRequestException
            assertThrows(BadRequestException.class, () -> clientScopes.get(scopeId).update(retrieved));
        } finally {
            clientScopes.get(scopeId).remove();
        }
    }

    /**
     * Test that creating a client scope with refresh idle timeout greater than the credential lifetime is rejected
     */
    @Test
    public void testRefreshIdleTimeoutCannotExceedLifetime() {
        CredentialScopeRepresentation scope = new CredentialScopeRepresentation("test-invalid-idle-timeout");
        scope.setExpiryInSeconds(86400); // 1 day
        scope.setRefreshIntervalInSeconds(3600); // 1 hour - valid
        scope.setRefreshIdleTimeoutInSeconds(172800); // 2 days - INVALID!

        String error = assertClientScopeCreateFailure(scope);
        assertTrue(error.contains("refresh idle timeout") && error.contains("exceed"),
                "Error message should explain the validation failure");
    }

    /**
     * Test that creating a client scope with refresh idle timeout below the refresh interval is rejected,
     * because the wallet refreshes on the configured interval and would lose its refresh token before doing so
     */
    @Test
    public void testRefreshIdleTimeoutSmallerThanRefreshIntervalRejected() {
        CredentialScopeRepresentation scope = new CredentialScopeRepresentation("test-invalid-idle-vs-refresh");
        scope.setExpiryInSeconds(31536000); // 365 days
        scope.setRefreshIntervalInSeconds(604800); // 7 days
        scope.setRefreshIdleTimeoutInSeconds(86400); // 1 day - INVALID!

        String error = assertClientScopeCreateFailure(scope);
        assertTrue(error.contains("refresh idle timeout") && error.contains("refresh interval"),
                "Error message should explain the validation failure");
    }

    /**
     * Test that updating a client scope so that the refresh interval exceeds the refresh idle timeout is rejected
     */
    @Test
    public void testUpdateToInvalidRefreshIdleTimeoutRejected() {
        CredentialScopeRepresentation scope = new CredentialScopeRepresentation("test-update-invalid-idle");
        scope.setExpiryInSeconds(31536000); // 365 days
        scope.setRefreshIntervalInSeconds(604800); // 7 days
        scope.setRefreshIdleTimeoutInSeconds(2592000); // 30 days - valid

        ClientScopesResource clientScopes = testRealm.admin().clientScopes();
        Response response = clientScopes.create(scope);
        String scopeId = ApiUtil.getCreatedId(response);
        response.close();

        try {
            // When: raising the refresh interval above the idle timeout
            CredentialScopeRepresentation retrieved = new CredentialScopeRepresentation(
                    clientScopes.get(scopeId).toRepresentation()
            );
            retrieved.setRefreshIntervalInSeconds(5184000); // 60 days - now above the 30 day idle timeout!

            // Then: update should fail with BadRequestException
            assertThrows(BadRequestException.class, () -> clientScopes.get(scopeId).update(retrieved));
        } finally {
            clientScopes.get(scopeId).remove();
        }
    }

    /**
     * Regression test: a partial update that omits stored attributes must keep them instead of resetting them to
     * the protocol defaults, and it must be validated against the merged settings, so raising the refresh interval
     * above the stored idle timeout is rejected just like a full update.
     */
    @Test
    @DatabaseTest
    public void testPartialUpdateKeepsStoredOID4VCAttributes() {
        CredentialScopeRepresentation scope = new CredentialScopeRepresentation("test-partial-update-idle");
        scope.setExpiryInSeconds(63072000); // 2 years, not the default
        scope.setRefreshIntervalInSeconds(604800); // 7 days
        scope.setRefreshIdleTimeoutInSeconds(2592000); // 30 days - valid
        scope.setCredentialConfigurationId("test-partial-update-config"); // not the scope name

        ClientScopesResource clientScopes = testRealm.admin().clientScopes();
        Response response = clientScopes.create(scope);
        String scopeId = ApiUtil.getCreatedId(response);
        response.close();

        try {
            // When: a partial update submits ONLY the refresh interval, omitting the stored idle timeout
            ClientScopeRepresentation partial = new ClientScopeRepresentation();
            partial.setName("test-partial-update-idle");
            partial.setAttributes(Map.of(CredentialScopeModel.VC_REFRESH_INTERVAL_IN_SECONDS, "5184000")); // 60 days

            // Then: the merged state (60 day interval vs stored 30 day idle timeout) must be rejected
            assertThrows(BadRequestException.class, () -> clientScopes.get(scopeId).update(partial));

            // And: a partial update whose merged state stays valid must still succeed and persist
            partial.setAttributes(Map.of(CredentialScopeModel.VC_REFRESH_INTERVAL_IN_SECONDS, "1209600")); // 14 days
            clientScopes.get(scopeId).update(partial);

            ClientScopeRepresentation updated = clientScopes.get(scopeId).toRepresentation();
            assertEquals("1209600", updated.getAttributes().get(CredentialScopeModel.VC_REFRESH_INTERVAL_IN_SECONDS));
            assertEquals("2592000", updated.getAttributes().get(CredentialScopeModel.VC_REFRESH_IDLE_TIMEOUT_IN_SECONDS));
            assertEquals("63072000", updated.getAttributes().get(CredentialScopeModel.VC_EXPIRY_IN_SECONDS));
            assertEquals("test-partial-update-config", updated.getAttributes().get(CredentialScopeModel.VC_CONFIGURATION_ID));
        } finally {
            clientScopes.get(scopeId).remove();
        }
    }

    private void assertDisplay(String displayStr) throws IOException {
        DisplayObject expectedDisplay = new DisplayObject();
        expectedDisplay.setName("Natural person verifiable credential");
        expectedDisplay.setLocale(Locale.ENGLISH.toLanguageTag());

        List<DisplayObject> display = JsonSerialization.readValue(displayStr, new TypeReference<List<DisplayObject>>() {
        });
        assertEquals(display, List.of(expectedDisplay));
    }
}
