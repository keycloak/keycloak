package org.keycloak.broker.kubernetes;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import org.keycloak.common.enums.SslRequired;
import org.keycloak.common.util.Resteasy;
import org.keycloak.models.RealmModel;
import org.keycloak.models.utils.RealmModelDelegate;
import org.keycloak.utils.KeycloakSessionUtil;

import com.sun.net.httpserver.HttpServer;
import org.apache.http.impl.client.CloseableHttpClient;
import org.apache.http.impl.client.HttpClients;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.keycloak.broker.kubernetes.KubernetesIdentityProviderConfig.ISSUER_DISCOVERY_URL;
import static org.keycloak.broker.oidc.OIDCIdentityProviderConfig.JWKS_URL;
import static org.keycloak.models.IdentityProviderModel.ISSUER;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

class KubernetesIdentityProviderConfigTest {

    private final List<String> authorizationHeaders = new CopyOnWriteArrayList<>();

    private HttpServer server;
    private CloseableHttpClient httpClient;
    private String serverBaseUrl;
    private int discoveryStatus;
    private RealmModel realm;

    @BeforeEach
    void setUp() throws IOException {
        discoveryStatus = 200;

        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        serverBaseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
        server.createContext("/.well-known/openid-configuration", exchange -> {
            authorizationHeaders.add(String.valueOf(exchange.getRequestHeaders().getFirst("Authorization")));
            byte[] body = ("{\"issuer\":\"" + serverBaseUrl + "\",\"jwks_uri\":\"" + serverBaseUrl + "/jwks\"}").getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(discoveryStatus, body.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(body);
            } finally {
                exchange.close();
            }
        });
        server.start();

        httpClient = HttpClients.createDefault();
        KeycloakSessionUtil.setKeycloakSession(KubernetesTestSessions.sessionWith(httpClient));

        realm = new RealmModelDelegate(null) {
            @Override
            public SslRequired getSslRequired() {
                return SslRequired.NONE;
            }
        };
    }

    @AfterEach
    void tearDown() throws IOException {
        Resteasy.clearContextData();
        server.stop(0);
        httpClient.close();
    }

    @Test
    void validateResolvesIssuerFromUntrustedDiscoveryUrlWithoutToken() {
        KubernetesIdentityProviderConfig config = new KubernetesIdentityProviderConfig();
        config.getConfig().put(ISSUER_DISCOVERY_URL, serverBaseUrl);

        config.validate(realm);

        assertEquals(List.of("null"), authorizationHeaders);
        assertEquals(serverBaseUrl, config.getConfig().get(ISSUER));
        assertEquals(serverBaseUrl + "/jwks", config.getConfig().get(JWKS_URL));
    }

    @Test
    void validateFailsWhenDiscoveryReturnsNonOkStatus() {
        discoveryStatus = 500;
        KubernetesIdentityProviderConfig config = new KubernetesIdentityProviderConfig();
        config.getConfig().put(ISSUER_DISCOVERY_URL, serverBaseUrl);

        assertThrows(IllegalArgumentException.class, () -> config.validate(realm));

        assertNull(config.getConfig().get(JWKS_URL));
    }
}
