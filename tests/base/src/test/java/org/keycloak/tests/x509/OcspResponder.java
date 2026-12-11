package org.keycloak.tests.x509;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.security.GeneralSecurityException;

import com.sun.net.httpserver.HttpServer;
import org.bouncycastle.operator.OperatorCreationException;

/**
 * Serves an {@link OcspHandler} under the path of the OCSP responder URL that the client certificates of this package
 * contain.
 * <p>
 * Close the responder when the test is done. On the injected HTTP server it then removes what it registered, which
 * matters because that server is shared with all other tests.
 */
final class OcspResponder implements AutoCloseable {

    private static final String PATH = "/oscp";

    private final HttpServer httpServer;
    private final boolean ownHttpServer;
    private final OcspHandler handler;

    /**
     * Registers the responder on the given HTTP server, for a test that sets the responder URL in the authenticator
     * config.
     */
    OcspResponder(HttpServer httpServer, String responderCertPath, String responderKeyPath)
            throws OperatorCreationException, GeneralSecurityException, IOException {
        this(httpServer, false, new OcspHandler(responderCertPath, responderKeyPath));
    }

    private OcspResponder(HttpServer httpServer, boolean ownHttpServer, OcspHandler handler) {
        this.httpServer = httpServer;
        this.ownHttpServer = ownHttpServer;
        this.handler = handler;
        httpServer.createContext(PATH, handler);
    }

    /**
     * Starts the responder on its own HTTP server at http://localhost:8888/oscp, the OCSP responder URL that the
     * default client certificate contains, for a test in which the Keycloak server takes the URL from the certificate.
     * The injected HTTP server has another address. Closing the responder stops its server.
     */
    static OcspResponder startAtCertificateUrl(String responderCertPath, String responderKeyPath)
            throws OperatorCreationException, GeneralSecurityException, IOException {
        OcspHandler handler = new OcspHandler(responderCertPath, responderKeyPath);
        HttpServer httpServer = HttpServer.create(new InetSocketAddress("localhost", 8888), 0);
        httpServer.start();
        return new OcspResponder(httpServer, true, handler);
    }

    String getUrl() {
        InetSocketAddress address = httpServer.getAddress();
        return "http://" + address.getHostString() + ":" + address.getPort() + PATH;
    }

    /**
     * @see OcspHandler#getRequestCount()
     */
    int getRequestCount() {
        return handler.getRequestCount();
    }

    @Override
    public void close() {
        if (ownHttpServer) {
            httpServer.stop(0);
        } else {
            httpServer.removeContext(PATH);
        }
    }
}
