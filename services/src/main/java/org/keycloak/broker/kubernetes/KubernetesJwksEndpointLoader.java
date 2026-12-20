package org.keycloak.broker.kubernetes;

import java.io.File;
import java.io.IOException;
import java.util.Set;

import org.keycloak.crypto.PublicKeysWrapper;
import org.keycloak.http.simple.SimpleHttp;
import org.keycloak.http.simple.SimpleHttpRequest;
import org.keycloak.jose.jwk.JSONWebKeySet;
import org.keycloak.jose.jwk.JWK;
import org.keycloak.keys.PublicKeyLoader;
import org.keycloak.models.KeycloakSession;
import org.keycloak.protocol.oidc.representations.OIDCConfigurationRepresentation;
import org.keycloak.util.JWKSUtils;
import org.keycloak.util.Strings;

import org.apache.http.HttpHeaders;
import org.apache.http.client.config.RequestConfig;
import org.jboss.logging.Logger;

public class KubernetesJwksEndpointLoader implements PublicKeyLoader {

    private static final Logger logger = Logger.getLogger(KubernetesJwksEndpointLoader.class);
    private static final RequestConfig NO_REDIRECTS_CONFIG = RequestConfig.custom().setRedirectsEnabled(false).build();

    private final KeycloakSession session;
    private final String issuer;
    private final String jwksUrl;
    private final Set<String> additionalTokenForwardingAllowedOrigins;
    private final File tokenFile;

    public KubernetesJwksEndpointLoader(KeycloakSession session, KubernetesIdentityProviderConfig config, Set<String> additionalTokenForwardingAllowedOrigins) {
        this(session, config.getIssuer(), config.getJwksUrl(), additionalTokenForwardingAllowedOrigins, new File(KubernetesConstants.SERVICE_ACCOUNT_TOKEN_PATH));
    }

    KubernetesJwksEndpointLoader(KeycloakSession session, String issuer, String jwksUrl) {
        this(session, issuer, jwksUrl, Set.of(), new File(KubernetesConstants.SERVICE_ACCOUNT_TOKEN_PATH));
    }

    KubernetesJwksEndpointLoader(KeycloakSession session, String issuer, String jwksUrl, Set<String> additionalTokenForwardingAllowedOrigins, File tokenFile) {
        this.session = session;
        this.issuer = issuer;
        this.jwksUrl = jwksUrl;
        this.additionalTokenForwardingAllowedOrigins = additionalTokenForwardingAllowedOrigins == null ? Set.of() : Set.copyOf(additionalTokenForwardingAllowedOrigins);
        this.tokenFile = tokenFile != null ? tokenFile : new File(KubernetesConstants.SERVICE_ACCOUNT_TOKEN_PATH);
    }

    @Override
    public PublicKeysWrapper loadKeys() throws Exception {
        String token = KubernetesUtils.getServiceAccountToken(issuer, tokenFile);
        String jwksUri = jwksUrl;
        if (Strings.isEmpty(jwksUri)) {
            String wellKnownEndpoint = KubernetesUtils.discoveryUrl(issuer);
            SimpleHttpRequest wellKnownRequest = createGetRequest(wellKnownEndpoint, "application/json", token);

            jwksUri = wellKnownRequest.asJson(OIDCConfigurationRepresentation.class).getJwksUri();
            if (jwksUri == null) {
                throw new IOException("OIDC discovery document from " + wellKnownEndpoint + " did not include a jwks_uri");
            }
        }

        SimpleHttpRequest jwksRequest = createGetRequest(jwksUri, "application/jwk-set+json", token);
        JSONWebKeySet jwks = jwksRequest.asJson(JSONWebKeySet.class);
        return JWKSUtils.getKeyWrappersForUse(jwks, JWK.Use.SIG);
    }

    private SimpleHttpRequest createGetRequest(String uri, String acceptHeader, String token) {
        boolean forwardToken = token != null && isTokenForwardingAllowed(uri);
        SimpleHttp simpleHttp = forwardToken
                ? SimpleHttp.create(session).withRequestConfig(NO_REDIRECTS_CONFIG)
                : SimpleHttp.create(session);
        SimpleHttpRequest request = simpleHttp.doGet(uri).header(HttpHeaders.ACCEPT, acceptHeader);
        if (forwardToken) {
            request.auth(token);
        } else if (token != null) {
            logger.debugf("Not forwarding service account token to '%s' because token forwarding to additional endpoints is disabled", uri);
        }
        return request;
    }

    boolean isTokenForwardingAllowed(String uri) {
        if (KubernetesUtils.isTrustedKubernetesEndpoint(uri)) {
            return true;
        }
        String origin = KubernetesUtils.endpointOrigin(uri);
        return origin != null && additionalTokenForwardingAllowedOrigins.contains(origin);
    }

}
