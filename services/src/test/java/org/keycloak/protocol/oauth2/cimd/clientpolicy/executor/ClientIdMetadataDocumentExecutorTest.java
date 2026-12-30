package org.keycloak.protocol.oauth2.cimd.clientpolicy.executor;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Proxy;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiConsumer;

import com.sun.net.httpserver.HttpServer;

import org.apache.http.HttpHost;
import org.apache.http.client.methods.CloseableHttpResponse;
import org.apache.http.conn.ClientConnectionManager;
import org.apache.http.conn.DnsResolver;
import org.apache.http.impl.client.CloseableHttpClient;
import org.apache.http.params.HttpParams;
import org.apache.http.protocol.HttpContext;
import org.keycloak.Config;
import org.keycloak.common.Profile;
import org.keycloak.common.crypto.CryptoIntegration;
import org.keycloak.common.crypto.CryptoProvider;
import org.keycloak.connections.httpclient.HttpClientProvider;
import org.keycloak.http.HttpRequest;
import org.keycloak.http.simple.SimpleHttp;
import org.keycloak.http.simple.SimpleHttpResponse;
import org.keycloak.models.KeycloakSession;
import org.keycloak.representations.oidc.OIDCClientRepresentation;
import org.keycloak.services.clientpolicy.ClientPolicyException;
import org.keycloak.services.resteasy.HttpRequestImpl;
import org.keycloak.services.resteasy.ResteasyKeycloakSession;
import org.keycloak.services.resteasy.ResteasyKeycloakSessionFactory;

import org.jboss.resteasy.mock.MockHttpRequest;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Test;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public class ClientIdMetadataDocumentExecutorTest {

    private static final URI CLIENT_ID = URI.create("https://client.example.com/metadata");
    private static final URI REDIRECT_URI = URI.create("https://client.example.com/callback");

    private static KeycloakSession session;

    private ClientIdMetadataDocumentExecutor executor;
    private ClientIdMetadataDocumentExecutor.Configuration configuration;
    private OIDCClientRepresentation clientMetadata;

    @BeforeClass
    public static void beforeClass() throws Exception {
        HttpRequest httpRequest = new HttpRequestImpl(MockHttpRequest.create("GET", URI.create("https://keycloak.org/"), URI.create("https://keycloak.org")));
        Profile.defaults();
        CryptoIntegration.init(CryptoProvider.class.getClassLoader());
        ResteasyKeycloakSessionFactory sessionFactory = new ResteasyKeycloakSessionFactory();
        sessionFactory.init();
        session = new ResteasyKeycloakSession(sessionFactory);
        session.getContext().setHttpRequest(httpRequest);
    }

    @Before
    public void before() {
        // neither the http scheme nor a private-use address is allowed by default
        configuration = new ClientIdMetadataDocumentExecutor.Configuration();
        configuration.setTrustedDomains(List.of("client.example.com", "localhost", "127.0.0.1"));
        executor = new ClientIdMetadataDocumentExecutor(session, null);
        executor.setupConfiguration(configuration);

        clientMetadata = new OIDCClientRepresentation();
        clientMetadata.setClientId(CLIENT_ID.toString());
        clientMetadata.setRedirectUris(List.of(REDIRECT_URI.toString()));
    }

    @Test
    public void backchannelLogoutUriIsVerifiedAsServerRequestedUrl() throws Exception {
        assertVerifiedAsServerRequestedUrl(OIDCClientRepresentation::setBackchannelLogoutUri);
    }

    @Test
    public void backchannelClientNotificationEndpointIsVerifiedAsServerRequestedUrl() throws Exception {
        assertVerifiedAsServerRequestedUrl(OIDCClientRepresentation::setBackchannelClientNotificationEndpoint);
    }

    private void assertVerifiedAsServerRequestedUrl(BiConsumer<OIDCClientRepresentation, String> property) throws Exception {
        property.accept(clientMetadata, "http://127.0.0.1:19080/capture");
        assertRejected(AbstractClientIdMetadataDocumentExecutor.ERR_INVALID_SCHEME);

        property.accept(clientMetadata, "https://127.0.0.1:19080/capture");
        assertRejected(AbstractClientIdMetadataDocumentExecutor.ERR_NOTALLOWED_ADDRESS);

        // a trusted host that resolves to a loopback address
        property.accept(clientMetadata, "https://localhost/capture");
        assertRejected(AbstractClientIdMetadataDocumentExecutor.ERR_NOTALLOWED_ADDRESS);

        configuration.setAllowHttpScheme(true);
        configuration.setAllowPrivateUseAddresses(true);
        property.accept(clientMetadata, "http://127.0.0.1:19080/capture");
        executor.verifyClientMetadata(CLIENT_ID, REDIRECT_URI, clientMetadata);
    }

    @Test
    public void pinnedHttpClientConnectsToPinnedAddressAndPreservesHostHeader() throws Exception {
        AtomicInteger allowedHits = new AtomicInteger();
        AtomicInteger reboundHits = new AtomicInteger();
        AtomicReference<String> receivedHost = new AtomicReference<>();

        HttpServer allowedServer = startServer(InetAddress.getByName("127.0.0.1"), 0, allowedHits, receivedHost, "allowed");
        int port = allowedServer.getAddress().getPort();
        HttpServer reboundServer = startServer(InetAddress.getByName("127.0.0.2"), port, reboundHits, null, "rebound");
        try (CloseableHttpClient client = executor.createPinnedHttpClient(
                "cimd.attacker.example", new InetAddress[] { InetAddress.getByName("127.0.0.1") });
             SimpleHttpResponse response = SimpleHttp.create(client)
                     .doGet("http://cimd.attacker.example:" + port + "/client")
                     .asResponse()) {
            assertEquals(200, response.getStatus());
            assertEquals("allowed", response.asString());
            assertEquals("cimd.attacker.example:" + port, receivedHost.get());
            assertEquals(1, allowedHits.get());
            assertEquals(0, reboundHits.get());
        } finally {
            allowedServer.stop(0);
            reboundServer.stop(0);
        }

        DnsResolver resolver = AbstractClientIdMetadataDocumentExecutor.pinnedDnsResolver(
                "cimd.attacker.example", new InetAddress[] { InetAddress.getByName("203.0.113.10") });
        assertThrows(UnknownHostException.class, () -> resolver.resolve("other.example"));
    }

    @Test
    public void fetchClientMetadataResolvesOnceAndDoesNotFollowDnsRebind() throws Exception {
        AtomicInteger loopbackHits = new AtomicInteger();
        AtomicInteger resolveCalls = new AtomicInteger();
        AtomicInteger unpinnedClientCalls = new AtomicInteger();
        AtomicInteger pinnedClientCalls = new AtomicInteger();
        AtomicReference<String> pinnedHost = new AtomicReference<>();
        AtomicReference<InetAddress[]> pinnedAddresses = new AtomicReference<>();
        AtomicReference<String> executedTarget = new AtomicReference<>();
        AtomicReference<IOException> transportError = new AtomicReference<>();
        HttpServer loopbackServer = startServer(InetAddress.getByName("127.0.0.1"), 0, loopbackHits, null, "{}");
        int port = loopbackServer.getAddress().getPort();
        try {
            InetAddress publicIp = InetAddress.getByName("203.0.113.10");
            InetAddress loopbackIp = InetAddress.getByName("127.0.0.1");
            HttpClientProvider delegateProvider = session.getProvider(HttpClientProvider.class);
            HttpClientProvider instrumentedProvider = new HttpClientProvider() {
                @Override
                public CloseableHttpClient getHttpClient() {
                    unpinnedClientCalls.incrementAndGet();
                    throw new AssertionError("Unpinned session HttpClient must not be used when private addresses are disallowed");
                }

                @Override
                public CloseableHttpClient createPinnedHttpClient(String expectedHost, InetAddress[] addresses) {
                    pinnedClientCalls.incrementAndGet();
                    pinnedHost.set(expectedHost);
                    pinnedAddresses.set(addresses.clone());
                    CloseableHttpClient delegateClient = delegateProvider.createPinnedHttpClient(expectedHost, addresses);
                    return new CloseableHttpClient() {
                        @Override
                        protected CloseableHttpResponse doExecute(HttpHost target, org.apache.http.HttpRequest request, HttpContext context) throws IOException {
                            executedTarget.set(target.toHostString());
                            try {
                                return delegateClient.execute(target, request, context);
                            } catch (IOException e) {
                                transportError.set(e);
                                throw e;
                            }
                        }

                        @Override
                        public void close() throws IOException {
                            delegateClient.close();
                        }

                        @Override
                        @SuppressWarnings("deprecation")
                        public HttpParams getParams() {
                            return delegateClient.getParams();
                        }

                        @Override
                        @SuppressWarnings("deprecation")
                        public ClientConnectionManager getConnectionManager() {
                            return delegateClient.getConnectionManager();
                        }
                    };
                }

                @Override
                public int postText(String uri, String text) throws IOException {
                    return delegateProvider.postText(uri, text);
                }

                @Override
                public String getString(String uri) throws IOException {
                    return delegateProvider.getString(uri);
                }

                @Override
                public InputStream getInputStream(String uri) throws IOException {
                    return delegateProvider.getInputStream(uri);
                }

                @Override
                public long getMaxConsumedResponseSize() {
                    return delegateProvider.getMaxConsumedResponseSize();
                }

                @Override
                public void close() {
                }
            };
            KeycloakSession instrumentedSession = sessionWithHttpClientProvider(instrumentedProvider);
            ClientIdMetadataDocumentExecutor rebindingExecutor = executorWithResolver(instrumentedSession, host ->
                    new InetAddress[] { resolveCalls.getAndIncrement() == 0 ? publicIp : loopbackIp });
            rebindingExecutor.getConfiguration().setAllowHttpScheme(true);

            ClientPolicyException e = assertThrows(ClientPolicyException.class,
                    () -> rebindingExecutor.fetchClientMetadata(
                            URI.create("http://cimd.attacker.example:" + port + "/client"), false, null));
            assertEquals(AbstractClientIdMetadataDocumentExecutor.ERR_METADATA_FETCH_FAILED, e.getErrorDetail());
            assertEquals(1, resolveCalls.get());
            assertEquals(0, unpinnedClientCalls.get());
            assertEquals(1, pinnedClientCalls.get());
            assertEquals("cimd.attacker.example", pinnedHost.get());
            assertArrayEquals(new InetAddress[] { publicIp }, pinnedAddresses.get());
            assertEquals("cimd.attacker.example:" + port, executedTarget.get());
            assertNotNull("Expected pinned transport to attempt connection", transportError.get());
            assertTrue("Expected transport failure to target pinned address 203.0.113.10, got: " + transportError.get().getMessage(),
                    transportError.get().getMessage().contains("203.0.113.10"));
            assertEquals(0, loopbackHits.get());
        } finally {
            loopbackServer.stop(0);
        }
    }

    @Test
    public void fetchClientMetadataRejectsPrivateAndMixedAddressesWithoutConnecting() throws Exception {
        AtomicInteger loopbackHits = new AtomicInteger();
        HttpServer loopbackServer = startServer(InetAddress.getByName("127.0.0.1"), 0, loopbackHits, null, "{}");
        int port = loopbackServer.getAddress().getPort();
        try {
            InetAddress publicIp = InetAddress.getByName("203.0.113.10");
            InetAddress loopbackIp = InetAddress.getByName("127.0.0.1");

            ClientIdMetadataDocumentExecutor privateOnly = executorWithResolver(host -> new InetAddress[] { loopbackIp });
            privateOnly.getConfiguration().setAllowHttpScheme(true);
            ClientPolicyException e1 = assertThrows(ClientPolicyException.class,
                    () -> privateOnly.fetchClientMetadata(
                            URI.create("http://cimd.attacker.example:" + port + "/client"), false, null));
            assertEquals(AbstractClientIdMetadataDocumentExecutor.ERR_NOTALLOWED_ADDRESS, e1.getErrorDetail());

            ClientIdMetadataDocumentExecutor mixed = executorWithResolver(host -> new InetAddress[] { publicIp, loopbackIp });
            mixed.getConfiguration().setAllowHttpScheme(true);
            ClientPolicyException e2 = assertThrows(ClientPolicyException.class,
                    () -> mixed.fetchClientMetadata(
                            URI.create("http://cimd.attacker.example:" + port + "/client"), false, null));
            assertEquals(AbstractClientIdMetadataDocumentExecutor.ERR_NOTALLOWED_ADDRESS, e2.getErrorDetail());

            ClientIdMetadataDocumentExecutor unresolved = executorWithResolver(host -> {
                throw new UnknownHostException(host);
            });
            unresolved.getConfiguration().setAllowHttpScheme(true);
            ClientPolicyException e3 = assertThrows(ClientPolicyException.class,
                    () -> unresolved.fetchClientMetadata(
                            URI.create("http://cimd.attacker.example:" + port + "/client"), false, null));
            assertEquals(AbstractClientIdMetadataDocumentExecutor.ERR_HOST_UNRESOLVED, e3.getErrorDetail());

            assertEquals(0, loopbackHits.get());
        } finally {
            loopbackServer.stop(0);
        }
    }

    private ClientIdMetadataDocumentExecutor executorWithResolver(HostResolver resolver) {
        return executorWithResolver(session, resolver);
    }

    private ClientIdMetadataDocumentExecutor executorWithResolver(KeycloakSession targetSession, HostResolver resolver) {
        ClientIdMetadataDocumentExecutor.Configuration cfg = new ClientIdMetadataDocumentExecutor.Configuration();
        cfg.setTrustedDomains(List.of("cimd.attacker.example"));
        ClientIdMetadataDocumentExecutorFactoryProviderConfig providerConfig =
                new ClientIdMetadataDocumentExecutorFactoryProviderConfig(Config.scope("cimd-test"));
        ClientIdMetadataDocumentExecutor exec = new ClientIdMetadataDocumentExecutor(targetSession, providerConfig) {
            @Override
            InetAddress[] resolveHost(String host) throws UnknownHostException {
                return resolver.resolve(host);
            }
        };
        exec.setupConfiguration(cfg);
        return exec;
    }

    private static KeycloakSession sessionWithHttpClientProvider(HttpClientProvider provider) {
        return (KeycloakSession) Proxy.newProxyInstance(
                KeycloakSession.class.getClassLoader(),
                new Class<?>[] { KeycloakSession.class },
                (proxy, method, args) -> {
                    if ("getProvider".equals(method.getName()) && args != null && args.length == 1
                            && HttpClientProvider.class.equals(args[0])) {
                        return provider;
                    }
                    return method.invoke(session, args);
                });
    }

    @FunctionalInterface
    private interface HostResolver {
        InetAddress[] resolve(String host) throws UnknownHostException;
    }

    private static HttpServer startServer(InetAddress bindAddress, int port, AtomicInteger hits,
                                          AtomicReference<String> receivedHost, String body) throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress(bindAddress, port), 0);
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        server.createContext("/client", exchange -> {
            hits.incrementAndGet();
            if (receivedHost != null) {
                receivedHost.set(exchange.getRequestHeaders().getFirst("Host"));
            }
            exchange.sendResponseHeaders(200, bytes.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(bytes);
            }
        });
        server.start();
        return server;
    }

    private void assertRejected(String errorDetail) {
        ClientPolicyException e = assertThrows(ClientPolicyException.class,
                () -> executor.verifyClientMetadata(CLIENT_ID, REDIRECT_URI, clientMetadata));
        assertEquals(errorDetail, e.getErrorDetail());
    }
}
