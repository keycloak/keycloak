package org.keycloak.quarkus.runtime.httpclient;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import javax.net.ssl.ExtendedSSLSession;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SNIHostName;
import javax.net.ssl.SNIServerName;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLException;
import javax.net.ssl.SSLServerSocket;
import javax.net.ssl.SSLSocket;

import org.keycloak.connections.httpclient.ProxyMappings;

import com.sun.net.httpserver.HttpServer;
import io.vertx.core.Vertx;
import io.vertx.core.http.HttpClient;
import io.vertx.core.net.PfxOptions;
import io.vertx.ext.web.client.WebClient;
import io.vertx.ext.web.client.WebClientOptions;
import org.apache.http.client.methods.CloseableHttpResponse;
import org.apache.http.client.methods.HttpGet;
import org.apache.http.impl.client.CloseableHttpClient;
import org.apache.http.util.EntityUtils;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public class VertxHttpClientProviderTest {

    private Vertx vertx;

    @Before
    public void setUp() {
        vertx = Vertx.vertx();
        ProxyMappings.clearCache();
    }

    @After
    public void tearDown() {
        ProxyMappings.clearCache();
        if (vertx != null) {
            vertx.close();
        }
    }

    @Test
    public void pinnedHttpClientDirectPinsAddressPreservesHostAndDisablesRedirects() throws Exception {
        AtomicInteger allowedHits = new AtomicInteger();
        AtomicInteger reboundHits = new AtomicInteger();
        AtomicReference<String> receivedHost = new AtomicReference<>();

        HttpServer allowed = HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0);
        int port = allowed.getAddress().getPort();
        allowed.createContext("/redirect", exchange -> {
            allowedHits.incrementAndGet();
            receivedHost.set(exchange.getRequestHeaders().getFirst("Host"));
            try (exchange) {
                exchange.getResponseHeaders().add("Location", "http://127.0.0.1:" + port + "/followed");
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

        WebClientOptions options = new WebClientOptions()
                .setFollowRedirects(true)
                .setIdleTimeout(5000)
                .setIdleTimeoutUnit(TimeUnit.MILLISECONDS);
        HttpClient shared = vertx.createHttpClient(options);
        VertxHttpClientProvider provider = new VertxHttpClientProvider(
                vertx, options, WebClient.wrap(shared, options), shared,
                1024 * 1024L, 5000L, 0, 1000L, 2.0, true, 0.5, null);
        try (CloseableHttpClient pinned = provider.createPinnedHttpClient(
                "cimd-vertx.example", new InetAddress[] { InetAddress.getByName("127.0.0.1") })) {
            try (CloseableHttpResponse res = pinned.execute(new HttpGet("http://cimd-vertx.example:" + port + "/redirect"))) {
                assertEquals(302, res.getStatusLine().getStatusCode());
                assertEquals("cimd-vertx.example:" + port, receivedHost.get());
                assertEquals(1, allowedHits.get());
                assertEquals(0, reboundHits.get());
            }
            assertThrows(UnknownHostException.class,
                    () -> pinned.execute(new HttpGet("http://other.example:" + port + "/redirect")));
        } finally {
            shared.close();
            allowed.stop(0);
            rebound.stop(0);
        }
    }

    @Test
    public void pinnedHttpClientDoesNotRetryOtherAddressesWhenResponseExceedsMaxSize() throws Exception {
        AtomicInteger firstHits = new AtomicInteger();
        AtomicInteger secondHits = new AtomicInteger();

        HttpServer oversized = HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0);
        int port = oversized.getAddress().getPort();
        oversized.createContext("/large", exchange -> {
            firstHits.incrementAndGet();
            try (exchange) {
                byte[] body = "0123456789012345678901234567890123456789".getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, body.length);
                try (OutputStream os = exchange.getResponseBody()) {
                    os.write(body);
                }
            }
        });
        oversized.start();

        HttpServer second = HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.2"), port), 0);
        second.createContext("/large", exchange -> {
            secondHits.incrementAndGet();
            try (exchange) {
                byte[] body = "ok".getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, body.length);
                try (OutputStream os = exchange.getResponseBody()) {
                    os.write(body);
                }
            }
        });
        second.start();

        WebClientOptions options = new WebClientOptions()
                .setIdleTimeout(5000)
                .setIdleTimeoutUnit(TimeUnit.MILLISECONDS);
        HttpClient shared = vertx.createHttpClient(options);
        VertxHttpClientProvider provider = new VertxHttpClientProvider(
                vertx, options, WebClient.wrap(shared, options), shared,
                16L, 5000L, 2, 10L, 1.0, false, 0.0, null);
        try (CloseableHttpClient pinned = provider.createPinnedHttpClient(
                "cimd-oversize.example",
                new InetAddress[] { InetAddress.getByName("127.0.0.1"), InetAddress.getByName("127.0.0.2") })) {
            VertxHttpClientProvider.NonRetryableIOException ex = assertThrows(
                    VertxHttpClientProvider.NonRetryableIOException.class,
                    () -> pinned.execute(new HttpGet("http://cimd-oversize.example:" + port + "/large")));
            assertTrue("Expected size limit error, got: " + ex.getMessage(),
                    ex.getMessage().contains("exceeds limit"));
            assertEquals(1, firstHits.get());
            assertEquals(0, secondHits.get());
        } finally {
            shared.close();
            oversized.stop(0);
            second.stop(0);
        }
    }

    @Test
    public void pinnedHttpClientViaHttpProxyUsesPinnedIpAndPreservesHostAndAuth() throws Exception {
        AtomicReference<String> proxiedUri = new AtomicReference<>();
        AtomicReference<String> receivedHost = new AtomicReference<>();
        AtomicReference<String> receivedProxyAuth = new AtomicReference<>();

        HttpServer proxyServer = HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0);
        int proxyPort = proxyServer.getAddress().getPort();
        proxyServer.createContext("/", exchange -> {
            try (exchange) {
                proxiedUri.set(exchange.getRequestURI().toString());
                receivedHost.set(exchange.getRequestHeaders().getFirst("Host"));
                receivedProxyAuth.set(exchange.getRequestHeaders().getFirst("Proxy-Authorization"));
                byte[] body = "vertx-proxied-ok".getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, body.length);
                try (OutputStream os = exchange.getResponseBody()) {
                    os.write(body);
                }
            }
        });
        proxyServer.start();

        ProxyMappings mappings = ProxyMappings.valueOf(List.of(
                "cimd-vertx-proxy\\.example;http://proxyuser:proxypass@127.0.0.1:" + proxyPort));
        WebClientOptions options = new WebClientOptions()
                .setIdleTimeout(5000)
                .setIdleTimeoutUnit(TimeUnit.MILLISECONDS);
        HttpClient shared = vertx.createHttpClient(options);
        VertxHttpClientProvider provider = new VertxHttpClientProvider(
                vertx, options, WebClient.wrap(shared, options), shared,
                1024 * 1024L, 5000L, 0, 1000L, 2.0, true, 0.5, mappings);
        try (CloseableHttpClient pinned = provider.createPinnedHttpClient(
                "cimd-vertx-proxy.example", new InetAddress[] { InetAddress.getByName("203.0.113.10") })) {
            try (CloseableHttpResponse res = pinned.execute(new HttpGet("http://cimd-vertx-proxy.example:8088/client"))) {
                assertEquals(200, res.getStatusLine().getStatusCode());
                assertEquals("vertx-proxied-ok", EntityUtils.toString(res.getEntity(), StandardCharsets.UTF_8));
            }
            assertEquals("http://203.0.113.10:8088/client", proxiedUri.get());
            assertEquals("cimd-vertx-proxy.example:8088", receivedHost.get());
            String expectedAuth = "Basic " + Base64.getEncoder().encodeToString("proxyuser:proxypass".getBytes(StandardCharsets.UTF_8));
            assertEquals(expectedAuth, receivedProxyAuth.get());
        } finally {
            shared.close();
            proxyServer.stop(0);
        }
    }

    @Test
    public void pinnedHttpClientViaHttpsProxyVerifiesSniAndCertificate() throws Exception {
        File validKsFile = File.createTempFile("kc-vertx-valid-", ".p12");
        File wrongKsFile = File.createTempFile("kc-vertx-wrong-", ".p12");
        ExecutorService pool = Executors.newCachedThreadPool();
        try {
            char[] password = "changeit".toCharArray();
            generateSelfSignedKeystore(validKsFile, "cimd-vertx-https.example", password);
            generateSelfSignedKeystore(wrongKsFile, "wrong-host.example", password);

            KeyStore validKs = loadPkcs12(validKsFile, password);
            KeyStore wrongKs = loadPkcs12(wrongKsFile, password);
            File trustKsFile = File.createTempFile("kc-vertx-trust-", ".p12");
            try {
                KeyStore truststore = KeyStore.getInstance("PKCS12");
                truststore.load(null, password);
                truststore.setCertificateEntry("valid", validKs.getCertificate("test"));
                truststore.setCertificateEntry("wrong", wrongKs.getCertificate("test"));
                try (OutputStream out = new java.io.FileOutputStream(trustKsFile)) {
                    truststore.store(out, password);
                }

                runHttpsConnectCheck(pool, validKs, trustKsFile, password, true);
                runHttpsConnectCheck(pool, wrongKs, trustKsFile, password, false);
            } finally {
                trustKsFile.delete();
            }
        } finally {
            pool.shutdownNow();
            validKsFile.delete();
            wrongKsFile.delete();
        }
    }

    private void runHttpsConnectCheck(ExecutorService pool, KeyStore serverKs, File trustKsFile,
                                      char[] password, boolean expectSuccess) throws Exception {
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
                    byte[] body = "vertx-tls-ok".getBytes(StandardCharsets.UTF_8);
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
                    String[] parts = reqLine.split(" ");
                    String[] hostPort = parts[1].split(":");
                    try (Socket upstream = new Socket(hostPort[0], Integer.parseInt(hostPort[1]))) {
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
            ProxyMappings mappings = ProxyMappings.valueOf(List.of(
                    "cimd-vertx-https\\.example;http://127.0.0.1:" + proxyPort));
            WebClientOptions options = new WebClientOptions()
                    .setSsl(true)
                    .setVerifyHost(true)
                    .setTrustOptions(new PfxOptions().setPath(trustKsFile.getAbsolutePath()).setPassword(new String(password)))
                    .setIdleTimeout(5000)
                    .setIdleTimeoutUnit(TimeUnit.MILLISECONDS);
            HttpClient shared = vertx.createHttpClient(options);
            VertxHttpClientProvider provider = new VertxHttpClientProvider(
                    vertx, options, WebClient.wrap(shared, options), shared,
                    1024 * 1024L, 5000L, 0, 1000L, 2.0, true, 0.5, mappings);
            try (CloseableHttpClient pinned = provider.createPinnedHttpClient(
                    "cimd-vertx-https.example", new InetAddress[] { InetAddress.getByName("127.0.0.1") })) {
                if (expectSuccess) {
                    try (CloseableHttpResponse res = pinned.execute(
                            new HttpGet("https://cimd-vertx-https.example:" + tlsPort + "/client"))) {
                        assertEquals(200, res.getStatusLine().getStatusCode());
                        assertEquals("vertx-tls-ok", EntityUtils.toString(res.getEntity(), StandardCharsets.UTF_8));
                    }
                    tlsTask.get(5, TimeUnit.SECONDS);
                    assertEquals("cimd-vertx-https.example", receivedSni.get());
                    assertEquals("cimd-vertx-https.example:" + tlsPort, receivedHost.get());
                } else {
                    assertThrows(SSLException.class, () ->
                            pinned.execute(new HttpGet("https://cimd-vertx-https.example:" + tlsPort + "/client")));
                }
            } finally {
                shared.close();
            }
            proxyTask.get(5, TimeUnit.SECONDS);
            assertEquals("CONNECT 127.0.0.1:" + tlsPort + " HTTP/1.1", connectLine.get());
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
}
