package org.keycloak.services.resources.account;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import jakarta.ws.rs.OPTIONS;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.core.Response;

import org.keycloak.common.util.UriUtils;
import org.keycloak.models.ClientModel;
import org.keycloak.models.Constants;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.RealmModel;
import org.keycloak.protocol.oidc.utils.WebOriginsUtils;
import org.keycloak.services.cors.Cors;

/**
 * Created by st on 21/03/17.
 */
public class CorsPreflightService {

    private final KeycloakSession session;

    public CorsPreflightService(KeycloakSession session) {
        this.session = session;
    }

    /**
     * CORS preflight.
     * <p>
     * A preflight request carries no access token, so the client that will issue the actual request is unknown.
     * If the <em>Web Origins</em> of the {@code account} or {@code account-console} client are configured,
     * they act as an allow list for preflight requests, and the CORS headers are omitted for other origins.
     * If neither client has Web Origins configured (the default), the preflight is not restricted.
     * The actual request is always validated against the Web Origins of the client that issued the token.
     *
     * @return
     */
    @Path("{any:.*}")
    @OPTIONS
    public Response preflight() {
        if (!isPreflightOriginAllowed()) {
            // omit the CORS headers, so the browser does not send the actual request
            return Response.ok().build();
        }
        return Cors.builder().auth().allowedMethods("GET", "POST", "DELETE", "PUT", "HEAD", "OPTIONS").preflight()
                .add(Response.ok());
    }

    private boolean isPreflightOriginAllowed() {
        String origin = session.getContext().getHttpRequest().getHttpHeaders().getRequestHeaders().getFirst(Cors.ORIGIN_HEADER);
        if (origin == null) {
            return true;
        }

        RealmModel realm = session.getContext().getRealm();
        Set<String> configuredOrigins = new HashSet<>();
        for (String clientId : List.of(Constants.ACCOUNT_MANAGEMENT_CLIENT_ID, Constants.ACCOUNT_CONSOLE_CLIENT_ID)) {
            ClientModel client = realm == null ? null : realm.getClientByClientId(clientId);
            if (client != null) {
                configuredOrigins.addAll(WebOriginsUtils.resolveValidWebOrigins(session, client));
            }
        }

        if (configuredOrigins.isEmpty() || configuredOrigins.contains(Cors.ACCESS_CONTROL_ALLOW_ORIGIN_WILDCARD)) {
            return true;
        }

        if (UriUtils.originEquals(origin, UriUtils.getOrigin(session.getContext().getUri().getRequestUri()))) {
            return true;
        }

        return configuredOrigins.stream().anyMatch(allowed -> UriUtils.originEquals(origin, allowed));
    }

}
