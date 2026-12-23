/*
 * Copyright 2019 Red Hat, Inc. and/or its affiliates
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

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.security.cert.Certificate;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import javax.net.ssl.ExtendedSSLSession;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SNIHostName;
import javax.net.ssl.SNIServerName;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLPeerUnverifiedException;
import javax.net.ssl.SSLServerSocket;
import javax.net.ssl.SSLSocket;

import org.keycloak.common.enums.HostnameVerificationPolicy;
import org.keycloak.models.KeycloakSession;
import org.keycloak.services.resteasy.ResteasyKeycloakSession;
import org.keycloak.services.resteasy.ResteasyKeycloakSessionFactory;
import org.keycloak.truststore.TruststoreProvider;
import org.keycloak.utils.JsonConfigProvider;
import org.keycloak.utils.ScopeUtil;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import org.apache.http.HttpStatus;
import org.apache.http.client.HttpRequestRetryHandler;
import org.apache.http.client.methods.CloseableHttpResponse;
import org.apache.http.client.methods.HttpGet;
import org.apache.http.impl.client.CloseableHttpClient;
import org.apache.http.impl.client.DefaultHttpRequestRetryHandler;
import org.apache.http.util.EntityUtils;
import org.junit.AfterClass;
import org.junit.Assert;
import org.junit.Assume;
import org.junit.BeforeClass;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public class DefaultHttpClientFactoryTest {
	private static final String DISABLE_TRUST_MANAGER_PROPERTY = "disable-trust-manager";
	private static final String TEST_DOMAIN = "keycloak.org";
	private static final String MAX_RETRIES_PROPERTY = "max-retries";

        // HTTP server for tests
        private static HttpServer server;

	// Common objects for tests
	private DefaultHttpClientFactory factory;
	private KeycloakSession session;

        private static class RedirectHandler implements HttpHandler {
            @Override
            public void handle(HttpExchange exchange) throws IOException {
                try (exchange) {
                    exchange.getResponseHeaders().add("Location", "http://localhost:8280/hello");
                    exchange.sendResponseHeaders(302, 0);
                }
            }
        }

        private static class HelloWorldHandler implements HttpHandler {
            @Override
            public void handle(HttpExchange exchange) throws IOException {
                try (exchange) {
                    byte[] res = "Hello world!".getBytes(StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().add("Content-Type", "text/plain;charset=utf-8");
                    exchange.sendResponseHeaders(200, res.length);
                    try (OutputStream os = exchange.getResponseBody()) {
                        os.write(res);
                    }
                }
            }
        }

        @BeforeClass
        public static void startHttpServer() throws IOException {
            server = HttpServer.create(new InetSocketAddress(8280), 0);
            server.createContext("/redirect", new RedirectHandler());
            server.createContext("/hello", new HelloWorldHandler());
            server.setExecutor(null); // creates a default executor
            server.start();
        }

        @AfterClass
        public static void stopHttpServer() {
            server.stop(0);
        }

	/**
	 * Helper method to create and initialize factory with default settings
	 */
	private HttpClientProvider createDefaultProvider() {
		factory = new DefaultHttpClientFactory();
		factory.init(ScopeUtil.createScope(new HashMap<>()));
		session = new ResteasyKeycloakSession(new ResteasyKeycloakSessionFactory());
		return factory.create(session);
	}

	/**
	 * Helper method to create and initialize factory with custom settings
	 */
	private HttpClientProvider createProviderWithProperties(Map<String, String> values) {
		factory = new DefaultHttpClientFactory();
		factory.init(ScopeUtil.createScope(values));
		session = new ResteasyKeycloakSession(new ResteasyKeycloakSessionFactory());
		return factory.create(session);
	}

	@Test
	public void createHttpClientProviderWithDisableTrustManager() throws IOException {
		// Create provider with trust manager disabled
		Map<String, String> values = new HashMap<>();
		values.put(DISABLE_TRUST_MANAGER_PROPERTY, "true");
		HttpClientProvider provider = createProviderWithProperties(values);

		Optional<String> testURL = getTestURL();
		Assume.assumeTrue("Could not get test url for domain", testURL.isPresent());
		try (CloseableHttpClient httpClient = provider.getHttpClient();
				CloseableHttpResponse response = httpClient.execute(new HttpGet(testURL.get()))) {
			assertEquals(HttpStatus.SC_NOT_FOUND, response.getStatusLine().getStatusCode());
		}
	}

	@Test(expected = SSLPeerUnverifiedException.class)
	public void createHttpClientProviderWithUnvailableURL() throws IOException {
		// Create provider with default settings
		HttpClientProvider provider = createDefaultProvider();

		try (CloseableHttpClient httpClient = provider.getHttpClient()) {
			Optional<String> testURL = getTestURL();
			Assume.assumeTrue("Could not get test url for domain", testURL.isPresent());
			httpClient.execute(new HttpGet(testURL.get()));
		}
	}

	@Test
	public void testGetHttpClientWithRetries() throws IOException {
		// Create provider with retry config
		Map<String, String> values = new HashMap<>();
		values.put(MAX_RETRIES_PROPERTY, "3");
		HttpClientProvider provider = createProviderWithProperties(values);

		// Get HTTP client (now has retry built-in)
		CloseableHttpClient client = provider.getHttpClient();

		// Verify client is not null
		org.junit.Assert.assertNotNull("HTTP client should not be null", client);
	}

	@Test
	public void testFactoryInitWithRetryProperties() {
		// Create factory with custom retry properties
		Map<String, String> values = new HashMap<>();
		values.put(MAX_RETRIES_PROPERTY, "5");

		// Create provider with custom properties
		HttpClientProvider provider = createProviderWithProperties(values);

		// Get HTTP client
		CloseableHttpClient client = provider.getHttpClient();

		// Verify client is not null
		Assert.assertNotNull("HTTP client should not be null", client);
	}

        @Test
        public void testRedirectDefault() throws IOException {
            HttpClientProvider provider = createDefaultProvider();

            try (CloseableHttpClient httpClient = provider.getHttpClient()) {
                try (CloseableHttpResponse res1 = httpClient.execute(new HttpGet("http://localhost:8280/redirect"))) {
                    Assert.assertEquals(302, res1.getStatusLine().getStatusCode());
                    Assert.assertEquals("http://localhost:8280/hello", res1.getHeaders("Location")[0].getValue());
                    try (CloseableHttpResponse res2 = httpClient.execute(new HttpGet(res1.getHeaders("Location")[0].getValue()))) {
                        Assert.assertEquals(200, res2.getStatusLine().getStatusCode());
                        Assert.assertEquals("Hello world!", EntityUtils.toString(res2.getEntity(), StandardCharsets.UTF_8));
                    }
                }
            }
        }

        @Test
        public void testRedirectEnabled() throws IOException {
            HttpClientProvider provider = createProviderWithProperties(
                    Map.of(DefaultHttpClientFactory.ALLOW_REDIRECTS, Boolean.TRUE.toString()));

            try (CloseableHttpClient httpClient = provider.getHttpClient()) {
                try (CloseableHttpResponse res2 = httpClient.execute(new HttpGet("http://localhost:8280/redirect"))) {
                    Assert.assertEquals(200, res2.getStatusLine().getStatusCode());
                    Assert.assertEquals("Hello world!", EntityUtils.toString(res2.getEntity(), StandardCharsets.UTF_8));
                }
            }
        }

        @Test
        public void testPinnedHttpClientDirectPinsAddressAndDisablesRedirects() throws IOException {
            AtomicInteger allowedHits = new AtomicInteger();
            AtomicInteger reboundHits = new AtomicInteger();
            AtomicReference<String> receivedHost = new AtomicReference<>();

            HttpServer allowed = HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0);
            int port = allowed.getAddress().getPort();
            allowed.createContext("/redirect", exchange -> {
                allowedHits.incrementAndGet();
                receivedHost.set(exchange.getRequestHeaders().getFirst("Host"));
                try (exchange) {
                    exchange.getResponseHeaders().add("Location", "http://localhost:8280/hello");
                    exchange.sendResponseHeaders(302, -1);
                }
            });
            allowed.start();
            HttpServer rebound = HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.2"), port), 0);
            rebound.createContext("/redirect", exchange -> {
                reboundHits.incrementAndGet();
                try (exchange) {
                    exchange.sendResponseHeaders(200, -1);
                }
            });
            rebound.start();
            try {
                ProxyMappings.clearCache();
                HttpClientProvider provider = createProviderWithProperties(Map.of(
                        DefaultHttpClientFactory.ALLOW_REDIRECTS, Boolean.TRUE.toString()));
                try (CloseableHttpClient pinned = provider.createPinnedHttpClient(
                        "cimd-direct.example", new InetAddress[] { InetAddress.getByName("127.0.0.1") })) {
                    try (CloseableHttpResponse res = pinned.execute(new HttpGet("http://cimd-direct.example:" + port + "/redirect"))) {
                        assertEquals(302, res.getStatusLine().getStatusCode());
                        assertEquals("cimd-direct.example:" + port, receivedHost.get());
                        assertEquals(1, allowedHits.get());
                        assertEquals(0, reboundHits.get());
                    }
                    assertThrows(UnknownHostException.class,
                            () -> pinned.execute(new HttpGet("http://other.example:" + port + "/redirect")));
                }
            } finally {
                ProxyMappings.clearCache();
                allowed.stop(0);
                rebound.stop(0);
            }
        }

        @Test
        public void testPinnedHttpClientViaProxyUsesPinnedIpAndPreservesHostAndAuth() throws IOException {
            AtomicReference<String> proxiedUri = new AtomicReference<>();
            AtomicReference<String> receivedHost = new AtomicReference<>();
            AtomicReference<String> receivedProxyAuth = new AtomicReference<>();

            HttpServer proxyServer = HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0);
            int proxyPort = proxyServer.getAddress().getPort();
            proxyServer.createContext("/", exchange -> {
                try (exchange) {
                    String proxyAuth = exchange.getRequestHeaders().getFirst("Proxy-Authorization");
                    if (proxyAuth == null) {
                        exchange.getResponseHeaders().add("Proxy-Authenticate", "Basic realm=\"proxy\"");
                        exchange.sendResponseHeaders(407, -1);
                        return;
                    }
                    proxiedUri.set(exchange.getRequestURI().toString());
                    receivedHost.set(exchange.getRequestHeaders().getFirst("Host"));
                    receivedProxyAuth.set(proxyAuth);
                    byte[] body = "proxied-ok".getBytes(StandardCharsets.UTF_8);
                    exchange.sendResponseHeaders(200, body.length);
                    try (OutputStream os = exchange.getResponseBody()) {
                        os.write(body);
                    }
                }
            });
            proxyServer.start();
            try {
                ProxyMappings.clearCache();
                ObjectMapper mapper = new ObjectMapper();
                ObjectNode root = mapper.createObjectNode();
                root.putArray("proxy-mappings")
                        .add("cimd-proxied\\.example;http://proxyuser:proxypass@127.0.0.1:" + proxyPort);
                factory = new DefaultHttpClientFactory();
                factory.init(new JsonConfigProvider(root).new JsonScope(root));
                session = new ResteasyKeycloakSession(new ResteasyKeycloakSessionFactory());
                HttpClientProvider provider = factory.create(session);

                try (CloseableHttpClient pinned = provider.createPinnedHttpClient(
                        "cimd-proxied.example", new InetAddress[] { InetAddress.getByName("203.0.113.10") })) {
                    try (CloseableHttpResponse res = pinned.execute(new HttpGet("http://cimd-proxied.example:8088/client"))) {
                        assertEquals(200, res.getStatusLine().getStatusCode());
                        assertEquals("proxied-ok", EntityUtils.toString(res.getEntity(), StandardCharsets.UTF_8));
                    }
                    assertEquals("http://203.0.113.10:8088/client", proxiedUri.get());
                    assertEquals("cimd-proxied.example:8088", receivedHost.get());
                    String expectedAuth = "Basic " + Base64.getEncoder().encodeToString("proxyuser:proxypass".getBytes(StandardCharsets.UTF_8));
                    assertEquals(expectedAuth, receivedProxyAuth.get());
                    assertThrows(UnknownHostException.class,
                            () -> pinned.execute(new HttpGet("http://other.example:8088/client")));
                }
            } finally {
                ProxyMappings.clearCache();
                proxyServer.stop(0);
            }
        }

        @Test
        public void testPinnedHttpClientViaHttpsProxyVerifiesSniAndCertificate() throws Exception {
            File validKsFile = File.createTempFile("kc-cimd-valid-", ".p12");
            File wrongKsFile = File.createTempFile("kc-cimd-wrong-", ".p12");
            ExecutorService pool = Executors.newCachedThreadPool();
            try {
                char[] password = "changeit".toCharArray();
                generateSelfSignedKeystore(validKsFile, "cimd-proxied-https.example", password);
                generateSelfSignedKeystore(wrongKsFile, "wrong-host.example", password);

                KeyStore validKs = loadPkcs12(validKsFile, password);
                KeyStore wrongKs = loadPkcs12(wrongKsFile, password);
                KeyStore truststore = KeyStore.getInstance("PKCS12");
                truststore.load(null, password);
                Certificate validCert = validKs.getCertificate("test");
                Certificate wrongCert = wrongKs.getCertificate("test");
                truststore.setCertificateEntry("valid", validCert);
                truststore.setCertificateEntry("wrong", wrongCert);

                TruststoreProvider truststoreProvider = (TruststoreProvider) Proxy.newProxyInstance(
                        TruststoreProvider.class.getClassLoader(),
                        new Class<?>[] { TruststoreProvider.class },
                        (proxy, method, args) -> switch (method.getName()) {
                            case "getTruststore" -> truststore;
                            case "getPolicy" -> HostnameVerificationPolicy.DEFAULT;
                            case "close" -> null;
                            default -> throw new UnsupportedOperationException(method.getName());
                        });
                KeycloakSession baseSession = new ResteasyKeycloakSession(new ResteasyKeycloakSessionFactory());
                KeycloakSession tlsSession = (KeycloakSession) Proxy.newProxyInstance(
                        KeycloakSession.class.getClassLoader(),
                        new Class<?>[] { KeycloakSession.class },
                        (proxy, method, args) -> {
                            if ("getProvider".equals(method.getName()) && args != null && args.length == 1
                                    && TruststoreProvider.class.equals(args[0])) {
                                return truststoreProvider;
                            }
                            return method.invoke(baseSession, args);
                        });

                // 1. Valid cert for cimd-proxied-https.example succeeds through CONNECT 127.0.0.1:<tlsPort>
                runHttpsConnectProxyCheck(pool, tlsSession, validKs, password, true);

                // 2. Trusted cert for wrong-host.example is rejected by hostname verification
                runHttpsConnectProxyCheck(pool, tlsSession, wrongKs, password, false);

                // 3. IPv6 pinned address uses bracketed authority in CONNECT and still preserves SNI/Host verification
                runHttpsConnectProxyCheck(pool, tlsSession, validKs, password, true,
                        InetAddress.getByName("2001:db8::10"));
            } finally {
                ProxyMappings.clearCache();
                pool.shutdownNow();
                validKsFile.delete();
                wrongKsFile.delete();
            }
        }

        private void runHttpsConnectProxyCheck(ExecutorService pool, KeycloakSession tlsSession,
                                               KeyStore serverKs, char[] password, boolean expectSuccess) throws Exception {
            runHttpsConnectProxyCheck(pool, tlsSession, serverKs, password, expectSuccess,
                    InetAddress.getByName("127.0.0.1"));
        }

        private void runHttpsConnectProxyCheck(ExecutorService pool, KeycloakSession tlsSession,
                                               KeyStore serverKs, char[] password, boolean expectSuccess,
                                               InetAddress pinnedAddress) throws Exception {
            KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
            kmf.init(serverKs, password);
            SSLContext serverSsl = SSLContext.getInstance("TLS");
            serverSsl.init(kmf.getKeyManagers(), null, null);

            AtomicReference<String> connectLine = new AtomicReference<>();
            AtomicReference<String> receivedSni = new AtomicReference<>();
            AtomicReference<String> receivedHost = new AtomicReference<>();

            try (SSLServerSocket tlsServer = (SSLServerSocket) serverSsl.getServerSocketFactory()
                    .createServerSocket(0, 1, InetAddress.getByName("127.0.0.1"));
                 ServerSocket proxySocket = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
                int tlsPort = tlsServer.getLocalPort();
                int proxyPort = proxySocket.getLocalPort();
                String expectedAuthorityHost = pinnedAddress.getHostAddress().contains(":")
                        ? "[" + pinnedAddress.getHostAddress() + "]"
                        : pinnedAddress.getHostAddress();
                String expectedConnectLine = "CONNECT " + expectedAuthorityHost + ":" + tlsPort + " HTTP/1.1";

                Future<?> tlsTask = pool.submit(() -> {
                    try (SSLSocket s = (SSLSocket) tlsServer.accept()) {
                        s.startHandshake();
                        if (s.getSession() instanceof ExtendedSSLSession extSession) {
                            for (SNIServerName name : extSession.getRequestedServerNames()) {
                                if (name instanceof SNIHostName sniHostName) {
                                    receivedSni.set(sniHostName.getAsciiName());
                                }
                            }
                        }
                        BufferedReader reader = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.US_ASCII));
                        String line;
                        while ((line = reader.readLine()) != null && !line.isEmpty()) {
                            if (line.regionMatches(true, 0, "Host:", 0, 5)) {
                                receivedHost.set(line.substring(5).trim());
                            }
                        }
                        OutputStream out = s.getOutputStream();
                        byte[] body = "tls-ok!".getBytes(StandardCharsets.UTF_8);
                        out.write(("HTTP/1.1 200 OK\r\nContent-Length: " + body.length + "\r\nConnection: close\r\n\r\n")
                                .getBytes(StandardCharsets.US_ASCII));
                        out.write(body);
                        out.flush();
                    } catch (IOException ignored) {
                    }
                });

                Future<?> proxyTask = pool.submit(() -> {
                    try (Socket client = proxySocket.accept()) {
                        BufferedReader reader = new BufferedReader(new InputStreamReader(client.getInputStream(), StandardCharsets.US_ASCII));
                        String reqLine = reader.readLine();
                        connectLine.set(reqLine);
                        String hdr;
                        while ((hdr = reader.readLine()) != null && !hdr.isEmpty()) {
                            // drain headers
                        }
                        try (Socket upstream = new Socket("127.0.0.1", tlsPort)) {
                            OutputStream clientOut = client.getOutputStream();
                            clientOut.write("HTTP/1.1 200 Connection Established\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
                            clientOut.flush();

                            Future<?> c2u = pool.submit(() -> relay(client, upstream));
                            Future<?> u2c = pool.submit(() -> relay(upstream, client));
                            c2u.get(5, TimeUnit.SECONDS);
                            u2c.get(5, TimeUnit.SECONDS);
                        }
                    } catch (Exception ignored) {
                    }
                });

                ProxyMappings.clearCache();
                ObjectMapper mapper = new ObjectMapper();
                ObjectNode root = mapper.createObjectNode();
                root.putArray("proxy-mappings")
                        .add("cimd-proxied-https\\.example;http://127.0.0.1:" + proxyPort);
                factory = new DefaultHttpClientFactory();
                factory.init(new JsonConfigProvider(root).new JsonScope(root));
                HttpClientProvider provider = factory.create(tlsSession);

                try (CloseableHttpClient pinned = provider.createPinnedHttpClient(
                        "cimd-proxied-https.example", new InetAddress[] { pinnedAddress })) {
                    if (expectSuccess) {
                        try (CloseableHttpResponse res = pinned.execute(
                                new HttpGet("https://cimd-proxied-https.example:" + tlsPort + "/client"))) {
                            assertEquals(200, res.getStatusLine().getStatusCode());
                            assertEquals("tls-ok!", EntityUtils.toString(res.getEntity(), StandardCharsets.UTF_8));
                        }
                        tlsTask.get(5, TimeUnit.SECONDS);
                        assertEquals("cimd-proxied-https.example", receivedSni.get());
                        assertEquals("cimd-proxied-https.example:" + tlsPort, receivedHost.get());
                    } else {
                        assertThrows(SSLPeerUnverifiedException.class, () ->
                                pinned.execute(new HttpGet("https://cimd-proxied-https.example:" + tlsPort + "/client")));
                    }
                }
                proxyTask.get(5, TimeUnit.SECONDS);
                assertEquals(expectedConnectLine, connectLine.get());
            } finally {
                ProxyMappings.clearCache();
            }
        }

        private static void relay(Socket src, Socket dst) {
            try {
                InputStream in = src.getInputStream();
                OutputStream out = dst.getOutputStream();
                byte[] buf = new byte[4096];
                int n;
                while ((n = in.read(buf)) != -1) {
                    out.write(buf, 0, n);
                    out.flush();
                }
                dst.shutdownOutput();
            } catch (IOException ignored) {
            }
        }

        private static void generateSelfSignedKeystore(File target, String dnsName, char[] password) throws Exception {
            target.delete();
            String keytool = new File(System.getProperty("java.home"), "bin/keytool").getAbsolutePath();
            Process process = new ProcessBuilder(
                    keytool, "-genkeypair", "-noprompt",
                    "-alias", "test",
                    "-keyalg", "RSA", "-keysize", "2048",
                    "-validity", "1",
                    "-dname", "CN=" + dnsName,
                    "-ext", "SAN=dns:" + dnsName,
                    "-storetype", "PKCS12",
                    "-keystore", target.getAbsolutePath(),
                    "-storepass", new String(password),
                    "-keypass", new String(password))
                    .redirectErrorStream(true)
                    .start();
            String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            int code = process.waitFor();
            assertEquals("keytool failed: " + output, 0, code);
        }

        private static KeyStore loadPkcs12(File file, char[] password) throws Exception {
            KeyStore ks = KeyStore.getInstance("PKCS12");
            try (FileInputStream fis = new FileInputStream(file)) {
                ks.load(fis, password);
            }
            return ks;
        }

        @Test
        public void testPinnedHttpClientUsesNewHttpClientBuilderHookAndConfiguresRetries() throws Exception {
            AtomicBoolean hookCalled = new AtomicBoolean();
            AtomicReference<HttpClientBuilder> capturedBuilder = new AtomicReference<>();
            factory = new DefaultHttpClientFactory() {
                @Override
                protected HttpClientBuilder newHttpClientBuilder(KeycloakSession session) {
                    hookCalled.set(true);
                    HttpClientBuilder b = new HttpClientBuilder();
                    capturedBuilder.set(b);
                    return b;
                }
            };
            factory.init(ScopeUtil.createScope(Map.of(MAX_RETRIES_PROPERTY, "3")));
            session = new ResteasyKeycloakSession(new ResteasyKeycloakSessionFactory());
            HttpClientProvider provider = factory.create(session);
            hookCalled.set(false);
            capturedBuilder.set(null);

            try (CloseableHttpClient pinned = provider.createPinnedHttpClient(
                    "cimd-hook.example", new InetAddress[] { InetAddress.getByName("203.0.113.10") })) {
                assertTrue("Expected newHttpClientBuilder(session) to be called for pinned client", hookCalled.get());
                org.apache.http.impl.client.HttpClientBuilder apache = capturedBuilder.get().getApacheHttpClientBuilder();
                Field retryField = apache.getClass().getDeclaredField("retryHandler");
                retryField.setAccessible(true);
                HttpRequestRetryHandler handler = (HttpRequestRetryHandler) retryField.get(apache);
                assertTrue("Expected configured DefaultHttpRequestRetryHandler on pinned client",
                        handler instanceof DefaultHttpRequestRetryHandler);
                assertEquals(3, ((DefaultHttpRequestRetryHandler) handler).getRetryCount());
            }
        }

        @Test
        public void testPinnedHttpClientUsesConfiguredClientKeystore() throws Exception {
            File keystoreFile = File.createTempFile("kc-cimd-test-", ".p12");
            try {
                KeyStore ks = KeyStore.getInstance("PKCS12");
                ks.load(null, "changeit".toCharArray());
                try (FileOutputStream fos = new FileOutputStream(keystoreFile)) {
                    ks.store(fos, "changeit".toCharArray());
                }

                factory = new DefaultHttpClientFactory();
                factory.init(ScopeUtil.createScope(Map.of(
                        "client-keystore", keystoreFile.getAbsolutePath(),
                        "client-keystore-password", "changeit")));
                session = new ResteasyKeycloakSession(new ResteasyKeycloakSessionFactory());
                // Shared client initializes cleanly using the keystore
                HttpClientProvider provider = factory.create(session);

                // Remove the keystore so only createPinnedHttpClient's own keystore load can fail
                Assert.assertTrue(keystoreFile.delete());
                RuntimeException ex = assertThrows(RuntimeException.class, () ->
                        provider.createPinnedHttpClient("cimd-keystore.example",
                                new InetAddress[] { InetAddress.getByName("203.0.113.10") }));
                assertTrue("Expected keystore load failure, got: " + ex.getMessage(),
                        ex.getMessage().contains("Failed to load keystore"));
            } finally {
                keystoreFile.delete();
            }
        }

	private Optional<String> getTestURL() {
		try {
			// Convert domain name to ip to make request by ip
			return Optional.of("https://" + InetAddress.getByName(TEST_DOMAIN).getHostAddress());
		} catch (UnknownHostException e) {
			return Optional.empty();
		}
	}

}
