package org.keycloak.client.cli.util;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.apache.http.HttpHeaders;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;

public class HttpUtilRedirectTest {

    private HttpServer origin;
    private HttpServer other;
    private final AtomicReference<String> authorizationSeenByOther = new AtomicReference<>();
    private volatile boolean otherWasCalled;

    @Before
    public void setUp() throws IOException {
        HttpUtil.clearHttpClient();
        // IPv4 explicitly, to match the 127.0.0.1 request URLs even when the JVM prefers IPv6
        InetAddress loopback = InetAddress.getByName("127.0.0.1");

        other = HttpServer.create(new InetSocketAddress(loopback, 0), 0);
        other.createContext("/", exchange -> {
            otherWasCalled = true;
            authorizationSeenByOther.set(exchange.getRequestHeaders().getFirst(HttpHeaders.AUTHORIZATION));
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
        });
        other.start();

        origin = HttpServer.create(new InetSocketAddress(loopback, 0), 0);
        origin.createContext("/", exchange -> {
            exchange.getResponseHeaders().add(HttpHeaders.LOCATION,
                    "http://localhost:" + other.getAddress().getPort() + "/stolen");
            exchange.sendResponseHeaders(302, -1);
            exchange.close();
        });
        origin.createContext("/see-other", exchange -> redirectToOther(exchange, 303));
        origin.createContext("/temporary", exchange -> redirectToOther(exchange, 307));
        origin.createContext("/permanent", exchange -> redirectToOther(exchange, 308));
        origin.createContext("/same-host", exchange -> {
            exchange.getResponseHeaders().add(HttpHeaders.LOCATION, originUrl("/final"));
            exchange.sendResponseHeaders(302, -1);
            exchange.close();
        });
        origin.createContext("/final", exchange -> {
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
        });
        origin.start();
    }

    @After
    public void tearDown() {
        origin.stop(0);
        other.stop(0);
        HttpUtil.clearHttpClient();
    }

    @Test
    public void redirectIsNotFollowedWhenDisabled() throws IOException {
        Headers headers = new Headers();
        headers.add(HttpHeaders.AUTHORIZATION, "Bearer secret-token");
        String url = "http://127.0.0.1:" + origin.getAddress().getPort() + "/admin";

        HeadersBodyStatus response = HttpUtil.doRequest("get", url, new HeadersBody(headers), true, false);

        assertEquals(302, response.getStatusCode());
        assertFalse(otherWasCalled);
        assertNull(authorizationSeenByOther.get());
    }

    @Test
    public void postSeeOtherIsNotFollowedWhenDisabled() throws IOException {
        // The client's default strategy only follows redirects for GET and HEAD, so this guards against a later
        // switch to a lax strategy or another client rather than against today's behaviour.
        HeadersBodyStatus response = HttpUtil.doRequest("post", originUrl("/see-other"), withTokenAndBody(), true, false);

        assertEquals(303, response.getStatusCode());
        assertFalse(otherWasCalled);
    }

    @Test
    public void putTemporaryRedirectIsNotFollowedWhenDisabled() throws IOException {
        // Like the POST case, this only fails if the client starts following redirects for unsafe methods.
        HeadersBodyStatus response = HttpUtil.doRequest("put", originUrl("/temporary"), withTokenAndBody(), true, false);

        assertEquals(307, response.getStatusCode());
        assertFalse(otherWasCalled);
    }

    @Test
    public void getTemporaryRedirectIsNotFollowedWhenDisabled() throws IOException {
        HeadersBodyStatus response = HttpUtil.doRequest("get", originUrl("/temporary"), new HeadersBody(withToken()), true, false);

        assertEquals(307, response.getStatusCode());
        assertFalse(otherWasCalled);
    }

    @Test
    public void getPermanentRedirectIsNotFollowedWhenDisabled() throws IOException {
        HeadersBodyStatus response = HttpUtil.doRequest("get", originUrl("/permanent"), new HeadersBody(withToken()), true, false);

        assertEquals(308, response.getStatusCode());
        assertFalse(otherWasCalled);
    }

    @Test
    public void redirectLocationIsReturnedWhenNotFollowed() throws IOException {
        HeadersBodyStatus response = HttpUtil.doRequest("get", originUrl("/admin"), new HeadersBody(withToken()), true, false);

        assertEquals("http://localhost:" + other.getAddress().getPort() + "/stolen",
                response.getHeaders().get(HttpHeaders.LOCATION).getValue());
    }

    @Test
    public void defaultRequestStillFollowsSameHostRedirect() throws IOException {
        // The v1 commands rely on the original behaviour, so the four-argument overload must keep following.
        HeadersBodyStatus response = HttpUtil.doRequest("get", originUrl("/same-host"), new HeadersBody(new Headers()), true);

        assertEquals(200, response.getStatusCode());
    }

    @Test
    public void disablingRedirectsForOneRequestDoesNotAffectTheSharedClient() throws IOException {
        HttpUtil.doRequest("get", originUrl("/same-host"), new HeadersBody(new Headers()), true, false);

        HeadersBodyStatus response = HttpUtil.doRequest("get", originUrl("/same-host"), new HeadersBody(new Headers()));

        assertEquals(200, response.getStatusCode());
    }

    private String originUrl(String path) {
        return "http://127.0.0.1:" + origin.getAddress().getPort() + path;
    }

    private void redirectToOther(HttpExchange exchange, int status) throws IOException {
        exchange.getRequestBody().readAllBytes();
        exchange.getResponseHeaders().add(HttpHeaders.LOCATION, "http://localhost:" + other.getAddress().getPort() + "/stolen");
        exchange.sendResponseHeaders(status, -1);
        exchange.close();
    }

    private static Headers withToken() {
        Headers headers = new Headers();
        headers.add(HttpHeaders.AUTHORIZATION, "Bearer secret-token");
        return headers;
    }

    private static HeadersBody withTokenAndBody() {
        Headers headers = withToken();
        headers.add(HttpHeaders.CONTENT_TYPE, "application/json");
        return new HeadersBody(headers, new ByteArrayInputStream("{}".getBytes(StandardCharsets.UTF_8)));
    }
}
