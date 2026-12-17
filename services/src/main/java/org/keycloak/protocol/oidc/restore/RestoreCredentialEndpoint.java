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
package org.keycloak.protocol.oidc.restore;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.MultivaluedMap;
import jakarta.ws.rs.core.Response;

import org.keycloak.Config;
import org.keycloak.OAuth2Constants;
import org.keycloak.OAuthErrorException;
import org.keycloak.common.Profile;
import org.keycloak.common.util.Base64Url;
import org.keycloak.credential.CredentialModel;
import org.keycloak.credential.CredentialProvider;
import org.keycloak.credential.RestoreCredentialProvider;
import org.keycloak.credential.RestoreCredentialProviderFactory;
import org.keycloak.events.Details;
import org.keycloak.events.Errors;
import org.keycloak.events.EventBuilder;
import org.keycloak.events.EventType;
import org.keycloak.http.HttpRequest;
import org.keycloak.models.ClientModel;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.RealmModel;
import org.keycloak.models.UserModel;
import org.keycloak.models.UserSessionModel;
import org.keycloak.protocol.oidc.OIDCAdvancedConfigWrapper;
import org.keycloak.protocol.oidc.TokenManager;
import org.keycloak.protocol.oidc.ext.OIDCExtProvider;
import org.keycloak.protocol.oidc.ext.OIDCExtProviderFactory;
import org.keycloak.protocol.oidc.utils.AuthorizeClientUtil;
import org.keycloak.provider.EnvironmentDependentProviderFactory;
import org.keycloak.representations.RefreshToken;
import org.keycloak.services.CorsErrorResponseException;
import org.keycloak.services.cors.Cors;
import org.keycloak.services.util.DPoPUtil;

import com.webauthn4j.util.exception.WebAuthnException;
import org.jboss.logging.Logger;

/**
 * Endpoints an Android app uses to manage its restore key and to start a restore.
 * <p>
 * Registration and revocation require the refresh token of the client. A refresh token never leaves the client,
 * unlike an access token, which is sent to resource servers and must not be enough to create a long-lived credential.
 */
public class RestoreCredentialEndpoint implements OIDCExtProvider, OIDCExtProviderFactory, EnvironmentDependentProviderFactory {

    public static final String PROVIDER_ID = "restore-credential";
    public static final String CREDENTIAL_ID = "credential_id";

    private static final Logger logger = Logger.getLogger(RestoreCredentialEndpoint.class);

    private final KeycloakSession session;
    private Cors cors;
    private EventBuilder event;
    private RealmModel realm;
    private ClientModel client;
    private MultivaluedMap<String, String> form;

    public RestoreCredentialEndpoint() {
        // for reflection
        this(null);
    }

    public RestoreCredentialEndpoint(KeycloakSession session) {
        this.session = session;
    }

    /**
     * Returns the options for the Android {@code GetRestoreCredentialOption}. The caller is not signed in yet,
     * so only the client is authenticated.
     */
    @POST
    @Path("authentication/options")
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    @Produces(MediaType.APPLICATION_JSON)
    public Response authenticationOptions() {
        authorizeClient(EventType.LOGIN);

        Map<String, Object> options = new LinkedHashMap<>();
        options.put("challenge", provider().createChallenge(client, null));
        options.put("rpId", provider().getRpId());
        options.put("allowCredentials", List.of());
        options.put("userVerification", "discouraged");
        return cors.add(Response.ok(options));
    }

    /**
     * Returns the options for the Android {@code CreateRestoreCredentialRequest}.
     */
    @POST
    @Path("registration/options")
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    @Produces(MediaType.APPLICATION_JSON)
    public Response registrationOptions() {
        authorizeClient(EventType.UPDATE_CREDENTIAL);
        UserModel user = authenticateUser().getUser();

        Map<String, Object> options = new LinkedHashMap<>();
        options.put("rp", Map.of("id", provider().getRpId(), "name", realm.getName()));
        options.put("user", Map.of(
                "id", Base64Url.encode(user.getId().getBytes(StandardCharsets.UTF_8)),
                "name", user.getUsername(),
                "displayName", user.getUsername()));
        options.put("challenge", provider().createChallenge(client, user));
        options.put("pubKeyCredParams", RestoreCredentialProvider.PUBLIC_KEY_CREDENTIAL_PARAMETERS.stream()
                .map(parameters -> Map.of("type", parameters.getType().getValue(), "alg", parameters.getAlg().getValue()))
                .toList());
        options.put("excludeCredentials", List.of());
        // The values the Android documentation asks for. Android creates the key without any user interaction.
        options.put("attestation", "none");
        options.put("authenticatorSelection", Map.of("residentKey", "required", "requireResidentKey", true, "userVerification", "required"));
        return cors.add(Response.ok(options));
    }

    /**
     * Stores the restore key created by the Android Credential Manager. A user can have a restore key of the client
     * on each device, and a key copied to a new device stays valid on the previous one.
     */
    @POST
    @Path("registration")
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public Response register() {
        authorizeClient(EventType.UPDATE_CREDENTIAL);
        UserSessionModel userSession = authenticateUser();
        UserModel user = userSession.getUser();
        event.user(user).session(userSession).detail(Details.CREDENTIAL_TYPE, RestoreCredentialProvider.TYPE);

        CredentialModel credential;
        try {
            credential = provider().register(user, client, form.getFirst(OAuth2Constants.RESTORE_CREDENTIAL));
        } catch (WebAuthnException e) {
            logger.debug("Restore credential registration failed", e);
            throw error(Errors.INVALID_REQUEST, OAuthErrorException.INVALID_REQUEST, "Invalid restore credential", Response.Status.BAD_REQUEST);
        }

        event.detail(Details.CREDENTIAL_ID, credential.getId()).success();
        return cors.add(Response.status(Response.Status.CREATED));
    }

    /**
     * Removes a restore key of the client, for example when the user signs out. Unknown keys are ignored.
     */
    @POST
    @Path("revocation")
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public Response revoke() {
        authorizeClient(EventType.REMOVE_CREDENTIAL);
        UserSessionModel userSession = authenticateUser();
        UserModel user = userSession.getUser();
        event.user(user).session(userSession).detail(Details.CREDENTIAL_TYPE, RestoreCredentialProvider.TYPE);

        byte[] credentialId;
        try {
            credentialId = Base64Url.decode(form.getFirst(CREDENTIAL_ID));
        } catch (RuntimeException e) {
            throw error(Errors.INVALID_REQUEST, OAuthErrorException.INVALID_REQUEST, "Missing or invalid parameter: " + CREDENTIAL_ID, Response.Status.BAD_REQUEST);
        }
        CredentialModel credential = provider().getCredential(user, client, credentialId);
        if (credential != null) {
            provider().deleteCredential(realm, user, credential.getId());
            event.detail(Details.CREDENTIAL_ID, credential.getId()).success();
        }
        return cors.add(Response.noContent());
    }

    private void authorizeClient(EventType eventType) {
        event.event(eventType);
        realm = session.getContext().getRealm();
        HttpRequest request = session.getContext().getHttpRequest();
        form = request.getDecodedFormParameters();
        cors = Cors.builder().auth().allowedMethods("POST").auth().exposedHeaders(Cors.ACCESS_CONTROL_ALLOW_METHODS);

        if (!session.getContext().getUri().getBaseUri().getScheme().equals("https") && realm.getSslRequired().isRequired(session.getContext().getConnection())) {
            throw new CorsErrorResponseException(cors.allowAllOrigins(), OAuthErrorException.INVALID_REQUEST, "HTTPS required", Response.Status.FORBIDDEN);
        }
        if (!realm.isEnabled()) {
            throw new CorsErrorResponseException(cors.allowAllOrigins(), OAuthErrorException.ACCESS_DENIED, "Realm not enabled", Response.Status.FORBIDDEN);
        }

        client = AuthorizeClientUtil.authorizeClient(session, event, cors).getClient();
        event.client(client);
        cors.checkAllowedOrigins(session, client);

        if (client.isBearerOnly()) {
            throw error(Errors.NOT_ALLOWED, OAuthErrorException.INVALID_CLIENT, "Bearer-only not allowed", Response.Status.BAD_REQUEST);
        }
        if (OIDCAdvancedConfigWrapper.fromClientModel(client).getRestoreCredentialAllowedOrigins().isEmpty()) {
            throw error(Errors.NOT_ALLOWED, OAuthErrorException.UNAUTHORIZED_CLIENT, "Client not allowed to use restore credentials", Response.Status.FORBIDDEN);
        }
    }

    private UserSessionModel authenticateUser() {
        String refreshToken = form.getFirst(OAuth2Constants.REFRESH_TOKEN);
        if (refreshToken == null) {
            throw error(Errors.INVALID_TOKEN, OAuthErrorException.INVALID_REQUEST, "Missing parameter: " + OAuth2Constants.REFRESH_TOKEN, Response.Status.BAD_REQUEST);
        }
        // The proof for a DPoP bound refresh token, the binding itself is verified together with the refresh token
        DPoPUtil.handleDPoPHeader(session, event, cors, null);
        try {
            TokenManager tokenManager = new TokenManager();
            RefreshToken token = tokenManager.verifyRefreshToken(session, realm, client, session.getContext().getHttpRequest(), refreshToken, true);
            TokenManager.TokenValidation validation = tokenManager.validateToken(session, session.getContext().getUri(), session.getContext().getConnection(),
                    realm, token, session.getContext().getRequestHeaders(), token.getScope());
            if (realm.isRevokeRefreshToken()) {
                // A refresh token that was already rotated is not accepted, same as for introspection
                tokenManager.validateTokenReuse(session, realm, token, validation.clientSessionCtx.getClientSession(), false);
            }
            return validation.userSession;
        } catch (OAuthErrorException e) {
            throw error(Errors.INVALID_TOKEN, e.getError(), e.getDescription(), Response.Status.BAD_REQUEST);
        }
    }

    private RestoreCredentialProvider provider() {
        return (RestoreCredentialProvider) session.getProvider(CredentialProvider.class, RestoreCredentialProviderFactory.PROVIDER_ID);
    }

    private CorsErrorResponseException error(String eventError, String error, String description, Response.Status status) {
        event.detail(Details.REASON, description).error(eventError);
        return new CorsErrorResponseException(cors, error, description, status);
    }

    @Override
    public OIDCExtProvider create(KeycloakSession session) {
        return new RestoreCredentialEndpoint(session);
    }

    @Override
    public String getId() {
        return PROVIDER_ID;
    }

    @Override
    public boolean isSupported(Config.Scope config) {
        return Profile.isFeatureEnabled(Profile.Feature.RESTORE_CREDENTIALS);
    }

    @Override
    public void setEvent(EventBuilder event) {
        this.event = event;
    }

    @Override
    public void close() {
    }

}
