package org.keycloak.broker.kubernetes;

import java.io.InputStream;

import org.keycloak.connections.httpclient.HttpClientProvider;
import org.keycloak.models.KeycloakSession;
import org.keycloak.provider.Provider;
import org.keycloak.services.DefaultKeycloakContext;
import org.keycloak.services.DefaultKeycloakSession;

import org.apache.http.impl.client.CloseableHttpClient;

final class KubernetesTestSessions {

    private KubernetesTestSessions() {
    }

    /**
     * A session that only serves an {@link HttpClientProvider} backed by the given client.
     * It has no session factory, so it must not be closed.
     */
    static KeycloakSession sessionWith(CloseableHttpClient httpClient) {
        HttpClientProvider httpClientProvider = new HttpClientProvider() {
            @Override
            public CloseableHttpClient getHttpClient() {
                return httpClient;
            }

            @Override
            public int postText(String uri, String text) {
                throw new UnsupportedOperationException();
            }

            @Override
            public String getString(String uri) {
                throw new UnsupportedOperationException();
            }

            @Override
            public InputStream getInputStream(String uri) {
                throw new UnsupportedOperationException();
            }

            @Override
            public void close() {
            }
        };

        return new DefaultKeycloakSession(null) {
            @Override
            protected DefaultKeycloakContext createKeycloakContext(KeycloakSession session) {
                return null;
            }

            @Override
            @SuppressWarnings("unchecked")
            public <T extends Provider> T getProvider(Class<T> clazz) {
                return clazz == HttpClientProvider.class ? (T) httpClientProvider : null;
            }
        };
    }
}
