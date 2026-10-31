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

package org.keycloak.testframework.conformance;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.cert.Certificate;
import java.security.cert.CertificateEncodingException;
import java.security.cert.X509Certificate;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLPeerUnverifiedException;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509ExtendedTrustManager;

import org.keycloak.common.VerificationException;
import org.keycloak.common.util.Base64Url;
import org.keycloak.testframework.util.HttpServerUtil;
import org.keycloak.util.JsonSerialization;

import com.fasterxml.jackson.databind.JsonNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsExchange;
import com.sun.net.httpserver.HttpsParameters;
import com.sun.net.httpserver.HttpsServer;
import org.jboss.logging.Logger;

/**
 * A resource server for the FAPI 2.0 conformance tests, which call it as the resource endpoint with the sender
 * constrained access token. It stands in for a deployment's resource server or API gateway and does what FAPI 2.0
 * requires of one (FAPI 2.0 Security Profile, section 5.3.4): it takes the access token from the Authorization
 * header, has Keycloak verify it with token introspection, and verifies the binding of the access token to the DPoP
 * proof or to the TLS client certificate of the request. It rejects access tokens which are not sender constrained
 * and, as FAPI 2.0 requires, DPoP proofs not signed with PS256, ES256 or EdDSA.
 * <p>
 * The resource of a realm is served in the {@value #CONTEXT} context of an HTTPS server of its own, as the suite
 * tests the TLS settings of the resource endpoint and a certificate bound access token can only be verified where
 * the TLS connection of the client ends.
 * <p>
 * It is test infrastructure, not a recommended way to protect resources with Keycloak.
 */
public final class ConformanceResourceServer implements AutoCloseable {

    private static final Logger LOGGER = Logger.getLogger(ConformanceResourceServer.class);

    public static final String CONTEXT = "/resource";

    // The URL at which the suite containers reach the resource server
    public static final URI BASE_URI = URI.create("https://host.testcontainers.internal:8444");

    // The confidential client of a realm as which the resource server introspects the access tokens. Keycloak only
    // introspects the access tokens which have this client in their audience.
    public static final String CLIENT_ID = "conformance-resource-server";
    public static final String CLIENT_SECRET = "conformance-resource-server-secret";

    private static final String AUTHORIZATION = "Authorization";
    private static final String DPOP = "DPoP";
    private static final String BEARER = "Bearer";

    private static final Pattern RESOURCE_PATH = Pattern.compile(CONTEXT + "/([A-Za-z0-9_-]+)");

    // A resource server does not need to verify the issuer of the client's certificate, as the certificate only proves
    // the possession of the key the access token is bound to (RFC 8705, section 6.2)
    private static final TrustManager ANY_CLIENT_CERTIFICATE = new X509ExtendedTrustManager() {

        @Override
        public void checkClientTrusted(X509Certificate[] chain, String authType) {
        }

        @Override
        public void checkClientTrusted(X509Certificate[] chain, String authType, Socket socket) {
        }

        @Override
        public void checkClientTrusted(X509Certificate[] chain, String authType, SSLEngine engine) {
        }

        @Override
        public void checkServerTrusted(X509Certificate[] chain, String authType) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void checkServerTrusted(X509Certificate[] chain, String authType, Socket socket) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void checkServerTrusted(X509Certificate[] chain, String authType, SSLEngine engine) {
            throw new UnsupportedOperationException();
        }

        @Override
        public X509Certificate[] getAcceptedIssuers() {
            return new X509Certificate[0];
        }
    };

    private final URI externalBaseUri;
    private final TokenIntrospector introspector;
    private final DPoPProofValidator dPoPProofValidator;
    private final HttpsServer server;
    private final ExecutorService executor = Executors.newCachedThreadPool(runnable -> {
        Thread thread = new Thread(runnable, "conformance-resource-server");
        thread.setDaemon(true);
        return thread;
    });

    /**
     * Introspects an access token at the authorization server.
     */
    @FunctionalInterface
    public interface TokenIntrospector {

        /**
         * @return the token introspection response (RFC 7662, section 2.2)
         */
        JsonNode introspect(String realm, String accessToken) throws IOException;
    }

    /**
     * Starts the resource server on the port of {@link #BASE_URI}.
     *
     * @param keyStore the key and certificate of the TLS server
     */
    public ConformanceResourceServer(KeyStore keyStore, char[] keyStorePassword, TokenIntrospector introspector) {
        this(keyStore, keyStorePassword, introspector, BASE_URI.getPort(), BASE_URI, Clock.systemUTC());
    }

    /**
     * @param port the port to listen on, 0 for a free one
     * @param externalBaseUri the URL at which the clients reach the resource server, which they sign in their DPoP
     *        proofs, or {@code null} for the one of the port listened on
     */
    ConformanceResourceServer(KeyStore keyStore, char[] keyStorePassword, TokenIntrospector introspector, int port,
            URI externalBaseUri, Clock clock) {
        this.introspector = introspector;
        this.dPoPProofValidator = new DPoPProofValidator(clock);
        try {
            server = HttpsServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), port), 0);
            server.setHttpsConfigurator(httpsConfigurator(keyStore, keyStorePassword));
        } catch (Exception e) {
            executor.shutdownNow();
            throw new RuntimeException("Failed to start the conformance resource server", e);
        }
        this.externalBaseUri = externalBaseUri != null ? externalBaseUri
                : URI.create("https://localhost:" + server.getAddress().getPort());
        server.createContext(CONTEXT, this::handle);
        server.setExecutor(executor);
        server.start();
    }

    /**
     * The URL of the resource of a realm the conformance suite calls with the sender constrained access token.
     */
    public static String resourceUrl(String realm) {
        return BASE_URI + CONTEXT + "/" + realm;
    }

    public int getPort() {
        return server.getAddress().getPort();
    }

    @Override
    public void close() {
        server.stop(0);
        executor.shutdownNow();
    }

    // The TLS settings FAPI 2.0 requires, see ConformanceTls. A client certificate is requested but not required, as
    // only the certificate bound access tokens need one.
    private static HttpsConfigurator httpsConfigurator(KeyStore keyStore, char[] keyStorePassword) throws Exception {
        KeyManagerFactory keyManagerFactory = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        keyManagerFactory.init(keyStore, keyStorePassword);
        SSLContext sslContext = SSLContext.getInstance("TLS");
        sslContext.init(keyManagerFactory.getKeyManagers(), new TrustManager[] {ANY_CLIENT_CERTIFICATE}, null);
        return new HttpsConfigurator(sslContext) {

            @Override
            public void configure(HttpsParameters params) {
                SSLParameters sslParameters = getSSLContext().getDefaultSSLParameters();
                sslParameters.setProtocols(ConformanceTls.PROTOCOLS.split(","));
                sslParameters.setCipherSuites(ConformanceTls.BCP195_CIPHERS.split(","));
                sslParameters.setWantClientAuth(true);
                params.setSSLParameters(sslParameters);
            }
        };
    }

    private void handle(HttpExchange exchange) {
        try {
            respond(exchange);
        } catch (RuntimeException | Error e) {
            // The HTTP server leaves the connection open without a response when a handler throws an error, so the
            // client would wait for it forever
            exchange.close();
            throw e;
        }
    }

    private void respond(HttpExchange exchange) {
        String method = exchange.getRequestMethod();
        if (!"GET".equals(method) && !"POST".equals(method)) {
            HttpServerUtil.sendResponse(exchange, 405, Map.of("Allow", List.of("GET, POST")), (byte[]) null);
            return;
        }
        Matcher path = RESOURCE_PATH.matcher(exchange.getRequestURI().getPath());
        if (!path.matches()) {
            HttpServerUtil.sendResponse(exchange, 404, null, (byte[]) null);
            return;
        }
        int status;
        Map<String, List<String>> headers = null;
        byte[] body = null;
        boolean dPoP = false;
        try {
            Authorization authorization = authorization(exchange);
            dPoP = authorization.dPoP();
            JsonNode token = verifyAccessToken(exchange, path.group(1), authorization);
            body = JsonSerialization.writeValueAsBytes(Map.of(
                    "sub", token.path("sub").asText(),
                    "client_id", token.path("client_id").asText()));
            headers = Map.of("Content-Type", List.of("application/json"));
            status = 200;
        } catch (VerificationException e) {
            LOGGER.debug("Rejected the access token: " + e.getMessage());
            headers = Map.of("WWW-Authenticate", List.of((dPoP ? DPOP : BEARER) + " error=\"invalid_token\""));
            status = 401;
        } catch (IOException | RuntimeException e) {
            // Formatted upfront, as the test framework log filter replays buffered records without their parameters
            LOGGER.error("Failed to verify the access token: " + e);
            status = 500;
        }
        HttpServerUtil.sendResponse(exchange, status, headers, body);
    }

    private JsonNode verifyAccessToken(HttpExchange exchange, String realm, Authorization authorization)
            throws VerificationException, IOException {
        String proofKeyThumbprint = null;
        if (authorization.dPoP()) {
            List<String> proofs = exchange.getRequestHeaders().get(DPOP);
            if (proofs == null || proofs.size() != 1) {
                throw new VerificationException("Not exactly one DPoP proof");
            }
            proofKeyThumbprint = dPoPProofValidator.validate(proofs.get(0), exchange.getRequestMethod(),
                    externalBaseUri.resolve(exchange.getRequestURI().getRawPath()), authorization.token());
        }

        JsonNode token = introspector.introspect(realm, authorization.token());
        if (!token.path("active").asBoolean(false)) {
            throw new VerificationException("Access token not active");
        }

        String keyThumbprint = token.path("cnf").path("jkt").asText(null);
        String certificateThumbprint = token.path("cnf").path("x5t#S256").asText(null);
        if (keyThumbprint == null && certificateThumbprint == null) {
            throw new VerificationException("Access token not sender constrained");
        }
        if (keyThumbprint != null) {
            if (proofKeyThumbprint == null) {
                throw new VerificationException("DPoP bound access token without DPoP proof");
            }
            if (!sameThumbprint(keyThumbprint, proofKeyThumbprint)) {
                throw new VerificationException("Access token bound to another DPoP key");
            }
        } else if (authorization.dPoP()) {
            throw new VerificationException("Access token not DPoP bound");
        }
        if (certificateThumbprint != null) {
            X509Certificate certificate = clientCertificate(exchange);
            if (certificate == null) {
                throw new VerificationException("Certificate bound access token without client certificate");
            }
            if (!sameThumbprint(certificateThumbprint, thumbprint(certificate))) {
                throw new VerificationException("Access token bound to another client certificate");
            }
        }
        return token;
    }

    // The access token from the Authorization header, the only place FAPI 2.0 allows it in
    private static Authorization authorization(HttpExchange exchange) throws VerificationException {
        List<String> headers = exchange.getRequestHeaders().get(AUTHORIZATION);
        if (headers == null || headers.size() != 1) {
            throw new VerificationException("Not exactly one Authorization header");
        }
        String[] parts = headers.get(0).trim().split("\\s+");
        if (parts.length != 2) {
            throw new VerificationException("Malformed Authorization header");
        }
        // The authentication scheme is case-insensitive (RFC 9110, section 11.1)
        if (DPOP.equalsIgnoreCase(parts[0])) {
            return new Authorization(true, parts[1]);
        }
        if (BEARER.equalsIgnoreCase(parts[0])) {
            return new Authorization(false, parts[1]);
        }
        throw new VerificationException("Unsupported authentication scheme");
    }

    private static X509Certificate clientCertificate(HttpExchange exchange) {
        try {
            Certificate[] certificates = ((HttpsExchange) exchange).getSSLSession().getPeerCertificates();
            return certificates.length > 0 && certificates[0] instanceof X509Certificate certificate ? certificate : null;
        } catch (SSLPeerUnverifiedException e) {
            return null;
        }
    }

    // The SHA-256 thumbprint of a certificate an access token is bound to (RFC 8705, section 3.1)
    static String thumbprint(X509Certificate certificate) {
        try {
            return Base64Url.encode(DPoPProofValidator.sha256(certificate.getEncoded()));
        } catch (CertificateEncodingException e) {
            throw new IllegalArgumentException(e);
        }
    }

    private static boolean sameThumbprint(String expected, String actual) {
        return MessageDigest.isEqual(expected.getBytes(StandardCharsets.US_ASCII),
                actual.getBytes(StandardCharsets.US_ASCII));
    }

    private record Authorization(boolean dPoP, String token) {
    }
}
