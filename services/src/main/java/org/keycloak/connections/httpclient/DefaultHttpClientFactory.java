/*
 * Copyright 2016 Red Hat, Inc. and/or its affiliates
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

package org.keycloak.connections.httpclient;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.Socket;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.UnknownHostException;
import java.security.KeyStore;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import javax.net.ssl.HostnameVerifier;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLException;

import org.keycloak.Config;
import org.keycloak.common.Profile;
import org.keycloak.common.util.EnvUtil;
import org.keycloak.common.util.KeystoreUtil;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.KeycloakSessionFactory;
import org.keycloak.provider.EnvironmentDependentProviderFactory;
import org.keycloak.provider.ProviderConfigProperty;
import org.keycloak.provider.ProviderConfigurationBuilder;
import org.keycloak.truststore.TruststoreProvider;

import org.apache.http.HttpEntity;
import org.apache.http.HttpHost;
import org.apache.http.HttpRequest;
import org.apache.http.auth.AuthScope;
import org.apache.http.auth.UsernamePasswordCredentials;
import org.apache.http.client.CredentialsProvider;
import org.apache.http.client.entity.EntityBuilder;
import org.apache.http.client.methods.CloseableHttpResponse;
import org.apache.http.client.methods.HttpGet;
import org.apache.http.client.methods.HttpPost;
import org.apache.http.client.methods.HttpRequestWrapper;
import org.apache.http.client.methods.HttpUriRequest;
import org.apache.http.client.protocol.HttpClientContext;
import org.apache.http.client.utils.URIUtils;
import org.apache.http.conn.ClientConnectionManager;
import org.apache.http.conn.DnsResolver;
import org.apache.http.conn.ssl.SSLConnectionSocketFactory;
import org.apache.http.entity.ContentType;
import org.apache.http.impl.client.AbstractResponseHandler;
import org.apache.http.impl.client.BasicCredentialsProvider;
import org.apache.http.impl.client.BasicResponseHandler;
import org.apache.http.impl.client.CloseableHttpClient;
import org.apache.http.impl.conn.DefaultRoutePlanner;
import org.apache.http.impl.conn.DefaultSchemePortResolver;
import org.apache.http.params.HttpParams;
import org.apache.http.protocol.HTTP;
import org.apache.http.protocol.HttpContext;
import org.apache.http.util.EntityUtils;
import org.checkerframework.checker.calledmethods.qual.EnsuresCalledMethods;
import org.checkerframework.checker.mustcall.qual.CreatesMustCallFor;
import org.checkerframework.checker.mustcall.qual.MustCall;
import org.checkerframework.checker.mustcall.qual.NotOwning;
import org.checkerframework.checker.mustcall.qual.Owning;
import org.jboss.logging.Logger;

import static org.keycloak.utils.StringUtil.isBlank;

/**
 * The default {@link HttpClientFactory} for {@link HttpClientProvider HttpClientProvider's} used by Keycloak for outbound HTTP calls.
 * <p>
 * Example for Quarkus configuration:
 * <p>
 * {@code
 * spi-connections-http-client-default-connection-pool-size=10
 * }
 * @author <a href="mailto:sthorger@redhat.com">Stian Thorgersen</a>
 */
@MustCall("close")
public class DefaultHttpClientFactory implements HttpClientFactory, EnvironmentDependentProviderFactory {

    private static final Logger logger = Logger.getLogger(DefaultHttpClientFactory.class);
    private static final String configScope = "keycloak.connectionsHttpClient.default.";

    private static final String HTTPS_PROXY = "https_proxy";
    private static final String HTTP_PROXY = "http_proxy";
    private static final String NO_PROXY = "no_proxy";
    public static final String MAX_CONSUMED_RESPONSE_SIZE = "max-consumed-response-size";
    public static final String ALLOW_REDIRECTS = "allow-redirects";

    @Owning private volatile CloseableHttpClient httpClient;
    private Config.Scope config;

    private BasicResponseHandler stringResponseHandler;

    private final InputStreamResponseHandler inputStreamResponseHandler = new InputStreamResponseHandler();
    private long maxConsumedResponseSize;

    // Resource types in generic arguments are unsupported (manual section 8.10); the caller owns the returned stream.
    @SuppressWarnings("type.argument")
    private static class InputStreamResponseHandler extends AbstractResponseHandler<InputStream> {

        @Override
        public InputStream handleEntity(HttpEntity entity) throws IOException {
            return entity.getContent();
        }

    }

    @Override
    public HttpClientProvider create(KeycloakSession session) {
        lazyInit(session);

        return new HttpClientProvider() {
            @Override
            public @NotOwning CloseableHttpClient getHttpClient() {
                return httpClient;
            }

            @Override
            public void close() {

            }

            @Override
            public int postText(String uri, String text) throws IOException {
                HttpPost request = new HttpPost(uri);
                request.setEntity(EntityBuilder.create().setText(text).setContentType(ContentType.TEXT_PLAIN).build());
                try (CloseableHttpResponse response = httpClient.execute(request)) {
                    try {
                        return response.getStatusLine().getStatusCode();
                    } finally {
                        EntityUtils.consumeQuietly(response.getEntity());
                    }
                } catch (Throwable t) {
                    logger.warn(t.getMessage(), t);
                    throw t;
                }
            }

            @Override
            public String getString(String uri) throws IOException {
                HttpGet request = new HttpGet(uri);
                try (CloseableHttpResponse response = httpClient.execute(request)) {
                    String body = stringResponseHandler.handleResponse(response);
                    if (body == null) {
                        throw new IOException("No content returned from HTTP call");
                    }
                    return body;
                }
            }

            @Override
            public InputStream getInputStream(String uri) throws IOException {
                HttpGet request = new HttpGet(uri);
                CloseableHttpResponse response = httpClient.execute(request);
                try {
                    InputStream body = inputStreamResponseHandler.handleResponse(response);
                    if (body == null) {
                        throw new IOException("No content returned from HTTP call");
                    }
                    return new FilterInputStream(body) {
                        @Override
                        public void close() throws IOException {
                            try (response) {
                                super.close();
                            }
                        }
                    };
                } catch (IOException | RuntimeException | Error e) {
                    try (response) {
                        throw e;
                    }
                }
            }

            @Override
            public long getMaxConsumedResponseSize() {
                return maxConsumedResponseSize;
            }

            @Override
            public @Owning CloseableHttpClient createPinnedHttpClient(String expectedHost, InetAddress[] pinnedAddresses) {
                return DefaultHttpClientFactory.this.createPinnedHttpClient(session, expectedHost, pinnedAddresses);
            }
        };
    }

    @Override
    @EnsuresCalledMethods(value = "httpClient", methods = "close")
    public void close() {
        try {
            if (httpClient != null) {
                httpClient.close();
            }
        } catch (IOException ignored) {

        }
    }

    @Override
    public String getId() {
        return "default";
    }

    @Override
    public void init(Config.Scope config) {
        this.config = config;
    }

    @CreatesMustCallFor("this")
    private void lazyInit(KeycloakSession session) {
        if (httpClient == null) {
            synchronized(this) {
                if (httpClient == null) {
                    long establishConnectionTimeout = config.getLong("establish-connection-timeout-millis", -1L);
                    int maxPooledPerRoute = config.getInt("max-pooled-per-route", 64);
                    int connectionPoolSize = config.getInt("connection-pool-size", 128);
                    long connectionTTL = config.getLong("connection-ttl-millis", -1L);
                    long maxConnectionIdleTime = config.getLong("max-connection-idle-time-millis", 900000L);
                    boolean reuseConnections = getBooleanConfigWithSysPropFallback("reuse-connections", true);
                    boolean allowRedirects = config.getBoolean(ALLOW_REDIRECTS, false);

                    HttpClientBuilder builder = newHttpClientBuilder(session);
                    configureBuilder(session, builder, resolveProxyMappings(), establishConnectionTimeout,
                            connectionTTL, maxConnectionIdleTime, connectionPoolSize, maxPooledPerRoute,
                            reuseConnections, allowRedirects);

                    // Configure retry behavior
                    configureRetries(builder);

                    httpClient = builder.build();
                }
            }
        }
    }

    private ProxyMappings resolveProxyMappings() {
        // optionally configure proxy mappings
        // direct SPI config (e.g. via standalone.xml) takes precedence over env vars
        // lower case env vars take precedence over upper case env vars
        ProxyMappings proxyMappings = ProxyMappings.valueOf(config.getArray("proxy-mappings"));
        if (proxyMappings == null || proxyMappings.isEmpty()) {
            logger.debug("Trying to use proxy mapping from env vars");
            String httpProxy = getEnvVarValue(HTTPS_PROXY);
            if (isBlank(httpProxy)) {
                httpProxy = getEnvVarValue(HTTP_PROXY);
            }
            String noProxy = getEnvVarValue(NO_PROXY);

            logger.debugf("httpProxy: %s, noProxy: %s", httpProxy, noProxy);
            proxyMappings = ProxyMappings.withFixedProxyMapping(httpProxy, noProxy);
        }
        return proxyMappings;
    }

    private void configureBuilder(KeycloakSession session, HttpClientBuilder builder, ProxyMappings proxyMappings,
                                  long establishConnectionTimeout, long connectionTTL, long maxConnectionIdleTime,
                                  int connectionPoolSize, int maxPooledPerRoute, boolean reuseConnections,
                                  boolean allowRedirects) {
        long socketTimeout = config.getLong("socket-timeout-millis", 5000L);
        long connectionRequestTimeout = config.getLong("connection-request-timeout-millis", HttpClientBuilder.DEFAULT_CONNECTION_REQUEST_TIMEOUT_MILLIS);
        boolean disableCookies = config.getBoolean("disable-cookies", true);
        String clientKeystore = config.get("client-keystore");
        String clientKeystorePassword = config.get("client-keystore-password");
        String clientPrivateKeyPassword = config.get("client-key-password");
        boolean disableTrustManager = config.getBoolean("disable-trust-manager", false);
        boolean expectContinueEnabled = getBooleanConfigWithSysPropFallback("expect-continue-enabled", false);

        builder.socketTimeout(socketTimeout, TimeUnit.MILLISECONDS)
                .establishConnectionTimeout(establishConnectionTimeout, TimeUnit.MILLISECONDS)
                .connectionRequestTimeout(connectionRequestTimeout, TimeUnit.MILLISECONDS)
                .maxPooledPerRoute(maxPooledPerRoute)
                .connectionPoolSize(connectionPoolSize)
                .connectionTTL(connectionTTL, TimeUnit.MILLISECONDS)
                .maxConnectionIdleTime(maxConnectionIdleTime, TimeUnit.MILLISECONDS)
                .disableCookies(disableCookies)
                .proxyMappings(proxyMappings)
                .expectContinueEnabled(expectContinueEnabled)
                .reuseConnections(reuseConnections);

        TruststoreProvider truststoreProvider = session.getProvider(TruststoreProvider.class);
        boolean disableTruststoreProvider = truststoreProvider == null || truststoreProvider.getTruststore() == null;

        if (disableTruststoreProvider) {
            logger.warn("TruststoreProvider is disabled");
        } else {
            builder.hostnameVerification(truststoreProvider.getPolicy());
            try {
                builder.trustStore(truststoreProvider.getTruststore());
            } catch (Exception e) {
                throw new RuntimeException("Failed to load truststore", e);
            }
        }

        if (disableTrustManager) {
            logger.warn("TrustManager is disabled");
            builder.disableTrustManager();
        }

        if (!allowRedirects) {
            builder.disableRedirectHandling();
        }

        if (clientKeystore != null) {
            clientKeystore = EnvUtil.replace(clientKeystore);
            try {
                KeyStore clientCertKeystore = KeystoreUtil.loadKeyStore(clientKeystore, clientKeystorePassword);
                builder.keyStore(clientCertKeystore, clientPrivateKeyPassword);
            } catch (Exception e) {
                throw new RuntimeException("Failed to load keystore", e);
            }
        }
    }

    private CloseableHttpClient createPinnedHttpClient(KeycloakSession session, String expectedHost, InetAddress[] pinnedAddresses) {
        if (isBlank(expectedHost)) {
            throw new IllegalArgumentException("expectedHost must not be blank");
        }
        if (pinnedAddresses == null || pinnedAddresses.length == 0) {
            throw new IllegalArgumentException("pinnedAddresses must not be empty");
        }

        String normalizedExpected = stripIpv6Brackets(expectedHost);
        InetAddress[] allowed = pinnedAddresses.clone();
        ProxyMappings proxyMappings = resolveProxyMappings();
        ProxyMappings.ProxyMapping proxyMapping = proxyMappings != null ? proxyMappings.getProxyFor(normalizedExpected) : null;
        HttpHost proxyHost = proxyMapping != null ? proxyMapping.getProxyHost() : null;
        UsernamePasswordCredentials proxyCredentials = proxyMapping != null ? proxyMapping.getProxyCredentials() : null;

        HttpClientBuilder builder = newHttpClientBuilder(session);
        if (proxyHost != null) {
            Set<String> pinnedIpSet = Arrays.stream(allowed)
                    .map(InetAddress::getHostAddress)
                    .collect(Collectors.toSet());
            org.apache.http.impl.client.HttpClientBuilder existingApacheBuilder = builder.getApacheHttpClientBuilder();
            builder = new HttpClientBuilder(existingApacheBuilder) {
                @Override
                protected SSLConnectionSocketFactory createSSLSocketFactory(SSLContext sslContext, HostnameVerifier verifier) {
                    return new SSLConnectionSocketFactory(sslContext, verifier) {
                        @Override
                        public Socket createLayeredSocket(Socket socket, String target, int port, HttpContext context) throws IOException {
                            String sniAndVerifyHost = pinnedIpSet.contains(stripIpv6Brackets(target)) ? normalizedExpected : target;
                            return super.createLayeredSocket(socket, sniAndVerifyHost, port, context);
                        }
                    };
                }
            };
        }

        org.apache.http.impl.client.HttpClientBuilder apacheBuilder = builder.getApacheHttpClientBuilder();
        if (proxyHost != null) {
            String normalizedProxyHost = stripIpv6Brackets(proxyHost.getHostName());
            apacheBuilder.setDnsResolver(host -> {
                String normalizedHost = stripIpv6Brackets(host);
                if (normalizedExpected.equalsIgnoreCase(normalizedHost)) {
                    return allowed.clone();
                }
                if (normalizedProxyHost.equalsIgnoreCase(normalizedHost)) {
                    return InetAddress.getAllByName(host);
                }
                throw new UnknownHostException("Unexpected host during pinned metadata fetch: " + host);
            });
            apacheBuilder.setRoutePlanner(new DefaultRoutePlanner(DefaultSchemePortResolver.INSTANCE) {
                @Override
                protected HttpHost determineProxy(HttpHost target, HttpRequest request, HttpContext context) {
                    if (proxyCredentials != null) {
                        CredentialsProvider credsProvider = new BasicCredentialsProvider();
                        credsProvider.setCredentials(new AuthScope(proxyHost.getHostName(), proxyHost.getPort()), proxyCredentials);
                        context.setAttribute(HttpClientContext.CREDS_PROVIDER, credsProvider);
                    }
                    return proxyHost;
                }
            });
        } else {
            apacheBuilder.setDnsResolver(pinnedDnsResolver(normalizedExpected, allowed));
        }

        long establishConnectionTimeout = config.getLong("establish-connection-timeout-millis", 5000L);
        configureBuilder(session, builder, null, establishConnectionTimeout,
                -1L, 0L, 1, 1, false, false);
        configureRetries(builder);

        CloseableHttpClient client = builder.build();
        return proxyHost != null ? new PinnedProxiedHttpClient(client, normalizedExpected, allowed) : client;
    }

    private static DnsResolver pinnedDnsResolver(String normalizedExpected, InetAddress[] allowed) {
        return host -> {
            if (!normalizedExpected.equalsIgnoreCase(stripIpv6Brackets(host))) {
                throw new UnknownHostException("Unexpected host during pinned metadata fetch: " + host);
            }
            return allowed.clone();
        };
    }

    private static String stripIpv6Brackets(String host) {
        if (host != null && host.length() >= 2 && host.charAt(0) == '[' && host.charAt(host.length() - 1) == ']') {
            return host.substring(1, host.length() - 1);
        }
        return host;
    }

    private static final class PinnedProxiedHttpClient extends CloseableHttpClient {

        private final CloseableHttpClient delegate;
        private final String normalizedExpected;
        private final InetAddress[] pinnedAddresses;

        private PinnedProxiedHttpClient(CloseableHttpClient delegate, String normalizedExpected, InetAddress[] pinnedAddresses) {
            this.delegate = delegate;
            this.normalizedExpected = normalizedExpected;
            this.pinnedAddresses = pinnedAddresses;
        }

        @Override
        protected CloseableHttpResponse doExecute(HttpHost target, HttpRequest request, HttpContext context) throws IOException {
            if (target == null || !normalizedExpected.equalsIgnoreCase(stripIpv6Brackets(target.getHostName()))) {
                String actualHost = target != null ? target.getHostName() : null;
                throw new UnknownHostException("Unexpected host during pinned metadata fetch: " + actualHost);
            }

            String scheme = target.getSchemeName() != null ? target.getSchemeName() : "http";
            int port = target.getPort() > 0 ? target.getPort() : ("https".equalsIgnoreCase(scheme) ? 443 : 80);
            String hostHeader = buildHostHeader(normalizedExpected, port, scheme);
            IOException lastFailure = null;

            for (InetAddress address : pinnedAddresses) {
                HttpHost pinnedTarget = new HttpHost(formatHostLiteral(address.getHostAddress()), port, scheme);
                HttpRequestWrapper wrapped = HttpRequestWrapper.wrap(request, pinnedTarget);
                if (request instanceof HttpUriRequest uriRequest && uriRequest.getURI() != null) {
                    try {
                        wrapped.setURI(URIUtils.rewriteURI(uriRequest.getURI(), pinnedTarget));
                    } catch (URISyntaxException e) {
                        throw new IOException("Failed to rewrite URI to pinned target address", e);
                    }
                }
                if (!wrapped.containsHeader(HTTP.TARGET_HOST)) {
                    wrapped.setHeader(HTTP.TARGET_HOST, hostHeader);
                }
                try {
                    return delegate.execute(pinnedTarget, wrapped, context);
                } catch (SSLException e) {
                    throw e;
                } catch (IOException e) {
                    lastFailure = e;
                }
            }
            throw lastFailure;
        }

        private static String formatHostLiteral(String host) {
            return host.contains(":") && !host.startsWith("[") ? "[" + host + "]" : host;
        }

        private static String buildHostHeader(String expectedHost, int port, String scheme) {
            String host = formatHostLiteral(expectedHost);
            boolean defaultPort = ("http".equalsIgnoreCase(scheme) && port == 80)
                    || ("https".equalsIgnoreCase(scheme) && port == 443);
            return defaultPort ? host : host + ":" + port;
        }

        @Override
        public void close() throws IOException {
            delegate.close();
        }

        @Override
        @SuppressWarnings("deprecation")
        public HttpParams getParams() {
            return delegate.getParams();
        }

        @Override
        @SuppressWarnings("deprecation")
        public ClientConnectionManager getConnectionManager() {
            return delegate.getConnectionManager();
        }
    }

    /**
     * Configures retry behavior for the HTTP client builder.
     * Applies server-wide retry configuration if enabled.
     *
     * @param builder The HTTP client builder to configure
     */
    private void configureRetries(HttpClientBuilder builder) {
        int maxRetries = config.getInt("max-retries", 0);
        if (maxRetries <= 0) {
            return; // Retries disabled
        }
        // Always enable request-sent retries for common requests (e.g., GET, POST)
        long initialBackoffMillis = config.getLong("initial-backoff-millis", 1000L);
        String backoffMultiplierStr = config.get("backoff-multiplier", "2.0");
        double backoffMultiplier = Double.parseDouble(backoffMultiplierStr);
        boolean useJitter = config.getBoolean("use-jitter", true);
        String jitterFactorStr = config.get("jitter-factor", "0.5");
        double jitterFactor = Double.parseDouble(jitterFactorStr);

        builder.getApacheHttpClientBuilder().setRetryHandler(
                new org.apache.http.impl.client.DefaultHttpRequestRetryHandler(maxRetries, true) {
                    @Override
                    public boolean retryRequest(IOException exception, int executionCount,
                            org.apache.http.protocol.HttpContext context) {
                        boolean shouldRetry = super.retryRequest(exception, executionCount, context);
                        if (shouldRetry) {
                            try {
                                long baseDelay = initialBackoffMillis *
                                        (long)Math.pow(backoffMultiplier, executionCount - 1);
                                long delay = baseDelay;
                                if (useJitter) {
                                    double jitter = 1.0 - jitterFactor +
                                            (Math.random() * jitterFactor * 2.0);
                                    delay = (long)(baseDelay * jitter);
                                }
                                Thread.sleep(delay);
                            } catch (InterruptedException e) {
                                Thread.currentThread().interrupt();
                            }
                        }
                        return shouldRetry;
                    }
                });
    }

    /**
     * @deprecated use {@link #newHttpClientBuilder(KeycloakSession)}
     */
    @Deprecated(since = "26.6.0")
    protected HttpClientBuilder newHttpClientBuilder() {
        return new HttpClientBuilder();
    }

    protected HttpClientBuilder newHttpClientBuilder(KeycloakSession session) {
        return newHttpClientBuilder();
    }

    @Override
    public void postInit(KeycloakSessionFactory factory) {
        maxConsumedResponseSize = config.getLong(MAX_CONSUMED_RESPONSE_SIZE, HttpClientProvider.DEFAULT_MAX_CONSUMED_RESPONSE_SIZE);
        stringResponseHandler = new SafeBasicResponseHandler(maxConsumedResponseSize);
    }

    @Override
    public List<ProviderConfigProperty> getConfigMetadata() {
        return ProviderConfigurationBuilder.create()
                .property()
                .name("socket-timeout-millis")
                .type("long")
                .helpText("Socket inactivity timeout.")
                .defaultValue(5000L)
                .add()
                .property()
                .name("establish-connection-timeout-millis")
                .type("long")
                .helpText("Timeout when making an initial socket connection. Only effective if less than the connection-request-timeout-millis.")
                .defaultValue(-1L)
                .add()
                .property()
                .name("connection-request-timeout-millis")
                .type("long")
                .helpText("Timeout when trying to obtain any connection, new or pooled.")
                .defaultValue(HttpClientBuilder.DEFAULT_CONNECTION_REQUEST_TIMEOUT_MILLIS)
                .add()
                .property()
                .name("max-pooled-per-route")
                .type("int")
                .helpText("Assigns maximum connection per route value.")
                .defaultValue(64)
                .add()
                .property()
                .name("connection-pool-size")
                .type("int")
                .helpText("Assigns maximum total connection value.")
                .add()
                .property()
                .name("connection-ttl-millis")
                .type("long")
                .helpText("Sets maximum time, in milliseconds, to live for persistent connections.")
                .defaultValue(-1L)
                .add()
                .property()
                .name("reuse-connections")
                .type("boolean")
                .helpText("If connections should be reused.")
                .defaultValue(true)
                .add()
                .property()
                .name("max-connection-idle-time-millis")
                .type("long")
                .helpText("Sets the time, in milliseconds, for evicting idle connections from the pool.")
                .defaultValue(900000)
                .add()
                .property()
                .name("disable-cookies")
                .type("boolean")
                .helpText("Disables state (cookie) management.")
                .defaultValue(true)
                .add()
                .property()
                .name("client-keystore")
                .type("string")
                .helpText("The file path of the key store from where the key material is going to be read from to set-up TLS connections.")
                .add()
                .property()
                .name("client-keystore-password")
                .type("string")
                .helpText("The key store password.")
                .add()
                .property()
                .name("client-key-password")
                .type("string")
                .helpText("The key password.")
                .defaultValue(-1L)
                .add()
                .property()
                .name("disable-trust-manager")
                .type("boolean")
                .helpText("Disable trust management and hostname verification. NOTE this is a security hole, so only set this option if you cannot or do not want to verify the identity of the host you are communicating with.")
                .defaultValue(false)
                .add()
                .property()
                .name("proxy-mappings")
                .type("string")
                .helpText("Denotes the combination of a regex based hostname pattern and a proxy-uri in the form of hostnamePattern;proxyUri.")
                .add()
                .property()
                .name(MAX_CONSUMED_RESPONSE_SIZE)
                .type("long")
                .helpText("Maximum size of a response consumed by the client (to prevent denial of service)")
                .defaultValue(HttpClientProvider.DEFAULT_MAX_CONSUMED_RESPONSE_SIZE)
                .add()
                .property()
                .name(ALLOW_REDIRECTS)
                .type("boolean")
                .helpText("Whether to allow following HTTP redirects. Default: false. This option is deprecated, only provided for backwards compatibility, and will be removed in a future release.")
                .defaultValue(false)
                .add()
                .property()
                .name("max-retries")
                .type("int")
                .helpText("Maximum number of retry attempts for all outgoing HTTP requests. Set to 0 to disable retries (default).")
                .defaultValue(0)
                .add()
                .property()
                .name("initial-backoff-millis")
                .type("long")
                .helpText("Initial backoff time in milliseconds before the first retry attempt.")
                .defaultValue(1000L)
                .add()
                .property()
                .name("backoff-multiplier")
                .type("string")
                .helpText(
                        "Multiplier for exponential backoff between retry attempts. For example, with an initial backoff of 1000ms and a multiplier of 2.0, the retry delays would be: 1000ms, 2000ms, 4000ms, etc.")
                .defaultValue("2.0")
                .add()
                .property()
                .name("use-jitter")
                .type("boolean")
                .helpText(
                        "Whether to apply jitter to backoff times to prevent synchronized retry storms when multiple clients are retrying at the same time.")
                .defaultValue(true)
                .add()
                .property()
                .name("jitter-factor")
                .type("string")
                .helpText(
                        "Jitter factor to apply to backoff times. A value of 0.5 means the actual backoff time will be between 50% and 150% of the calculated exponential backoff time.")
                .defaultValue("0.5")
                .add()
                .build();
    }

    @Override
    public boolean isSupported(Config.Scope config) {
        return Profile.isFeatureEnabled(Profile.Feature.HTTP_CLIENT);
    }

    private boolean getBooleanConfigWithSysPropFallback(String key, boolean defaultValue) {
        Boolean value = config.getBoolean(key);
        if (value == null) {
            String s = System.getProperty(configScope + key);
            if (s != null) {
                value = Boolean.parseBoolean(s);
            }
        }
        return value != null ? value : defaultValue;
    }

    private String getEnvVarValue(String name) {
        String value = System.getenv(name.toLowerCase());
        if (isBlank(value)) {
            value = System.getenv(name.toUpperCase());
        }
        return value;
    }

    // For testing purposes
    public Config.Scope getConfig() {
        return config;
    }
}
