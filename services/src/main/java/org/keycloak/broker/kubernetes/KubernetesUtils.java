package org.keycloak.broker.kubernetes;

import java.io.File;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

import org.keycloak.connections.httpclient.HttpClientProvider;
import org.keycloak.jose.jws.JWSInput;
import org.keycloak.models.KeycloakSession;
import org.keycloak.representations.JsonWebToken;
import org.keycloak.util.Strings;

import org.apache.commons.io.FileUtils;
import org.apache.http.client.config.RequestConfig;
import org.apache.http.client.methods.Configurable;
import org.jboss.logging.Logger;

import static org.keycloak.broker.kubernetes.KubernetesConstants.SERVICE_ACCOUNT_TOKEN_PATH;

final class KubernetesUtils {

    private static final String OIDC_DISCOVERY_PATH = "/.well-known/openid-configuration";
    private static final Logger logger = Logger.getLogger(KubernetesUtils.class);

    private KubernetesUtils() {
    }

    static String discoveryUrl(String issuer) {
        int end = issuer.length();
        while (end > 0 && issuer.charAt(end - 1) == '/') {
            end--;
        }
        String normalizedIssuer = issuer.substring(0, end);
        return normalizedIssuer.endsWith(OIDC_DISCOVERY_PATH) ? normalizedIssuer : normalizedIssuer + OIDC_DISCOVERY_PATH;
    }

    static String getServiceAccountToken() {
        return getServiceAccountToken(new File(SERVICE_ACCOUNT_TOKEN_PATH));
    }

    static String getServiceAccountToken(File file) {
        try {
            if (!file.exists()) {
                return null;
            }

            String token = FileUtils.readFileToString(file, StandardCharsets.UTF_8).strip();
            return token.isEmpty() ? null : token;
        } catch (Exception e) {
            logger.warn("Failed to read service account token file", e);
            return null;
        }
    }

    static String getServiceAccountToken(String issuer) {
        return getServiceAccountToken(issuer, new File(SERVICE_ACCOUNT_TOKEN_PATH));
    }

    static String getServiceAccountToken(String issuer, File file) {
        try {
            String token = getServiceAccountToken(file);
            if (token == null) {
                return null;
            }

            JsonWebToken jwt = new JWSInput(token).readJsonContent(JsonWebToken.class);
            if (issuer.equals(jwt.getIssuer())) {
                logger.trace("Including service account token in request");
                return token;
            }
            logger.debug("Not including service account token due to issuer mismatch");
        } catch (Exception e) {
            logger.warn("Failed to read service account token file", e);
        }
        return null;
    }

    static boolean isTrustedKubernetesEndpoint(String uri) {
        return isTrustedKubernetesEndpoint(uri, System.getenv("KUBERNETES_SERVICE_HOST"), System.getenv("KUBERNETES_SERVICE_PORT_HTTPS"));
    }

    static boolean isTrustedKubernetesEndpoint(String uri, String serviceHost, String servicePort) {
        if (Strings.isEmpty(uri)) {
            return false;
        }
        try {
            URI parsed = URI.create(uri);
            if (!"https".equalsIgnoreCase(parsed.getScheme())) {
                return false;
            }
            String host = parsed.getHost();
            if (host == null) {
                return false;
            }
            host = normalizeHost(host);
            int port = parsed.getPort() == -1 ? 443 : parsed.getPort();
            boolean standardApiHost = host.equals("kubernetes.default.svc")
                    || host.equals("kubernetes.default.svc.cluster.local")
                    || host.equals("kubernetes.default");
            if (standardApiHost && port == 443) {
                return true;
            }
            return !Strings.isEmpty(serviceHost) && !Strings.isEmpty(servicePort)
                    && host.equals(normalizeHost(serviceHost))
                    && port == Integer.parseInt(servicePort);
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    private static String normalizeHost(String host) {
        String normalized = host.toLowerCase(Locale.ROOT);
        if (normalized.startsWith("[") && normalized.endsWith("]")) {
            return normalized.substring(1, normalized.length() - 1);
        }
        return normalized;
    }

    static String endpointOrigin(String uri) {
        try {
            URI parsed = URI.create(uri);
            if (!"https".equalsIgnoreCase(parsed.getScheme()) || parsed.getHost() == null || parsed.getRawUserInfo() != null) {
                return null;
            }
            int port = parsed.getPort() == -1 ? 443 : parsed.getPort();
            String host = normalizeHost(parsed.getHost());
            if (host.indexOf(':') >= 0) {
                host = "[" + host + "]";
            }
            return "https://" + host + (port == 443 ? "" : ":" + port);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    static RequestConfig noRedirectsRequestConfig(KeycloakSession session) {
        if (session != null) {
            HttpClientProvider provider = session.getProvider(HttpClientProvider.class);
            if (provider != null && provider.getHttpClient() instanceof Configurable configurable && configurable.getConfig() != null) {
                return RequestConfig.copy(configurable.getConfig()).setRedirectsEnabled(false).build();
            }
        }
        return RequestConfig.custom().setRedirectsEnabled(false).build();
    }

    static boolean isValidHttpsOrigin(String uri) {
        try {
            URI parsed = URI.create(uri);
            return endpointOrigin(uri) != null && parsed.getRawQuery() == null && parsed.getRawFragment() == null
                    && (parsed.getRawPath() == null || parsed.getRawPath().isEmpty() || "/".equals(parsed.getRawPath()));
        } catch (IllegalArgumentException e) {
            return false;
        }
    }
}
