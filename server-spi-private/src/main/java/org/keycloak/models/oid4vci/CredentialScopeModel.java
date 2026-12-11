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

package org.keycloak.models.oid4vci;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;

import org.keycloak.OID4VCConstants;
import org.keycloak.VCFormat;
import org.keycloak.models.ClientScopeModel;
import org.keycloak.models.ProtocolMapperModel;
import org.keycloak.models.RealmModel;
import org.keycloak.models.RoleModel;
import org.keycloak.utils.StringUtil;

import static org.keycloak.constants.OID4VCIConstants.OID4VC_PROTOCOL;

/**
 * This class acts as delegate for a {@link ClientScopeModel} implementation and adds additional functionality for
 * OpenId4VC credentials
 *
 * @author Pascal Knüppel
 */
public class CredentialScopeModel implements ClientScopeModel {

    public static final String CRYPTOGRAPHIC_BINDING_METHODS_DEFAULT = OID4VCConstants.CRYPTOGRAPHIC_BINDING_METHOD_JWK;

    public static final String VC_BUILD_CONFIG_HASH_ALGORITHM_DEFAULT = "SHA-256";
    public static final String VC_BUILD_CONFIG_SD_JWT_VISIBLE_CLAIMS_DEFAULT = "id,iat,nbf,exp,jti";
    public static final String VC_BUILD_CONFIG_TOKEN_JWS_TYPE_DEFAULT_SD_JWT_VC = "dc+sd-jwt";
    public static final String VC_BUILD_CONFIG_TOKEN_JWS_TYPE_DEFAULT_JWT_VC = "vc+jwt";
    public static final Integer VC_EXPIRY_IN_SECONDS_DEFAULT = 31536000; // 1 year
    public static final String VC_FORMAT_DEFAULT = VCFormat.SD_JWT_VC;
    public static final Integer VC_SD_JWT_NUMBER_OF_DECOYS_DEFAULT = 10;

    /**
     * the credential configuration id as provided in the metadata endpoint
     */
    public static final String VC_CONFIGURATION_ID = "vc.credential_configuration_id";
    public static final String VC_IDENTIFIER = "vc.credential_identifier";
    public static final String VC_FORMAT = "vc.format";
    public static final String VC_EXPIRY_IN_SECONDS = "vc.expiry_in_seconds";
    public static final String VC_ISSUER_DID = "vc.issuer_did";
    public static final String VCT = "vc.verifiable_credential_type";

    /**
     * the value that is added into the "types"-attribute of a verifiable credential
     */
    public static final String VC_SUPPORTED_TYPES = "vc.supported_credential_types";

    /**
     * the value that is entered into the "@contexts"-attribute of a verifiable credential
     */
    public static final String VC_CONTEXTS = "vc.credential_contexts";

    /**
     * The credential signature algorithm. If it is not configured, then the realm active key is used to sign the verifiable credential
     */
    public static final String VC_SIGNING_ALG = "vc.credential_signing_alg";

    /**
     * if the credential is only meant for specific cryptographic binding algorithms the global default list can be
     * overridden here. The global default list is retrieved from the available keys in the realm.
     */
    public static final String VC_CRYPTOGRAPHIC_BINDING_METHODS = "vc.cryptographic_binding_methods_supported";

    /**
     * an optional configuration that can be used to select a specific key for signing the credential
     */
    public static final String VC_SIGNING_KEY_ID = "vc.signing_key_id";

    /**
     * an optional attribute for the metadata endpoint
     */
    public static final String VC_DISPLAY = "vc.display";

    /**
     * this attribute holds a customizable value for the number of decoys to use in a SD-JWT credential
     */
    public static final String VC_SD_JWT_NUMBER_OF_DECOYS = "vc.sd_jwt.number_of_decoys";

    /**
     * an optional attribute that tells us which attributes should be added into the SD-JWT body.
     */
    public static final String VC_BUILD_CONFIG_SD_JWT_VISIBLE_CLAIMS = "vc.credential_build_config.sd_jwt.visible_claims";

    /**
     * an optional configuration that can be used to select a specific hash algorithm
     */
    public static final String VC_BUILD_CONFIG_HASH_ALGORITHM = "vc.credential_build_config.hash_algorithm";

    /**
     * this attribute holds the 'typ' value that will be added into the JWS header of the credential.
     */
    public static final String VC_BUILD_CONFIG_TOKEN_JWS_TYPE = "vc.credential_build_config.token_jws_type";

    /**
     * this configuration property can be used to enforce specific claims to be included in the metadata, if they would
     * normally not and vice versa
     */
    public static final String VC_INCLUDE_IN_METADATA = "vc.include_in_metadata";

    /**
     * OPTIONAL. Object that describes the requirement for key attestations as described in Appendix D, which the
     * Credential Issuer expects the Wallet to send within the proof(s) of the Credential Request. If the Credential
     * Issuer does not require a key attestation, this parameter MUST NOT be present in the metadata. If both
     * key_storage and user_authentication parameters are absent, the key_attestations_required parameter may be empty,
     * indicating a key attestation is needed without additional constraints.
     */
    public static final String VC_KEY_ATTESTATION_REQUIRED = "vc.key_attestations_required";

    /**
     * OPTIONAL. A non-empty array defining values specified in Appendix D.2 accepted by the Credential Issuer.
     */
    public static final String VC_KEY_ATTESTATION_REQUIRED_KEY_STORAGE = "vc.key_attestations_required.key_storage";

    /**
     * OPTIONAL. A non-empty array defining values specified in Appendix D.2 accepted by the Credential Issuer.
     */
    public static final String VC_KEY_ATTESTATION_REQUIRED_USER_AUTH = "vc.key_attestations_required.user_authentication";

    /**
     * OPTIONAL. Flag that indicates whether cryptographic holder binding is REQUIRED for this credential configuration.
     * If this flag is not set or set to false, the issuer metadata MUST omit the
     * {@code cryptographic_binding_methods_supported} and {@code proof_types_supported} parameters for this
     * configuration, meaning the wallet is not required to provide cryptographic key material or proofs.
     * <p>
     * If true, the issuer metadata MUST include those parameters and the issuer MUST enforce the corresponding
     * proof types during credential issuance, as per OID4VCI Section 12.2.4.
     */
    public static final String VC_BINDING_REQUIRED = "vc.binding_required";

    /**
     * OPTIONAL. Comma-separated list of proof types that are REQUIRED for this credential configuration when
     * {@link #VC_BINDING_REQUIRED} is set to true. Example: {@code "jwt,attestation"}.
     * <p>
     * If {@code VC_BINDING_REQUIRED} is false or this attribute is empty/absent, no proof types are required and
     * metadata MUST omit {@code cryptographic_binding_methods_supported} and {@code proof_types_supported}.
     */
    public static final String VC_BINDING_REQUIRED_PROOF_TYPES = "vc.binding_required_proof_types";

    /**
     * The interval in seconds at which the wallet should refresh the credential.
     * This determines the expiration date (`exp` claim) in the actual VC returned to the wallet.
     * If not set, defaults to the smaller of VC_REFRESH_INTERVAL_IN_SECONDS_DEFAULT (7 days) or the credential lifetime.
     */
    public static final String VC_REFRESH_INTERVAL_IN_SECONDS = "vc.refresh_interval_in_seconds";

    public static final Integer VC_REFRESH_INTERVAL_IN_SECONDS_DEFAULT = 604800; // 7 days in seconds

    /**
     * The idle timeout in seconds of the refresh token issued for this credential configuration. The token expires
     * when unused for this long and every refresh restarts the window. If not set, defaults to
     * VC_REFRESH_IDLE_TIMEOUT_IN_SECONDS_DEFAULT (30 days) or twice the refresh interval if that is longer, capped at
     * the credential lifetime. The slack above the refresh interval is required because the refresh token is issued
     * before the credential, so a window equal to the interval expires before the credential does.
     */
    public static final String VC_REFRESH_IDLE_TIMEOUT_IN_SECONDS = "vc.refresh_idle_timeout_in_seconds";

    public static final Integer VC_REFRESH_IDLE_TIMEOUT_IN_SECONDS_DEFAULT = 2592000; // 30 days in seconds

    /**
     * the actual object that is represented by this scope
     */
    private final ClientScopeModel clientScope;

    public CredentialScopeModel(ClientScopeModel clientScope) {
        this.clientScope = clientScope;
        assert OID4VC_PROTOCOL.equals(clientScope.getProtocol());
    }

    public String getIssuerDid() {
        return clientScope.getAttribute(VC_ISSUER_DID);
    }

    public void setIssuerDid(String issuerDid) {
        clientScope.setAttribute(VC_ISSUER_DID, issuerDid);
    }

    public String getScope() {
        return clientScope.getName();
    }

    public String getCredentialConfigurationId() {
        return clientScope.getAttribute(VC_CONFIGURATION_ID);
    }

    public void setCredentialConfigurationId(String credentialConfigurationId) {
        clientScope.setAttribute(VC_CONFIGURATION_ID, credentialConfigurationId);
    }

    public String getCredentialIdentifier() {
        return clientScope.getAttribute(VC_IDENTIFIER);
    }

    public void setCredentialIdentifier(String credentialIdentifier) {
        clientScope.setAttribute(VC_IDENTIFIER, credentialIdentifier);
    }

    public String getFormat() {
        return Optional.ofNullable(clientScope.getAttribute(VC_FORMAT)).orElse(VC_FORMAT_DEFAULT);
    }

    public void setFormat(String credentialFormat) {
        clientScope.setAttribute(VC_FORMAT, credentialFormat);
    }

    public Integer getExpiryInSeconds() {
        return Optional.ofNullable(clientScope.getAttribute(VC_EXPIRY_IN_SECONDS))
                .map(Integer::parseInt)
                .orElse(VC_EXPIRY_IN_SECONDS_DEFAULT);
    }

    public void setExpiryInSeconds(Integer expiryInSeconds) {
        clientScope.setAttribute(VC_EXPIRY_IN_SECONDS, String.valueOf(expiryInSeconds));
    }

    public Integer getRefreshIntervalInSeconds() {
        return Optional.ofNullable(clientScope.getAttribute(VC_REFRESH_INTERVAL_IN_SECONDS))
                .map(Integer::parseInt)
                .orElseGet(() -> Math.min(VC_REFRESH_INTERVAL_IN_SECONDS_DEFAULT, getExpiryInSeconds()));
    }

    public void setRefreshIntervalInSeconds(Integer refreshIntervalInSeconds) {
        clientScope.setAttribute(VC_REFRESH_INTERVAL_IN_SECONDS, String.valueOf(refreshIntervalInSeconds));
    }

    public Integer getRefreshIdleTimeoutInSeconds() {
        return Optional.ofNullable(clientScope.getAttribute(VC_REFRESH_IDLE_TIMEOUT_IN_SECONDS))
                .map(Integer::parseInt)
                .orElseGet(() -> {
                    long withSlack = Math.max(
                            (long) VC_REFRESH_IDLE_TIMEOUT_IN_SECONDS_DEFAULT,
                            2L * getRefreshIntervalInSeconds());
                    return (int) Math.min(getExpiryInSeconds(), withSlack);
                });
    }

    public void setRefreshIdleTimeoutInSeconds(Integer refreshIdleTimeoutInSeconds) {
        clientScope.setAttribute(VC_REFRESH_IDLE_TIMEOUT_IN_SECONDS, String.valueOf(refreshIdleTimeoutInSeconds));
    }

    public Integer getSdJwtNumberOfDecoys() {
        return Optional.ofNullable(clientScope.getAttribute(VC_SD_JWT_NUMBER_OF_DECOYS))
                .map(Integer::parseInt)
                .orElse(VC_SD_JWT_NUMBER_OF_DECOYS_DEFAULT);
    }

    public void setSdJwtNumberOfDecoys(Integer sdJwtNumberOfDecoys) {
        clientScope.setAttribute(VC_SD_JWT_NUMBER_OF_DECOYS, String.valueOf(sdJwtNumberOfDecoys));
    }

    public String getVct() {
        return clientScope.getAttribute(VCT);
    }

    public void setVct(String vct) {
        clientScope.setAttribute(VCT, vct);
    }

    public String getBuildConfigTokenJwsType() {
        return Optional.ofNullable(clientScope.getAttribute(VC_BUILD_CONFIG_TOKEN_JWS_TYPE))
                .filter(StringUtil::isNotBlank)
                .orElse(getDefaultTokenJwsTypeForFormat(getFormat()));
    }

    public void setBuildConfigTokenJwsType(String tokenJwsType) {
        clientScope.setAttribute(VC_BUILD_CONFIG_TOKEN_JWS_TYPE, tokenJwsType);
    }

    public static String getDefaultTokenJwsTypeForFormat(String format) {
        if (VCFormat.SD_JWT_VC.equals(format)) {
            return VC_BUILD_CONFIG_TOKEN_JWS_TYPE_DEFAULT_SD_JWT_VC;
        }
        if (VCFormat.JWT_VC.equals(format)) {
            return VC_BUILD_CONFIG_TOKEN_JWS_TYPE_DEFAULT_JWT_VC;
        }
        return null;
    }

    public String getSigningKeyId() {
        return clientScope.getAttribute(VC_SIGNING_KEY_ID);
    }

    public void setSigningKeyId(String signingKeyId) {
        clientScope.setAttribute(VC_SIGNING_KEY_ID, signingKeyId);
    }

    public String getBuildConfigHashAlgorithm() {
        return Optional.ofNullable(clientScope.getAttribute(VC_BUILD_CONFIG_HASH_ALGORITHM))
                .orElse(VC_BUILD_CONFIG_HASH_ALGORITHM_DEFAULT);
    }

    public void setBuildConfigHashAlgorithm(String hashAlgorithm) {
        clientScope.setAttribute(VC_BUILD_CONFIG_HASH_ALGORITHM, hashAlgorithm);
    }

    public List<String> getSupportedCredentialTypes() {
        return Optional.ofNullable(clientScope.getAttribute(VC_SUPPORTED_TYPES))
                       .map(s -> s.split(","))
                       .map(Arrays::asList)
                       .orElse(Collections.singletonList(getName()));
    }

    public void setSupportedCredentialTypes(String supportedCredentialTypes) {
        clientScope.setAttribute(VC_SUPPORTED_TYPES, supportedCredentialTypes);
    }

    public void setSupportedCredentialTypes(List<String> supportedCredentialTypes) {
        clientScope.setAttribute(VC_SUPPORTED_TYPES, String.join(",", supportedCredentialTypes));
    }

    public List<String> getVcContexts() {
        return Optional.ofNullable(clientScope.getAttribute(VC_CONTEXTS))
                       .map(s -> s.split(","))
                       .map(Arrays::asList)
                       .orElse(Collections.singletonList(getName()));
    }

    public void setVcContexts(String vcContexts) {
        clientScope.setAttribute(VC_CONTEXTS, vcContexts);
    }

    public void setVcContexts(List<String> vcContexts) {
        clientScope.setAttribute(VC_CONTEXTS, String.join(",", vcContexts));
    }

    public String getSigningAlg() {
        return clientScope.getAttribute(VC_SIGNING_ALG);
    }

    public void setSigningAlg(String signingAlg) {
        clientScope.setAttribute(VC_SIGNING_ALG, signingAlg);
    }

    public List<String> getCryptographicBindingMethods() {
        return Optional.ofNullable(clientScope.getAttribute(VC_CRYPTOGRAPHIC_BINDING_METHODS))
                       .map(s -> s.split(","))
                       .map(Arrays::asList)
                       .orElse(Collections.emptyList());
    }

    public void setCryptographicBindingMethods(String cryptographicBindingMethods) {
        clientScope.setAttribute(VC_CRYPTOGRAPHIC_BINDING_METHODS, cryptographicBindingMethods);
    }

    public void setCryptographicBindingMethods(List<String> cryptographicBindingMethods) {
        clientScope.setAttribute(VC_CRYPTOGRAPHIC_BINDING_METHODS, String.join(",", cryptographicBindingMethods));
    }

    public List<String> getBuildConfigSdJwtVisibleClaims() {
        return Optional.ofNullable(clientScope.getAttribute(VC_BUILD_CONFIG_SD_JWT_VISIBLE_CLAIMS))
                       .map(s -> s.split(","))
                       .map(Arrays::asList)
                       .orElse(List.of(VC_BUILD_CONFIG_SD_JWT_VISIBLE_CLAIMS_DEFAULT.split(",")));
    }

    public void setBuildConfigSdJwtVisibleClaims(String sdJwtVisibleClaims) {
        clientScope.setAttribute(VC_BUILD_CONFIG_SD_JWT_VISIBLE_CLAIMS, sdJwtVisibleClaims);
    }

    public void setBuildConfigSdJwtVisibleClaims(List<String> sdJwtVisibleClaims) {
        clientScope.setAttribute(VC_BUILD_CONFIG_SD_JWT_VISIBLE_CLAIMS, String.join(",", sdJwtVisibleClaims));
    }

    public String getVcDisplay() {
        return clientScope.getAttribute(VC_DISPLAY);
    }

    public void setVcDisplay(String vcDisplay) {
        clientScope.setAttribute(VC_DISPLAY, vcDisplay);
    }

    /**
     * Whether cryptographic holder binding is required for this credential configuration.
     */
    public boolean isBindingRequired() {
        return Boolean.parseBoolean(clientScope.getAttribute(VC_BINDING_REQUIRED));
    }

    public void setBindingRequired(boolean required) {
        clientScope.setAttribute(VC_BINDING_REQUIRED, String.valueOf(required));
    }

    /**
     * The list of proof types that are required for this credential configuration when binding is required.
     * Returns an empty list if none are configured.
     */
    public List<String> getRequiredProofTypes() {
        return Optional.ofNullable(clientScope.getAttribute(VC_BINDING_REQUIRED_PROOF_TYPES))
                .map(s -> s.split(","))
                .map(Arrays::asList)
                .orElse(Collections.emptyList());
    }

    public void setRequiredProofTypes(List<String> proofTypes) {
        clientScope.setAttribute(VC_BINDING_REQUIRED_PROOF_TYPES,
                proofTypes == null || proofTypes.isEmpty() ? null : String.join(",", proofTypes));
    }

    public boolean isKeyAttestationRequired() {
        return Boolean.parseBoolean(getAttribute(VC_KEY_ATTESTATION_REQUIRED));
    }

    public void setKeyAttestationRequired(boolean keyAttestationRequired) {
        clientScope.setAttribute(VC_KEY_ATTESTATION_REQUIRED, String.valueOf(keyAttestationRequired));
    }

    public List<String> getRequiredKeyAttestationKeyStorage() {
        return Optional.ofNullable(clientScope.getAttribute(VC_KEY_ATTESTATION_REQUIRED_KEY_STORAGE))
                       .map(s -> Arrays.stream(s.split(","))
                                        .map(String::trim)
                                        .filter(value -> !value.isEmpty())
                                        .toList())
                       .filter(values -> !values.isEmpty())
                       // it is important to return null here instead of an empty list:
                       // If both key_storage and user_authentication parameters are absent, the
                       // key_attestations_required parameter may be empty, indicating a key attestation is needed
                       // without additional constraints. Meaning we must not add empty objects to the metadata endpoint
                       .orElse(null);
    }

    public void setRequiredKeyAttestationKeyStorage(List<String> keyStorage) {
        clientScope.setAttribute(VC_KEY_ATTESTATION_REQUIRED_KEY_STORAGE, Optional.ofNullable(keyStorage)
                .map(list -> String.join(",", list)).orElse(null));
    }

    public List<String> getRequiredKeyAttestationUserAuthentication() {
        return Optional.ofNullable(clientScope.getAttribute(VC_KEY_ATTESTATION_REQUIRED_USER_AUTH))
                       .map(s -> Arrays.stream(s.split(","))
                                        .map(String::trim)
                                        .filter(value -> !value.isEmpty())
                                        .toList())
                       .filter(values -> !values.isEmpty())
                       // it is important to return null here instead of an empty list:
                       // If both key_storage and user_authentication parameters are absent, the
                       // key_attestations_required parameter may be empty, indicating a key attestation is needed
                       // without additional constraints. Meaning we must not add empty objects to the metadata endpoint
                       .orElse(null);
    }

    public void setRequiredKeyAttestationUserAuthentication(List<String> userAuthentication) {
        clientScope.setAttribute(VC_KEY_ATTESTATION_REQUIRED_USER_AUTH, Optional.ofNullable(userAuthentication)
                .map(list -> String.join(",", list)).orElse(null));
    }

    @Override
    public String getId() {
        return clientScope.getId();
    }

    @Override
    public String getName() {
        return clientScope.getName();
    }

    @Override
    public void setName(String name) {
        clientScope.setName(name);
    }

    @Override
    public RealmModel getRealm() {
        return clientScope.getRealm();
    }

    @Override
    public String getDescription() {
        return clientScope.getDescription();
    }

    @Override
    public void setDescription(String description) {
        clientScope.setDescription(description);
    }

    @Override
    public String getProtocol() {
        return clientScope.getProtocol();
    }

    @Override
    public void setProtocol(String protocol) {
        clientScope.setProtocol(protocol);
    }

    @Override
    public void setAttribute(String name, String value) {
        clientScope.setAttribute(name, value);
    }

    @Override
    public void removeAttribute(String name) {
        clientScope.removeAttribute(name);
    }

    @Override
    public String getAttribute(String name) {
        return clientScope.getAttribute(name);
    }

    @Override
    public Map<String, String> getAttributes() {
        return clientScope.getAttributes();
    }

    @Override
    public boolean isDisplayOnConsentScreen() {
        return clientScope.isDisplayOnConsentScreen();
    }

    @Override
    public void setDisplayOnConsentScreen(boolean displayOnConsentScreen) {
        clientScope.setDisplayOnConsentScreen(displayOnConsentScreen);
    }

    @Override
    public String getConsentScreenText() {
        return clientScope.getConsentScreenText();
    }

    @Override
    public void setConsentScreenText(String consentScreenText) {
        clientScope.setConsentScreenText(consentScreenText);
    }

    @Override
    public String getGuiOrder() {
        return clientScope.getGuiOrder();
    }

    @Override
    public void setGuiOrder(String guiOrder) {
        clientScope.setGuiOrder(guiOrder);
    }

    @Override
    public boolean isIncludeInTokenScope() {
        return clientScope.isIncludeInTokenScope();
    }

    @Override
    public void setIncludeInTokenScope(boolean includeInTokenScope) {
        clientScope.setIncludeInTokenScope(includeInTokenScope);
    }

    @Override
    public boolean isParameterizedScope() {
        return clientScope.isParameterizedScope();
    }

    @Override
    public void setIsParameterizedScope(boolean isParameterizedScope) {
        clientScope.setIsParameterizedScope(isParameterizedScope);
    }

    @Override
    public String getParameterizedScopeRegexp() {
        return clientScope.getParameterizedScopeRegexp();
    }

    public Stream<Oid4vcProtocolMapperModel> getOid4vcProtocolMappersStream() {
        return clientScope.getProtocolMappersStream()
                .filter(pm -> OID4VC_PROTOCOL.equals(pm.getProtocol()))
                .map(Oid4vcProtocolMapperModel::new);
    }

    @Override
    public Stream<ProtocolMapperModel> getProtocolMappersStream() {
        return clientScope.getProtocolMappersStream();
    }

    @Override
    public ProtocolMapperModel addProtocolMapper(ProtocolMapperModel model) {
        return clientScope.addProtocolMapper(model);
    }

    @Override
    public void removeProtocolMapper(ProtocolMapperModel mapping) {
        clientScope.removeProtocolMapper(mapping);
    }

    @Override
    public void updateProtocolMapper(ProtocolMapperModel mapping) {
        clientScope.updateProtocolMapper(mapping);
    }

    @Override
    public ProtocolMapperModel getProtocolMapperById(String id) {
        return clientScope.getProtocolMapperById(id);
    }

    @Override
    public List<ProtocolMapperModel> getProtocolMapperByType(String type) {
        return clientScope.getProtocolMapperByType(type);
    }

    @Override
    public ProtocolMapperModel getProtocolMapperByName(String protocol, String name) {
        return clientScope.getProtocolMapperByName(protocol, name);
    }

    @Override
    public Stream<RoleModel> getScopeMappingsStream() {
        return clientScope.getScopeMappingsStream();
    }

    @Override
    public Stream<RoleModel> getRealmScopeMappingsStream() {
        return clientScope.getRealmScopeMappingsStream();
    }

    @Override
    public void addScopeMapping(RoleModel role) {
        clientScope.addScopeMapping(role);
    }

    @Override
    public void deleteScopeMapping(RoleModel role) {
        clientScope.deleteScopeMapping(role);
    }

    @Override
    public boolean hasDirectScope(RoleModel role) {
        return clientScope.hasDirectScope(role);
    }

    @Override
    public boolean hasScope(RoleModel role) {
        return clientScope.hasScope(role);
    }
}
