package org.keycloak.tests.x509;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import org.keycloak.testframework.util.HttpServerUtil;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;

/**
 * Serves the CRL files of this package over HTTP. Every standard CRL file is available under its file name.
 * A path is given without the leading slash, like the CRL file name constants.
 * <p>
 * Close the responder when the test is done. It then removes everything it registered, which matters on the injected
 * HTTP server because that server is shared with all other tests.
 */
final class CrlResponder implements AutoCloseable {

    // Every response closes its connection, so that each request of the Keycloak server opens a new connection, as on the
    // old test server, which did not reuse connections. Otherwise a request to a server that a test started again on the
    // same port first goes to the pooled connection of the stopped server.
    private static final Map<String, List<String>> RESPONSE_HEADERS = Map.of(
            "Content-Type", List.of("application/pkix-crl"),
            "Connection", List.of("close"));

    private static final List<String> STANDARD_CRL_FILES = List.of(
            AbstractX509AuthenticationTest.EMPTY_CRL_PATH,
            AbstractX509AuthenticationTest.EMPTY_EXPIRED_CRL_PATH,
            AbstractX509AuthenticationTest.INTERMEDIATE_CA_CRL_PATH,
            AbstractX509AuthenticationTest.INTERMEDIATE_CA_INVALID_SIGNATURE_CRL_PATH,
            AbstractX509AuthenticationTest.INTERMEDIATE_CA_3_CRL_PATH,
            AbstractX509AuthenticationTest.INVALID_CRL_PATH);

    private final HttpServer httpServer;
    private final boolean ownHttpServer;
    private final Map<String, CrlHandler> handlers = new HashMap<>();

    CrlResponder(HttpServer httpServer) {
        this(httpServer, false);
    }

    private CrlResponder(HttpServer httpServer, boolean ownHttpServer) {
        this.httpServer = httpServer;
        this.ownHttpServer = ownHttpServer;
        try {
            STANDARD_CRL_FILES.forEach(crlFileName -> addHandler(crlFileName, crlFileName));
        } catch (RuntimeException e) {
            close();
            throw e;
        }
    }

    /**
     * Starts a responder on its own HTTP server at localhost:8889, the address of the CRL distribution points that the
     * default client certificate contains: http://localhost:8889/empty.crl and http://localhost:8889/intermediate-ca.crl.
     * The injected HTTP server has another address. Closing the responder stops its server.
     */
    static CrlResponder startAtDistributionPoints() throws IOException {
        HttpServer httpServer = HttpServer.create(new InetSocketAddress("localhost", 8889), 0);
        httpServer.start();
        return new CrlResponder(httpServer, true);
    }

    String getUrl(String path) {
        InetSocketAddress address = httpServer.getAddress();
        return "http://" + address.getHostString() + ":" + address.getPort() + "/" + path;
    }

    void addHandler(String path, String crlFileName) {
        CrlHandler handler = new CrlHandler(readCrl(crlFileName));
        httpServer.createContext("/" + path, handler);
        handlers.put(path, handler);
    }

    void removeHandler(String path) {
        if (handlers.remove(path) != null) {
            httpServer.removeContext("/" + path);
        }
    }

    void setCrlForHandler(String path, String crlFileName) {
        getHandler(path).crl = readCrl(crlFileName);
    }

    /**
     * @return the number of requests the handler of the path has answered
     */
    int getCounter(String path) {
        return getHandler(path).counter.get();
    }

    @Override
    public void close() {
        List.copyOf(handlers.keySet()).forEach(this::removeHandler);
        if (ownHttpServer) {
            httpServer.stop(0);
        }
    }

    private CrlHandler getHandler(String path) {
        CrlHandler handler = handlers.get(path);
        if (handler == null) {
            throw new IllegalArgumentException("No CRL handler is registered for path " + path);
        }
        return handler;
    }

    private static byte[] readCrl(String crlFileName) {
        try (InputStream crl = CrlResponder.class.getResourceAsStream(crlFileName)) {
            if (crl == null) {
                throw new IllegalArgumentException("CRL file not found next to " + CrlResponder.class.getName() + ": " + crlFileName);
            }
            return crl.readAllBytes();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static final class CrlHandler implements HttpHandler {

        private final AtomicInteger counter = new AtomicInteger();
        // The test thread switches the CRL while the HTTP server thread serves it.
        private volatile byte[] crl;

        private CrlHandler(byte[] crl) {
            this.crl = crl;
        }

        @Override
        public void handle(HttpExchange exchange) {
            counter.incrementAndGet();
            HttpServerUtil.sendResponse(exchange, 200, RESPONSE_HEADERS, crl);
        }
    }
}
