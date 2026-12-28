package org.keycloak.protocol.docker;

import java.util.List;

import jakarta.ws.rs.GET;
import jakarta.ws.rs.core.MultivaluedHashMap;
import jakarta.ws.rs.core.MultivaluedMap;
import jakarta.ws.rs.core.Response;

import org.keycloak.OAuthErrorException;
import org.keycloak.common.Profile;
import org.keycloak.events.Details;
import org.keycloak.events.Errors;
import org.keycloak.events.EventBuilder;
import org.keycloak.events.EventType;
import org.keycloak.models.AuthenticationFlowModel;
import org.keycloak.models.ClientModel;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.UserSessionModel;
import org.keycloak.protocol.AuthorizationEndpointBase;
import org.keycloak.protocol.oidc.endpoints.request.AuthorizationEndpointRequest;
import org.keycloak.protocol.oidc.endpoints.request.AuthorizationEndpointRequestParserProcessor;
import org.keycloak.protocol.oidc.endpoints.request.AuthzEndpointRequestObjectParser;
import org.keycloak.representations.docker.DockerAccess;
import org.keycloak.services.ErrorResponseException;
import org.keycloak.services.Urls;
import org.keycloak.services.managers.AuthenticationManager;
import org.keycloak.services.util.CacheControlUtil;
import org.keycloak.sessions.AuthenticationSessionModel;
import org.keycloak.sessions.CommonClientSessionModel;
import org.keycloak.utils.ProfileHelper;

import org.jboss.logging.Logger;

/**
 * Implements a docker-client understandable format.
 */
public class DockerEndpoint extends AuthorizationEndpointBase {
    protected static final Logger logger = Logger.getLogger(DockerEndpoint.class);

    private final EventType login;
    private String account;
    private String service;
    private String scope;
    private ClientModel client;
    private AuthenticationSessionModel authenticationSession;

    public DockerEndpoint(KeycloakSession session, final EventBuilder event, final EventType login) {
        super(session, event);
        this.login = login;
        event.event(login);
    }

    @GET
    public Response build() {
        ProfileHelper.requireFeature(Profile.Feature.DOCKER);

        final MultivaluedMap<String, String> rawParams = session.getContext().getUri().getQueryParameters();

        account = rawParams.getFirst(DockerAuthV2Protocol.ACCOUNT_PARAM);
        if (account == null) {
            logger.debug("Account parameter not provided by docker auth.  This is techincally required, but not actually used since " +
                    "username is provided by Basic auth header.");
        }
        service = rawParams.getFirst(DockerAuthV2Protocol.SERVICE_PARAM);

        List<String> scopeValues = rawParams.get(DockerAuthV2Protocol.SCOPE_PARAM);
        scope = (scopeValues == null || scopeValues.isEmpty()) ? null : String.join(" ", scopeValues);

        final MultivaluedMap<String, String> params;
        if (scopeValues != null && scopeValues.size() > 1) {
            params = new MultivaluedHashMap<>(rawParams);
            params.putSingle(DockerAuthV2Protocol.SCOPE_PARAM, scope);
        } else {
            params = rawParams;
        }

        checkSsl();
        checkRealm();
        checkService();
        checkScopes(scopeValues);

        final AuthorizationEndpointRequest authRequest = AuthorizationEndpointRequestParserProcessor.parseRequest(event, session, client, params, AuthorizationEndpointRequestParserProcessor.EndpointType.DOCKER_ENDPOINT);

        if (authRequest.getInvalidRequestMessage() != null && !authRequest.getInvalidRequestMessage().isBlank()) {
            event.detail(Details.REASON, authRequest.getInvalidRequestMessage());
            event.error(Errors.INVALID_REQUEST);

            throw new ErrorResponseException("invalid_request", authRequest.getInvalidRequestMessage(), Response.Status.BAD_REQUEST);
        }

        try {
            AuthzEndpointRequestObjectParser.validateRegisteredClaims(session, client);
        } catch (RuntimeException e) {
            event.detail(Details.REASON, e.getMessage());
            event.error(OAuthErrorException.INVALID_REQUEST_OBJECT);
            throw new ErrorResponseException(OAuthErrorException.INVALID_REQUEST_OBJECT, e.getMessage(), Response.Status.BAD_REQUEST);
        }

        authenticationSession = createAuthenticationSession(client, authRequest.getState());

        updateAuthenticationSession();

        // So back button doesn't work
        CacheControlUtil.noBackButtonCacheControlHeader(session);

        return handleBrowserAuthenticationRequest(authenticationSession, new DockerAuthV2Protocol(session, realm, session.getContext().getUri(), headers, event), false, false);
    }

    private void checkScopes(List<String> scopeValues) {
        if (scopeValues == null) {
            return;
        }

        for (final String scopeValue : scopeValues) {
            for (final String requestedScope : scopeValue.split(" ")) {
                try {
                    // DockerAccess is the single source of truth for the scope format, so let it do the parsing
                    new DockerAccess(requestedScope);
                } catch (final IllegalArgumentException e) {
                    event.detail(Details.REASON, "Invalid parameter: " + DockerAuthV2Protocol.SCOPE_PARAM);
                    event.error(Errors.INVALID_REQUEST);
                    throw new ErrorResponseException("invalid_request", "scope parameter is malformed", Response.Status.BAD_REQUEST);
                }
            }
        }
    }

    private void updateAuthenticationSession() {
        authenticationSession.setProtocol(DockerAuthV2Protocol.LOGIN_PROTOCOL);
        authenticationSession.setAction(CommonClientSessionModel.Action.AUTHENTICATE.name());

        // Use transient userSession for the docker protocol. There is no need to persist session as there is no endpoint for "refresh token" or "introspection"
        authenticationSession.setClientNote(AuthenticationManager.USER_SESSION_PERSISTENT_STATE, UserSessionModel.SessionPersistenceState.TRANSIENT.toString());

        // Docker specific stuff
        authenticationSession.setClientNote(DockerAuthV2Protocol.ACCOUNT_PARAM, account);
        authenticationSession.setClientNote(DockerAuthV2Protocol.SERVICE_PARAM, service);
        authenticationSession.setClientNote(DockerAuthV2Protocol.SCOPE_PARAM, scope);
        authenticationSession.setClientNote(DockerAuthV2Protocol.ISSUER, Urls.realmIssuer(session.getContext().getUri().getBaseUri(), realm.getName()));

    }

    private void checkService() {
        if (service == null) {
            event.detail(Details.REASON, "Missing parameter: " + DockerAuthV2Protocol.SERVICE_PARAM);
            event.error(Errors.INVALID_REQUEST);
            throw new ErrorResponseException("invalid_request", "service parameter must be provided", Response.Status.BAD_REQUEST);
        }
        event.client(service);
        client = realm.getClientByClientId(service);
        if (client == null) {
            event.detail(Details.REASON, "Client specified by 'service' parameter does not exist");
            event.error(Errors.CLIENT_NOT_FOUND);
            throw new ErrorResponseException("invalid_client", "Client specified by 'service' parameter does not exist", Response.Status.BAD_REQUEST);
        }
        if (!client.isEnabled()) {
            event.detail(Details.REASON, "Client specified by 'service' is disabled");
            event.error(Errors.CLIENT_DISABLED);
            throw new ErrorResponseException("invalid_client", "Client specified by 'service' is disabled", Response.Status.BAD_REQUEST);
        }
        session.getContext().setClient(client);
    }

    @Override
    protected AuthenticationFlowModel getAuthenticationFlow(AuthenticationSessionModel authSession) {
        return realm.getDockerAuthenticationFlow();
    }

}
