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
package org.keycloak.tests.oid4vc;

import java.util.List;
import java.util.Set;

import org.keycloak.VCFormat;
import org.keycloak.crypto.Algorithm;
import org.keycloak.crypto.KeyStatus;
import org.keycloak.crypto.KeyUse;
import org.keycloak.mdoc.MdocAlgorithm;
import org.keycloak.models.RealmModel;
import org.keycloak.models.oid4vci.CredentialScopeModel;
import org.keycloak.protocol.oid4vc.issuance.mappers.OID4VCMapper;
import org.keycloak.protocol.oid4vc.model.CredentialIssuer;
import org.keycloak.protocol.oid4vc.model.CredentialScopeRepresentation;
import org.keycloak.protocol.oid4vc.model.ProofType;
import org.keycloak.protocol.oid4vc.model.SupportedCredentialConfiguration;
import org.keycloak.protocol.oid4vc.model.SupportedProofTypeData;
import org.keycloak.representations.idm.ProtocolMapperRepresentation;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.keycloak.OID4VCConstants.CRYPTOGRAPHIC_BINDING_METHOD_COSE_KEY;
import static org.keycloak.protocol.oid4vc.OID4VCLoginProtocolFactory.NATURAL_PERSON_MDOC_NAMESPACE;
import static org.keycloak.tests.oid4vc.OID4VCIssuerWellKnownProviderTest.assertHasClaimPath;
import static org.keycloak.tests.oid4vc.OID4VCIssuerWellKnownProviderTest.getAllAsymmetricAlgorithms;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@KeycloakIntegrationTest(config = OID4VCMdocTestBase.VCTestServerWithMdocEnabled.class)
public class OID4VCMdocIssuerWellKnownProviderTest extends OID4VCMdocTestBase {

    private CredentialScopeRepresentation mdocScope;

    @BeforeEach
    void setUpMdocScope() {
        ensureEcSigningKeyProvider("mdoc-issuer-key", "P-256", "ES256", 200);
        mdocScope = createMdocCredentialScope("mdoc-feature-on-scope", "mdoc-feature-on-config");
    }

    @Test
    void testMdocCredentialConfigurationMetadata() {
        CredentialIssuer credentialIssuer = oauth.oid4vc().doIssuerMetadataRequest().getMetadata();
        SupportedCredentialConfiguration supportedConfig =
                credentialIssuer.getCredentialsSupported().get(mdocScope.getCredentialConfigurationId());

        assertNotNull(supportedConfig, "mso_mdoc configuration must be advertised when the mDoc feature is enabled");
        assertEquals(VCFormat.MSO_MDOC, supportedConfig.getFormat());
        assertEquals(mdocTypeCredentialDocType, supportedConfig.getDocType());
        assertEquals(List.of(CRYPTOGRAPHIC_BINDING_METHOD_COSE_KEY), supportedConfig.getCryptographicBindingMethodsSupported());
        assertEquals(List.of(-7), supportedConfig.getCredentialSigningAlgValuesSupported());
        assertNotNull(supportedConfig.getProofTypesSupported());

        SupportedProofTypeData jwtProofSupport =
                supportedConfig.getProofTypesSupported().getSupportedProofTypes().get(ProofType.JWT);
        assertNotNull(jwtProofSupport, "JWT proof support must be advertised for mDoc binding");
        assertEquals(Set.copyOf(getAllAsymmetricAlgorithms()), Set.copyOf(jwtProofSupport.getSigningAlgorithmsSupported()));

        assertHasClaimPath(supportedConfig, List.of("org.example.credential", "given_name"));
        assertHasClaimPath(supportedConfig, List.of("org.example.credential", "family_name"));
        assertHasClaimPath(supportedConfig, List.of("org.example.credential", "id"));
    }

    @Test
    void testNaturalPersonMdocScopeIsAutoCreated() {
        CredentialScopeRepresentation scope = requireExistingCredentialScope(mdocTypeNaturalPersonScopeName);
        assertEquals(VCFormat.MSO_MDOC, scope.getFormat());
        assertEquals(NATURAL_PERSON_MDOC_NAMESPACE, scope.getVct());
        assertFalse(scope.getProtocolMappers().isEmpty());
        scope.getProtocolMappers().forEach(mapper ->
                assertEquals(NATURAL_PERSON_MDOC_NAMESPACE, mapper.getConfig().get(OID4VCMapper.MDOC_NAMESPACE),
                        "mapper '" + mapper.getName() + "' must carry the example mDoc namespace"));

        CredentialIssuer credentialIssuer = oauth.oid4vc().doIssuerMetadataRequest().getMetadata();
        SupportedCredentialConfiguration supportedConfig =
                credentialIssuer.getCredentialsSupported().get(mdocTypeNaturalPersonScopeName);

        assertNotNull(supportedConfig, "the auto created natural person configuration must be advertised");
        assertEquals(VCFormat.MSO_MDOC, supportedConfig.getFormat());
        assertEquals(NATURAL_PERSON_MDOC_NAMESPACE, supportedConfig.getDocType());
        assertEquals(List.of(CRYPTOGRAPHIC_BINDING_METHOD_COSE_KEY), supportedConfig.getCryptographicBindingMethodsSupported());

        assertHasClaimPath(supportedConfig, List.of(NATURAL_PERSON_MDOC_NAMESPACE, "id"));
        assertHasClaimPath(supportedConfig, List.of(NATURAL_PERSON_MDOC_NAMESPACE, "email"));
        assertHasClaimPath(supportedConfig, List.of(NATURAL_PERSON_MDOC_NAMESPACE, "firstName"));
        assertHasClaimPath(supportedConfig, List.of(NATURAL_PERSON_MDOC_NAMESPACE, "familyName"));
    }

    @Test
    void testMdocCredentialConfigurationSupportsNestedClaimPaths() {
        ProtocolMapperRepresentation nestedAddressMapper =
                ProtocolMapperUtils.getUserAttributeMapper("address.street", "address_street_address", "org.example.credential");
        nestedAddressMapper.getConfig().put(CredentialScopeModel.VC_INCLUDE_IN_METADATA, "true");
        CredentialScopeRepresentation scope =
                createCustomMdocCredentialScope("mdoc-nested-claim-scope", "mdoc-nested-claim-config", List.of(nestedAddressMapper));

        CredentialIssuer credentialIssuer = oauth.oid4vc().doIssuerMetadataRequest().getMetadata();
        SupportedCredentialConfiguration supportedConfig =
                credentialIssuer.getCredentialsSupported().get(scope.getCredentialConfigurationId());

        assertHasClaimPath(supportedConfig, List.of("org.example.credential", "address", "street"));
    }

    @Test
    void testMdocCredentialConfigurationUsesScopeNameAsDoctypeFallback() {
        CredentialScopeRepresentation scope = createMdocCredentialScope("mdoc-doctype-fallback-scope", "mdoc-doctype-fallback-config");

        // An update that omits the VCT keeps the stored one, so clear the attribute on the stored scope to
        // represent a scope that has no document type configured.
        String scopeId = scope.getId();
        String realmName = testRealm.getName();
        runOnServer.run(session -> {
            RealmModel realm = session.realms().getRealmByName(realmName);
            session.getContext().setRealm(realm);
            realm.getClientScopeById(scopeId).removeAttribute(CredentialScopeModel.VCT);
        });

        CredentialIssuer credentialIssuer = oauth.oid4vc().doIssuerMetadataRequest().getMetadata();
        SupportedCredentialConfiguration supportedConfig =
                credentialIssuer.getCredentialsSupported().get(scope.getCredentialConfigurationId());

        assertNotNull(supportedConfig);
        assertEquals(scope.getName(), supportedConfig.getDocType());
    }

    @Test
    void testMdocCredentialConfigurationUsesConfiguredSigningAlgMetadata() {
        ensureEcSigningKeyProvider("mdoc-issuer-key-es384", "P-384", "ES384", 210);
        CredentialScopeRepresentation scope = createMdocCredentialScope("mdoc-es384-scope", "mdoc-es384-config");
        scope.setSigningAlg("ES384");
        updateCredentialScope(scope);

        CredentialIssuer credentialIssuer = oauth.oid4vc().doIssuerMetadataRequest().getMetadata();
        SupportedCredentialConfiguration supportedConfig =
                credentialIssuer.getCredentialsSupported().get(scope.getCredentialConfigurationId());

        assertEquals(List.of(MdocAlgorithm.ES384.getCoseAlgorithmIdentifier()),
                supportedConfig.getCredentialSigningAlgValuesSupported());
    }

    @Test
    void testMdocCredentialConfigurationUsesSupportedRealmSigningAlgsByDefault() {
        ensureEcSigningKeyProvider("mdoc-default-signing-key-es384", "P-384", "ES384", 210);
        boolean hasEs512KeyBeforeMetadataRequest = hasActiveRealmSigningKey(Algorithm.ES512);
        assertFalse(hasEs512KeyBeforeMetadataRequest,
                "Test requires no active ES512 signing key before metadata is requested");
        CredentialScopeRepresentation scope = createCustomMdocCredentialScope(
                "mdoc-default-signing-scope",
                "mdoc-default-signing-config",
                List.of(ProtocolMapperUtils.getUserAttributeMapper("given_name", "firstName", "org.example.credential")),
                null,
                true
        );

        CredentialIssuer credentialIssuer = oauth.oid4vc().doIssuerMetadataRequest().getMetadata();
        SupportedCredentialConfiguration supportedConfig =
                credentialIssuer.getCredentialsSupported().get(scope.getCredentialConfigurationId());

        Set<Object> actualSigningAlgs = Set.copyOf(supportedConfig.getCredentialSigningAlgValuesSupported());
        assertTrue(actualSigningAlgs.contains(MdocAlgorithm.ES384.getCoseAlgorithmIdentifier()));
        assertFalse(actualSigningAlgs.contains(MdocAlgorithm.ES512.getCoseAlgorithmIdentifier()));
        assertEquals(hasEs512KeyBeforeMetadataRequest, hasActiveRealmSigningKey(Algorithm.ES512),
                "Issuer metadata request should not generate an ES512 key just to advertise it");
    }

    @Test
    void testMdocCredentialConfigurationOmitsBindingMetadataWhenBindingIsOptional() {
        CredentialScopeRepresentation scope = createCustomMdocCredentialScope(
                "mdoc-optional-binding-scope",
                "mdoc-optional-binding-config",
                List.of(ProtocolMapperUtils.getUserAttributeMapper("given_name", "firstName", "org.example.credential")),
                "ES256",
                false
        );

        CredentialIssuer credentialIssuer = oauth.oid4vc().doIssuerMetadataRequest().getMetadata();
        SupportedCredentialConfiguration supportedConfig =
                credentialIssuer.getCredentialsSupported().get(scope.getCredentialConfigurationId());

        assertNotNull(supportedConfig, "mDoc configuration should be advertised");
        assertEquals(VCFormat.MSO_MDOC, supportedConfig.getFormat());
        assertEquals(List.of(MdocAlgorithm.ES256.getCoseAlgorithmIdentifier()),
                supportedConfig.getCredentialSigningAlgValuesSupported());
        assertNull(supportedConfig.getCryptographicBindingMethodsSupported());
        assertNull(supportedConfig.getProofTypesSupported());
    }

    private boolean hasActiveRealmSigningKey(String algorithm) {
        return testRealm.admin().keys().getKeyMetadata().getKeys().stream()
                .filter(key -> KeyStatus.ACTIVE.name().equals(key.getStatus()))
                .filter(key -> KeyUse.SIG.equals(key.getUse()))
                .anyMatch(key -> algorithm.equals(key.getAlgorithm()));
    }
}
