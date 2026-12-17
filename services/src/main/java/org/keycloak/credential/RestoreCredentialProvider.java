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

package org.keycloak.credential;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.keycloak.authentication.authenticators.browser.WebAuthnMetadataService;
import org.keycloak.common.util.Base64Url;
import org.keycloak.common.util.SecretGenerator;
import org.keycloak.crypto.WebAuthnSignatureAlgorithms;
import org.keycloak.models.ClientModel;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.RealmModel;
import org.keycloak.models.UserModel;
import org.keycloak.models.WebAuthnPolicy;
import org.keycloak.models.credential.WebAuthnCredentialModel;
import org.keycloak.protocol.oidc.OIDCAdvancedConfigWrapper;
import org.keycloak.util.JsonSerialization;

import com.fasterxml.jackson.databind.JsonNode;
import com.webauthn4j.WebAuthnAuthenticationManager;
import com.webauthn4j.WebAuthnRegistrationManager;
import com.webauthn4j.converter.util.ObjectConverter;
import com.webauthn4j.data.AuthenticationRequest;
import com.webauthn4j.data.PublicKeyCredentialParameters;
import com.webauthn4j.data.PublicKeyCredentialType;
import com.webauthn4j.data.RegistrationData;
import com.webauthn4j.data.RegistrationParameters;
import com.webauthn4j.data.RegistrationRequest;
import com.webauthn4j.data.attestation.authenticator.AttestedCredentialData;
import com.webauthn4j.data.attestation.statement.COSEAlgorithmIdentifier;
import com.webauthn4j.data.client.Origin;
import com.webauthn4j.data.client.challenge.DefaultChallenge;
import com.webauthn4j.server.ServerProperty;
import com.webauthn4j.util.exception.WebAuthnException;

/**
 * Credential provider for Android restore credentials (restore keys): WebAuthn credentials that Android creates
 * without user interaction and transfers to the next device of the user. A restore key is bound to the client it was
 * registered for and is only accepted from the app origins configured on that client.
 */
public class RestoreCredentialProvider extends WebAuthnCredentialProvider {

    public static final String TYPE = "restore-credential";

    // Android restore keys are always ECDSA P-256 keys
    public static final List<PublicKeyCredentialParameters> PUBLIC_KEY_CREDENTIAL_PARAMETERS = List.of(
            new PublicKeyCredentialParameters(PublicKeyCredentialType.PUBLIC_KEY, COSEAlgorithmIdentifier.ES256));

    // The oldest keys of a client are removed beyond this number, which is fixed while the feature is experimental
    public static final int MAX_KEYS_PER_CLIENT = 10;

    private static final String CHALLENGE_PREFIX = "restore-credential:";
    private static final int CHALLENGE_LIFESPAN_SECONDS = 120;
    private static final String CLIENT_NOTE = "client";
    private static final String USER_NOTE = "user";
    private static final String CLIENT_ID_FIELD = "clientId";

    public RestoreCredentialProvider(KeycloakSession session, WebAuthnMetadataService metadataService, ObjectConverter objectConverter) {
        super(session, metadataService, objectConverter);
    }

    public record Authentication(UserModel user, CredentialModel credential) {
    }

    // A registration challenge is issued to a user, an authentication challenge is not
    public String createChallenge(ClientModel client, UserModel user) {
        String challenge = Base64Url.encode(SecretGenerator.getInstance().randomBytes(32));
        Map<String, String> notes = user == null
                ? Map.of(CLIENT_NOTE, client.getId())
                : Map.of(CLIENT_NOTE, client.getId(), USER_NOTE, user.getId());
        getKeycloakSession().singleUseObjects().put(CHALLENGE_PREFIX + challenge, CHALLENGE_LIFESPAN_SECONDS, notes);
        return challenge;
    }

    public String getRpId() {
        String rpId = getWebAuthnPolicy().getRpId();
        return rpId == null || rpId.isEmpty() ? getKeycloakSession().getContext().getUri().getBaseUri().getHost() : rpId;
    }

    /**
     * @param responseJson the registration response of the Android Credential Manager
     * @throws WebAuthnException when the response is not valid
     */
    public CredentialModel register(UserModel user, ClientModel client, String responseJson) {
        JsonNode response = parse(responseJson).path("response");
        byte[] clientDataJSON = decode(response, "clientDataJSON");
        byte[] attestationObject = decode(response, "attestationObject");

        ServerProperty serverProperty = consumeChallenge(client, user, clientDataJSON);

        // Android creates restore keys with attestation "none", so there is no attestation trust to verify
        WebAuthnRegistrationManager manager = WebAuthnRegistrationManager.createNonStrictWebAuthnRegistrationManager();
        RegistrationData registrationData = manager.parse(new RegistrationRequest(attestationObject, clientDataJSON));
        AttestedCredentialData attestedCredentialData = Optional.ofNullable(registrationData.getAttestationObject())
                .map(attestation -> attestation.getAuthenticatorData().getAttestedCredentialData())
                .orElseThrow(() -> new WebAuthnException("Cannot obtain attested credential data from the response"));
        if (!WebAuthnSignatureAlgorithms.isEnabled(attestedCredentialData.getCOSEKey().getAlgorithm())) {
            throw new WebAuthnException("The credential signature algorithm is disabled");
        }
        // Restore keys are created without user interaction, so user verification is not required
        manager.verify(registrationData, new RegistrationParameters(serverProperty, PUBLIC_KEY_CREDENTIAL_PARAMETERS, false));

        WebAuthnCredentialModelInput input = new WebAuthnCredentialModelInput(TYPE);
        input.setAttestedCredentialData(attestedCredentialData);
        input.setCount(registrationData.getAttestationObject().getAuthenticatorData().getSignCount());
        input.setAttestationStatementFormat(registrationData.getAttestationObject().getFormat());
        input.setTransports(registrationData.getTransports());

        byte[] credentialId = attestedCredentialData.getCredentialId();
        // Credential labels of a user are unique
        WebAuthnCredentialModel model = getCredentialModelFromCredentialInput(input,
                client.getClientId() + " (" + Base64Url.encode(credentialId).substring(0, 8) + ")");
        try {
            // The WebAuthn credential data is rewritten on counter updates, the secret data is kept as is
            model.setSecretData(JsonSerialization.writeValueAsString(Map.of(CLIENT_ID_FIELD, client.getId())));
        } catch (IOException e) {
            throw new RuntimeException(e);
        }

        RealmModel realm = getKeycloakSession().getContext().getRealm();
        // Keys of removed clients cannot be used or revoked anymore
        getCredentials(user).filter(key -> getClientId(key) == null || realm.getClientById(getClientId(key)) == null).toList()
                .forEach(key -> deleteCredential(realm, user, key.getId()));
        // A response is verified with the key stored for its credential ID, so another client must not be able to
        // store its own key under the credential ID of an existing key
        if (getCredentials(user, credentialId).anyMatch(key -> !isOfClient(key, client))) {
            throw new WebAuthnException("The credential ID is registered for another client");
        }
        // The app registers its key again, for example after the key was copied to a new device
        CredentialModel existing = getCredential(user, client, credentialId);
        if (existing != null) {
            deleteCredential(realm, user, existing.getId());
        }
        // Android does not tell the server when an app is uninstalled, so the oldest keys make room for the new one
        getCredentials(user).filter(key -> isOfClient(key, client))
                .sorted(Comparator.comparing(CredentialModel::getCreatedDate, Comparator.nullsFirst(Comparator.<Long>naturalOrder())).reversed())
                .skip(MAX_KEYS_PER_CLIENT - 1).toList()
                .forEach(key -> deleteCredential(realm, user, key.getId()));
        return createCredential(realm, user, model);
    }

    /**
     * @param responseJson the authentication response of the Android Credential Manager
     * @throws WebAuthnException when the response is not valid
     */
    public Authentication authenticate(ClientModel client, String responseJson) {
        JsonNode json = parse(responseJson);
        JsonNode response = json.path("response");
        byte[] credentialId = decode(json, "rawId");
        byte[] userHandle = decode(response, "userHandle");
        byte[] clientDataJSON = decode(response, "clientDataJSON");
        byte[] authenticatorData = decode(response, "authenticatorData");
        byte[] signature = decode(response, "signature");

        ServerProperty serverProperty = consumeChallenge(client, null, clientDataJSON);

        RealmModel realm = getKeycloakSession().getContext().getRealm();
        UserModel user = getKeycloakSession().users().getUserById(realm, new String(userHandle, StandardCharsets.UTF_8));
        if (user == null) {
            throw new WebAuthnException("Unknown user");
        }
        CredentialModel credential = getCredential(user, client, credentialId);
        if (credential == null) {
            throw new WebAuthnException("The user has no such restore key for the client");
        }
        // Signing out everywhere (not-before of the realm, the client or the user) also revokes the restore keys
        int notBefore = Math.max(Math.max(realm.getNotBefore(), client.getNotBefore()), getKeycloakSession().users().getNotBeforeOfUser(realm, user));
        if (credential.getCreatedDate() == null || credential.getCreatedDate() / 1000 < notBefore) {
            throw new WebAuthnException("The restore key was created before the not-before policy");
        }

        WebAuthnCredentialModelInput input = new WebAuthnCredentialModelInput(TYPE);
        input.setAuthenticationRequest(new AuthenticationRequest(credentialId, userHandle, authenticatorData, clientDataJSON, signature));
        input.setAuthenticationParameters(new WebAuthnCredentialModelInput.KeycloakWebAuthnAuthenticationParameters(serverProperty, false));
        if (!isValid(realm, user, input)) {
            throw new WebAuthnException("The signature algorithm is disabled or the signature counter did not increase");
        }
        return new Authentication(user, credential);
    }

    public CredentialModel getCredential(UserModel user, ClientModel client, byte[] credentialId) {
        return getCredentials(user, credentialId).filter(key -> isOfClient(key, client)).findFirst().orElse(null);
    }

    private Stream<CredentialModel> getCredentials(UserModel user) {
        return user.credentialManager().getStoredCredentialsByTypeStream(TYPE);
    }

    private Stream<CredentialModel> getCredentials(UserModel user, byte[] credentialId) {
        String encodedCredentialId = Base64.getEncoder().encodeToString(credentialId);
        return getCredentials(user)
                .filter(key -> encodedCredentialId.equals(getCredentialFromModel(key).getWebAuthnCredentialData().getCredentialId()));
    }

    private static String getClientId(CredentialModel credential) {
        return parse(credential.getSecretData()).path(CLIENT_ID_FIELD).asText(null);
    }

    private static boolean isOfClient(CredentialModel credential, ClientModel client) {
        return client.getId().equals(getClientId(credential));
    }

    private ServerProperty consumeChallenge(ClientModel client, UserModel user, byte[] clientDataJSON) {
        String challenge = parse(new String(clientDataJSON, StandardCharsets.UTF_8)).path("challenge").asText("");
        // Removal is atomic, so a response can be used once only
        Map<String, String> notes = getKeycloakSession().singleUseObjects().remove(CHALLENGE_PREFIX + challenge);
        if (notes == null
                || !client.getId().equals(notes.get(CLIENT_NOTE))
                || !Objects.equals(user == null ? null : user.getId(), notes.get(USER_NOTE))) {
            throw new WebAuthnException("Unknown, expired or already used challenge");
        }

        Set<Origin> origins = OIDCAdvancedConfigWrapper.fromClientModel(client).getRestoreCredentialAllowedOrigins().stream()
                .map(Origin::new)
                .collect(Collectors.toSet());
        return ServerProperty.builder()
                .origins(origins)
                .rpId(getRpId())
                .challenge(new DefaultChallenge(challenge))
                .build();
    }

    private static JsonNode parse(String json) {
        try {
            return JsonSerialization.mapper.readTree(json == null ? "" : json);
        } catch (IOException e) {
            throw new WebAuthnException("Invalid JSON", e);
        }
    }

    private static byte[] decode(JsonNode node, String field) {
        String value = node.path(field).asText(null);
        if (value == null) {
            throw new WebAuthnException("Missing " + field);
        }
        try {
            return Base64Url.decode(value);
        } catch (IllegalArgumentException e) {
            throw new WebAuthnException("Invalid " + field, e);
        }
    }

    // The secret data holds the client of the key, which the WebAuthn model does not know
    @Override
    public WebAuthnCredentialModel getCredentialFromModel(CredentialModel model) {
        CredentialModel webAuthnModel = model.shallowClone();
        webAuthnModel.setSecretData("{}");
        WebAuthnCredentialModel credential = super.getCredentialFromModel(webAuthnModel);
        credential.setSecretData(model.getSecretData());
        return credential;
    }

    // Only the origins of the client are accepted, never the extra origins of the realm WebAuthn policies
    @Override
    protected WebAuthnAuthenticationManager getWebAuthnAuthenticationManager() {
        return new WebAuthnAuthenticationManager();
    }

    @Override
    protected WebAuthnPolicy getWebAuthnPolicy() {
        return getKeycloakSession().getContext().getRealm().getWebAuthnPolicyPasswordless();
    }

    @Override
    public String getType() {
        return TYPE;
    }

    @Override
    public CredentialTypeMetadata getCredentialTypeMetadata(CredentialTypeMetadataContext metadataContext) {
        return CredentialTypeMetadata.builder()
                .type(getType())
                .category(CredentialTypeMetadata.Category.PASSWORDLESS)
                .displayName("restore-credential-display-name")
                .helpText("restore-credential-help-text")
                .iconCssClass("kcAuthenticatorWebAuthnPasswordlessClass")
                .removeable(true)
                .build(getKeycloakSession());
    }
}
