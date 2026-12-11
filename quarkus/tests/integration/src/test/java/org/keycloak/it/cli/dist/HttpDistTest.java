/*
 * Copyright 2023 Red Hat, Inc. and/or its affiliates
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

package org.keycloak.it.cli.dist;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import org.keycloak.it.junit5.extension.CLIResult;
import org.keycloak.it.junit5.extension.DistributionTest;
import org.keycloak.it.junit5.extension.KeycloakRunner;
import org.keycloak.it.junit5.extension.RawDistOnly;
import org.keycloak.it.junit5.extension.StopServer;
import org.keycloak.it.junit5.extension.StopServer.Mode;
import org.keycloak.it.junit5.extension.TestProvider;
import org.keycloak.it.resource.realm.TestRealmResourceTestProvider;
import org.keycloak.it.utils.RawKeycloakDistribution;

import io.quarkus.test.junit.main.Launch;
import io.restassured.RestAssured;
import io.restassured.config.RedirectConfig;
import io.vertx.core.Vertx;
import io.vertx.core.http.HttpClient;
import io.vertx.core.http.HttpClientOptions;
import io.vertx.core.http.HttpClientRequest;
import io.vertx.core.http.HttpClientResponse;
import io.vertx.core.http.HttpMethod;
import io.vertx.core.http.HttpVersion;
import io.vertx.core.http.RequestOptions;
import io.vertx.core.net.HostAndPort;
import io.vertx.core.net.SocketAddress;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static io.restassured.RestAssured.given;
import static io.restassured.RestAssured.when;
import static org.hamcrest.CoreMatchers.containsString;
import static org.hamcrest.CoreMatchers.hasItem;
import static org.hamcrest.CoreMatchers.not;
import static org.hamcrest.MatcherAssert.assertThat;

/**
 * @author Vaclav Muzikar <vmuzikar@redhat.com>
 */
@DistributionTest(stopServer = Mode.MANUAL, enableTls = true)
@RawDistOnly(reason = "Containers are immutable")
public class HttpDistTest {

    @BeforeEach
    public void setRestAssuredHttps() {
        RestAssured.useRelaxedHTTPSValidation();
        RestAssured.config = RestAssured.config.redirect(RedirectConfig.redirectConfig().followRedirects(false));
    }

    @Test
    @Launch({"start-dev", "--http-relative-path=/auth"})
    public void rootRedirectIncludesSecurityHeaders() {
        given().redirects().follow(false).when().get("/").then()
                .statusCode(302)
                .header("Location", Matchers.is("/auth"))
                .header("Strict-Transport-Security", Matchers.notNullValue())
                .header("X-Content-Type-Options", Matchers.notNullValue())
                .header("Referrer-Policy", Matchers.notNullValue())
                .header("X-Robots-Tag", Matchers.notNullValue());
    }
    
    @Test
    @TestProvider(TestRealmResourceTestProvider.class)
    public void maxQueuedRequestsTest(KeycloakRunner runner) {
        runner.run("start-dev", "--http-max-queued-requests=1", "--http-pool-max-threads=1");

        ExecutorService executor = Executors.newFixedThreadPool(5);
        try {
            List<CompletableFuture<Integer>> statusCodesFuture = new ArrayList<>();
            for (int i = 0; i < 5; i++) {
                statusCodesFuture.add(CompletableFuture.supplyAsync(() ->
                        when().get("/realms/master/test-resources/slow").getStatusCode(), executor));
            }
            List<Integer> statusCodes = statusCodesFuture.stream().map(CompletableFuture::join).toList();

            assertThat("Some of the requests should be properly rejected", statusCodes, hasItem(503));
            assertThat("None of the requests should throw an unhandled exception", statusCodes, not(hasItem(500)));
        } finally {
            executor.shutdown();
        }
    }

    @Test
    @Launch({"start-dev", "--log-level=INFO,org.keycloak.quarkus.runtime.services.RejectNonNormalizedPathFilter:debug", "--http-access-log-enabled=true"})
    public void preventNonNormalizedURLs() {
        when().get("/realms/master").then().statusCode(200);
        when().get("/realms/xxx/../master").then().statusCode(400);
        given().urlEncodingEnabled(false)
                .when().get("/realms/master;xxx").then().statusCode(400);
    }

    @Test
    @Launch({"start-dev", "--http-relative-path=/auth"})
    public void nonNormalizedAdminApiV2PathsReportProblemDetails() {
        // Admin API v2 paths get an RFC 9457 problem, including when the path is prefixed by the relative path
        given().urlEncodingEnabled(false)
                .when().get("/auth/admin/api/master/clients;x=1").then()
                .statusCode(400)
                .contentType(Matchers.startsWith("application/problem+json"))
                .body("type", Matchers.is("urn:keycloak:admin-api:v2:problem:validation-failed"));

        // other paths keep the OAuth2 error format
        given().urlEncodingEnabled(false)
                .when().get("/auth/realms/master;x=1").then()
                .statusCode(400)
                .contentType(Matchers.startsWith("application/json"))
                .body("error", Matchers.is("invalidCharacter"));
    }
    
    @Test
    @Launch({"start-dev", "--hostname=https://example.com"})
    public void misdirectedRequestDetection() throws Exception {        
        Vertx vertx = Vertx.vertx();
        try {
            HttpClient client = vertx.createHttpClient(new HttpClientOptions()
                    .setSsl(true)
                    .setTrustAll(true)
                    .setVerifyHost(false)
                    .setProtocolVersion(HttpVersion.HTTP_2)
                    .setUseAlpn(true));
            try {
                assertThat("Matching indicated to authority is allowed",
                        misdirectedRequest(client, "servicehost.com", "servicehost.com", 8443), Matchers.is(200));

                // null sniHostname → defaults to "localhost" (non-FQDN → Java skips SNI → indicatedServerName is null)
                assertThat("No indicated name is allowed",
                        misdirectedRequest(client, null, "example.com", 443), Matchers.is(200));

                // connection originated from another backend, but we're reusing it for a request to the keycloak server
                assertThat("Matching a known host is allowed",
                        misdirectedRequest(client, "other-example.com", "example.com", 443), Matchers.is(200));

                // connection originated from keycloak, but the browser is mistakenly reusing for another service
                assertThat("Expected HTTP 421 Misdirected Request for SNI/authority mismatch",
                        misdirectedRequest(client, "example.com", "misdirected.com", 443), Matchers.is(421));
            } finally {
                client.close().toCompletionStage().toCompletableFuture().get(5, TimeUnit.SECONDS);
            }
        } finally {
            vertx.close().toCompletionStage().toCompletableFuture().get(5, TimeUnit.SECONDS);
        }
    }

    private static int misdirectedRequest(HttpClient client, String sniHostname, String authorityHost, int authorityPort) throws Exception {
        RequestOptions options = new RequestOptions()
                .setServer(SocketAddress.inetSocketAddress(8443, "localhost"))
                .setPort(8443)
                .setSsl(true)
                .setURI("/realms/master")
                .setMethod(HttpMethod.GET);

        if (sniHostname != null) {
            options.setHost(sniHostname);
        }

        return client.request(options)
                .compose(req -> {
                    req.authority(HostAndPort.create(authorityHost, authorityPort));
                    return req.send();
                })
                .map(HttpClientResponse::statusCode)
                .toCompletionStage()
                .toCompletableFuture()
                .get(10, TimeUnit.SECONDS);
    }

    @Test
    @TestProvider(TestRealmResourceTestProvider.class)
    public void misdirectedRequestDetectionSurvivesTlsReload(KeycloakRunner runner) throws Exception {
        RawKeycloakDistribution rawDist = runner.getDistribution(RawKeycloakDistribution.class);
        rawDist.copyOrReplaceFileFromClasspath("/server.keystore", Path.of("target", "misdirected-reload-test.p12"));
        rawDist.copyOrReplaceFileFromClasspath("/self-signed.p12", Path.of("target", "misdirected-reload-test-replacement.p12"));

        CLIResult result = runner.run("start-dev",
                "--hostname=https://example.com",
                "--https-key-store-file=../target/misdirected-reload-test.p12",
                "--https-key-store-password=password");
        result.assertStartedDevMode();

        Vertx vertx = Vertx.vertx();
        try {
            // verify the original certificate is served before reload
            HttpClient client = vertx.createHttpClient(new HttpClientOptions()
                    .setSsl(true)
                    .setTrustAll(true)
                    .setVerifyHost(false)
                    .setProtocolVersion(HttpVersion.HTTP_2)
                    .setUseAlpn(true));
            try {
                var response = client.request(new RequestOptions()
                                .setServer(SocketAddress.inetSocketAddress(8443, "localhost"))
                                .setPort(8443).setSsl(true).setURI("/realms/master").setMethod(HttpMethod.GET))
                        .compose(HttpClientRequest::send)
                        .toCompletionStage().toCompletableFuture().get(10, TimeUnit.SECONDS);
                var certs = response.request().connection().peerCertificates();
                var x509 = (X509Certificate) certs.get(0);
                assertThat("Before reload: certificate CN should be from the original keystore",
                        x509.getSubjectX500Principal().getName(), containsString("CN=mykeycloak"));
            } finally {
                client.close().toCompletionStage().toCompletableFuture().get(5, TimeUnit.SECONDS);
            }

            // replace the keystore with one containing a different certificate
            Path distPath = rawDist.getDistPath();
            Files.copy(distPath.resolve("target/misdirected-reload-test-replacement.p12"),
                    distPath.resolve("target/misdirected-reload-test.p12"), StandardCopyOption.REPLACE_EXISTING);

            // trigger certificate reload via CDI event — content changed, so Vert.x rebuilds the SSL context
            when().get("/realms/master/test-resources/tls-reload").then().statusCode(200).body("reloaded", Matchers.is(true));

            // new client to force a fresh TLS handshake with the reloaded certificate
            client = vertx.createHttpClient(new HttpClientOptions()
                    .setSsl(true)
                    .setTrustAll(true)
                    .setVerifyHost(false)
                    .setProtocolVersion(HttpVersion.HTTP_2)
                    .setUseAlpn(true));
            try {
                // verify the reloaded certificate is actually served
                var response = client.request(new RequestOptions()
                                .setServer(SocketAddress.inetSocketAddress(8443, "localhost"))
                                .setPort(8443).setSsl(true).setURI("/realms/master").setMethod(HttpMethod.GET))
                        .compose(HttpClientRequest::send)
                        .toCompletionStage().toCompletableFuture().get(10, TimeUnit.SECONDS);
                var certs = response.request().connection().peerCertificates();
                var x509 = (X509Certificate) certs.get(0);
                assertThat("After reload: certificate CN should be from the replacement keystore",
                        x509.getSubjectX500Principal().getName(), containsString("CN=Key Cloak"));

                assertThat("After reload: matching indicated to authority is allowed",
                        misdirectedRequest(client, "servicehost.com", "servicehost.com", 8443), Matchers.is(200));

                assertThat("After reload: mismatch is still rejected",
                        misdirectedRequest(client, "example.com", "misdirected.com", 443), Matchers.is(421));
            } finally {
                client.close().toCompletionStage().toCompletableFuture().get(5, TimeUnit.SECONDS);
            }
        } finally {
            vertx.close().toCompletionStage().toCompletableFuture().get(5, TimeUnit.SECONDS);
        }
    }

    @Test
    @Launch({"start-dev"})
    public void largeHeadersTest() throws Exception {
        String largeValue = "a".repeat(32 * 1024);

        Vertx vertx = Vertx.vertx();
        try {
            HttpClient http2Client = vertx.createHttpClient(new HttpClientOptions()
                    .setSsl(true)
                    .setTrustAll(true)
                    .setVerifyHost(false)
                    .setProtocolVersion(HttpVersion.HTTP_2)
                    .setUseAlpn(true));
            HttpClient http1Client = vertx.createHttpClient(new HttpClientOptions()
                    .setSsl(true)
                    .setTrustAll(true)
                    .setVerifyHost(false));
            try {
                assertThat("Large headers under the limit are accepted over HTTP/2",
                        largeHeaderRequest(http2Client, largeValue), Matchers.is(200));
                assertThat("Large headers under the limit are accepted over HTTP/1.1",
                        largeHeaderRequest(http1Client, largeValue), Matchers.is(200));
            } finally {
                http2Client.close().toCompletionStage().toCompletableFuture().get(5, TimeUnit.SECONDS);
                http1Client.close().toCompletionStage().toCompletableFuture().get(5, TimeUnit.SECONDS);
            }
        } finally {
            vertx.close().toCompletionStage().toCompletableFuture().get(5, TimeUnit.SECONDS);
        }
    }

    private static int largeHeaderRequest(HttpClient client, String headerValue) throws Exception {
        RequestOptions options = new RequestOptions()
                .setServer(SocketAddress.inetSocketAddress(8443, "localhost"))
                .setPort(8443)
                .setSsl(true)
                .setURI("/realms/master")
                .setMethod(HttpMethod.GET)
                .putHeader("X-Large-Header", headerValue);

        return client.request(options)
                .compose(HttpClientRequest::send)
                .map(HttpClientResponse::statusCode)
                .toCompletionStage()
                .toCompletableFuture()
                .get(10, TimeUnit.SECONDS);
    }

    @Test
    @Launch({"start-dev", "--http-access-log-enabled=true", "--http-accept-non-normalized-paths=true"})
    public void allowNonNormalizedURLs() {
        when().get("/realms/master").then().statusCode(200);
        when().get("/realms/xxx/../master").then().statusCode(200);
        given().urlEncodingEnabled(false)
                .when().get("/realms/master;xxx").then().statusCode(200);
    }

    @Test
    @TestProvider(TestRealmResourceTestProvider.class)
    public void semicolonIsNotAQueryParamDelimiter(KeycloakRunner runner) {
        runner.run("start-dev");
        given().urlEncodingEnabled(false)
                .when().get("/realms/master/test-resources/query-params?a=1;b=2")
                .then().statusCode(200)
                .body("decoded.a[0]", Matchers.is("1;b=2"))
                .body("decoded.b", Matchers.nullValue())
                .body("raw.a[0]", Matchers.is("1;b=2"));
    }

    @Test
    @TestProvider(TestRealmResourceTestProvider.class)
    public void rawQueryParamNamesResolveLikeInjectedParams(KeycloakRunner runner) {
        runner.run("start-dev");
        given().urlEncodingEnabled(false)
                .when().get("/realms/master/test-resources/query-params?%53AMLResponse=crafted%2B&SAMLResponse=signed%2B")
                .then().statusCode(200)
                .body("injectedSAMLResponse", Matchers.contains("crafted+", "signed+"))
                .body("decoded.SAMLResponse", Matchers.contains("crafted+", "signed+"))
                .body("raw.SAMLResponse", Matchers.contains("crafted%2B", "signed%2B"));
    }

    @Test
    @Launch({"start-dev", "--https-certificates-reload-period=wrong"})
    public void testHttpCertificateReloadPeriod(CLIResult result) {
        result.assertError("Invalid duration");
    }

    @Test
    public void httpStoreTypeValidation(KeycloakRunner runner) {
        CLIResult result = runner.run("start", "--https-key-store-file=not-there.ks", "--hostname-strict=false");
        result.assertExitCode(-1);
        result.assertError("Unable to determine 'https-key-store-type' automatically. Adjust the file extension or specify the property.");

        result = runner.run("start", "--https-trust-store-file=not-there.ks", "--hostname-strict=false");
        result.assertExitCode(-1);
        result.assertError("Unable to determine 'https-trust-store-type' automatically. Adjust the file extension or specify the property.");

        result = runner.run("start", "--https-key-store-file=not-there.ks", "--hostname-strict=false", "--https-key-store-type=jdk");
        result.assertExitCode(-1);
        result.assertMessage("cannot read the key store file");

        RawKeycloakDistribution rawDist = runner.getDistribution(RawKeycloakDistribution.class);
        rawDist.copyOrReplaceFileFromClasspath("/server.keystore.pkcs12", Path.of("conf", "server.p12"));
        Path truststorePath = rawDist.getDistPath().resolve("conf").resolve("server.p12").toAbsolutePath();

        result = runner.run("start", "--https-trust-store-file=" + truststorePath, "--hostname-strict=false");
        result.assertExitCode(-1);
        result.assertError("No trust store password provided");
    }
    
    @StopServer(Mode.MANUAL)
    @Test
    public void testEncryptedPemKeyFile(KeycloakRunner runner) throws Exception {
        RawKeycloakDistribution rawDist = runner.getDistribution(RawKeycloakDistribution.class);
        rawDist.copyOrReplaceFileFromClasspath("/encrypted-test.crt.pem", Path.of("conf", "tls.crt"));
        rawDist.copyOrReplaceFileFromClasspath("/encrypted-test.key.pem", Path.of("conf", "tls.key"));

        Path certPath = rawDist.getDistPath().resolve("conf").resolve("tls.crt").toAbsolutePath();
        Path keyPath = rawDist.getDistPath().resolve("conf").resolve("tls.key").toAbsolutePath();

        CLIResult result = runner.run("start", "--db=dev-file", "--hostname-strict=false", "--http-enabled=true",
                "--https-certificate-file=" + certPath,
                "--https-certificate-key-file=" + keyPath,
                "--https-certificate-key-file-password=testpassword");
        result.assertStarted();

        // verify the server is accessible and presents the expected certificate
        Vertx vertx = Vertx.vertx();
        try {
            HttpClient client = vertx.createHttpClient(new HttpClientOptions()
                    .setSsl(true).setTrustAll(true).setVerifyHost(false));
            try {
                var response = client.request(new RequestOptions()
                                .setServer(SocketAddress.inetSocketAddress(8443, "localhost"))
                                .setPort(8443).setSsl(true).setURI("/").setMethod(HttpMethod.GET))
                        .compose(HttpClientRequest::send)
                        .toCompletionStage().toCompletableFuture().get(10, TimeUnit.SECONDS);
                assertThat(response.statusCode(), Matchers.is(200));

                // verify the presented cert is the one from our encrypted PEM
                var certs = response.request().connection().peerCertificates();
                assertThat("Server should present exactly one certificate", certs.size(), Matchers.is(1));
                var x509 = (java.security.cert.X509Certificate) certs.get(0);
                assertThat("Certificate CN should be localhost",
                        x509.getSubjectX500Principal().getName(), containsString("CN=localhost"));
            } finally {
                client.close().toCompletionStage().toCompletableFuture().get(5, TimeUnit.SECONDS);
            }
        } finally {
            vertx.close().toCompletionStage().toCompletableFuture().get(5, TimeUnit.SECONDS);
        }
    }

    @StopServer(Mode.MANUAL)
    @Test
    @Launch({"start", "--db=dev-file", "--hostname-strict=false", "--http-enabled=true"})
    void testStartNonLocalHttps(CLIResult cliResult) {
        cliResult.assertStarted();
        
        // should not be directed to create an admin user - we can't be sure if a local proxy is being used
        when().get("https://localhost:8443/").then().statusCode(200).body(containsString("You will need local access"));
    }
    
    @StopServer(Mode.MANUAL)
    @Test
    @Launch({"start", "--db=dev-file", "--proxy-headers=forwarded", "--hostname-strict=false", "--http-enabled=true"})
    void testStartLocalHttps(CLIResult cliResult) {
        cliResult.assertStarted();
        
        // should be directed to create an admin user, as the request is not setting the proxy header
        when().get("https://localhost:8443/").then().statusCode(200).body(Matchers.not(containsString("You will need local access")));
    }

    @Test
    @Launch({"start-dev", "--shutdown-delay=1s", "--shutdown-timeout=0s"})
    public void testShutdownParametersValidValues() {
        // Test that valid shutdown parameters are accepted (including 0s)
        when().get("/realms/master").then().statusCode(200);
    }

    @Test
    public void testShutdownParametersNegativeValue(KeycloakRunner runner) {
        // Test that negative values are rejected
        CLIResult result = runner.run("start-dev", "--shutdown-delay=-1s");
        result.assertError("Invalid duration '-1s'. Duration must be zero or positive");
    }

}
