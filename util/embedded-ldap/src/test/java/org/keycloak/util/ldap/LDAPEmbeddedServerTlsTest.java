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
package org.keycloak.util.ldap;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;
import java.util.Hashtable;
import java.util.List;
import java.util.Properties;
import javax.naming.Context;
import javax.naming.NamingEnumeration;
import javax.naming.directory.SearchControls;
import javax.naming.directory.SearchResult;
import javax.naming.ldap.InitialLdapContext;
import javax.naming.ldap.LdapContext;
import javax.naming.ldap.StartTlsRequest;
import javax.naming.ldap.StartTlsResponse;
import javax.net.SocketFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

import org.keycloak.common.crypto.CryptoIntegration;
import org.keycloak.common.crypto.CryptoProvider;
import org.keycloak.crypto.def.DefaultCryptoProvider;

import org.apache.directory.server.protocol.shared.transport.Transport;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pins the TLS protocol versions the embedded LDAP server negotiates on both of its encrypted entry
 * points. ApacheDS defaults the LDAPS listener to {@code TLSv1, TLSv1.1, TLSv1.2} unless the transport
 * declares its own protocols, which silently caps LDAPS at TLS 1.2 and rules out any TLS 1.3 only
 * feature. StartTLS is configured separately by {@link TLS13StartTlsHandler} and is asserted here so a
 * change to one path cannot regress the other unnoticed.
 * <p>
 * It also covers hybrid post-quantum key exchange, which TLS 1.3 is a precondition for. Those assertions
 * run only where the runtime supports the group, never on a Java version, because the JEP 527 backports
 * landed in different update releases.
 */
public class LDAPEmbeddedServerTlsTest {

    private static final String STORE_PASSWORD = "embedded-ldap-test";

    /** The only hybrid group enabled by default in the JDKs that carry JEP 527 or one of its backports. */
    private static final String HYBRID_GROUP = "X25519MLKEM768";

    // From the default LDIF the embedded server imports.
    private static final String USER_DN = "uid=jbrown,ou=People,dc=keycloak,dc=org";
    private static final String USER_PASSWORD = "password";

    @TempDir
    static Path workDir;

    private static LDAPEmbeddedServer server;

    @BeforeAll
    static void startServer() throws Exception {
        Properties properties = new Properties();
        properties.setProperty(LDAPEmbeddedServer.PROPERTY_DSF, LDAPEmbeddedServer.DSF_INMEMORY);
        properties.setProperty(LDAPEmbeddedServer.PROPERTY_BIND_HOST, "localhost");
        // Bind both listeners to an ephemeral port so concurrent builds do not collide.
        properties.setProperty(LDAPEmbeddedServer.PROPERTY_BIND_PORT, "0");
        properties.setProperty(LDAPEmbeddedServer.PROPERTY_BIND_LDAPS_PORT, "0");
        properties.setProperty(LDAPEmbeddedServer.PROPERTY_ENABLE_SSL, "true");
        properties.setProperty(LDAPEmbeddedServer.PROPERTY_ENABLE_STARTTLS, "true");
        properties.setProperty("keystoreFile", createKeystore().toString());
        properties.setProperty("certificatePassword", STORE_PASSWORD);

        server = new LDAPEmbeddedServer(properties);
        server.init();
        server.start();
    }

    @AfterAll
    static void stopServer() throws Exception {
        if (server != null) {
            server.stop();
        }
    }

    @Test
    public void ldapsNegotiatesTls13WithADefaultClient() throws Exception {
        assertEquals("TLSv1.3", ldapsHandshake());
    }

    @Test
    public void ldapsAcceptsATls13OnlyClient() throws Exception {
        assertEquals("TLSv1.3", ldapsHandshake("TLSv1.3"));
    }

    @Test
    public void ldapsStillAcceptsATls12OnlyClient() throws Exception {
        assertEquals("TLSv1.2", ldapsHandshake("TLSv1.2"));
    }

    /**
     * A handshake alone does not prove the listener is usable: MINA's SSL filter also has to carry LDAP
     * traffic over the negotiated session. Bind and search over LDAPS with a stock JNDI client, which
     * now settles on TLS 1.3.
     */
    @Test
    public void ldapsCarriesLdapTrafficOverTls13() throws Exception {
        Hashtable<String, Object> env = new Hashtable<>();
        env.put(Context.INITIAL_CONTEXT_FACTORY, "com.sun.jndi.ldap.LdapCtxFactory");
        env.put(Context.PROVIDER_URL, "ldaps://localhost:" + port(true));
        env.put(Context.SECURITY_AUTHENTICATION, "simple");
        env.put(Context.SECURITY_PRINCIPAL, USER_DN);
        env.put(Context.SECURITY_CREDENTIALS, USER_PASSWORD);
        env.put("java.naming.ldap.factory.socket", TrustAllSocketFactory.class.getName());

        TrustAllSocketFactory.createdSocket = null;
        LdapContext context = new InitialLdapContext(env, null);
        try {
            SearchControls controls = new SearchControls();
            controls.setSearchScope(SearchControls.OBJECT_SCOPE);
            NamingEnumeration<SearchResult> results = context.search(USER_DN, "(objectClass=*)", controls);
            assertTrue(results.hasMore(), "Expected the bound user to be found over LDAPS");
            assertEquals(USER_DN, results.next().getNameInNamespace());
            assertEquals("TLSv1.3", TrustAllSocketFactory.createdSocket.getSession().getProtocol());
        } finally {
            context.close();
        }
    }

    @Test
    public void startTlsNegotiatesTls13WithADefaultClient() throws Exception {
        Hashtable<String, Object> env = new Hashtable<>();
        env.put(Context.INITIAL_CONTEXT_FACTORY, "com.sun.jndi.ldap.LdapCtxFactory");
        env.put(Context.PROVIDER_URL, "ldap://localhost:" + port(false));

        LdapContext context = new InitialLdapContext(env, null);
        try {
            StartTlsResponse startTls = (StartTlsResponse) context.extendedOperation(new StartTlsRequest());
            // The certificate is self-signed for a throwaway port, so neither trust nor the host name
            // can be verified. The protocol version is what this test is about.
            startTls.setHostnameVerifier((hostname, session) -> true);
            try {
                assertEquals("TLSv1.3", startTls.negotiate(trustAllContext().getSocketFactory()).getProtocol());
            } finally {
                startTls.close();
            }
        } finally {
            context.close();
        }
    }

    /**
     * The embedded server is the stand-in for a real directory server in the LDAP federation tests, so it
     * has to be able to complete a post-quantum handshake. Offering {@value #HYBRID_GROUP} and nothing else
     * makes the handshake itself the evidence that the group was negotiated: TLS 1.3 cannot select a group
     * the client never offered, and a HelloRetryRequest has nothing to fall back to. That matters because
     * the JDK exposes no API for reading back the negotiated group, and a handshake that is merely allowed
     * to downgrade proves nothing.
     */
    @Test
    @EnabledIf("isHybridKeyExchangeSupported")
    public void ldapsNegotiatesAHybridGroup() throws Exception {
        assertEquals("TLSv1.3", ldapsHandshake(new String[] { "TLSv1.3" }, new String[] { HYBRID_GROUP }));
    }

    /**
     * StartTLS reaches the same JSSE engine over a separate ApacheDS code path, through the API
     * {@code LDAPContextManager.startTLS()} uses, so it is asserted independently of LDAPS.
     */
    @Test
    @EnabledIf("isHybridKeyExchangeSupported")
    public void startTlsNegotiatesAHybridGroup() throws Exception {
        Hashtable<String, Object> env = new Hashtable<>();
        env.put(Context.INITIAL_CONTEXT_FACTORY, "com.sun.jndi.ldap.LdapCtxFactory");
        env.put(Context.PROVIDER_URL, "ldap://localhost:" + port(false));

        LdapContext context = new InitialLdapContext(env, null);
        try {
            StartTlsResponse startTls = (StartTlsResponse) context.extendedOperation(new StartTlsRequest());
            startTls.setHostnameVerifier((hostname, session) -> true);
            try {
                SSLSocketFactory factory = new ConstrainedSocketFactory(new String[] { "TLSv1.3" },
                        new String[] { HYBRID_GROUP });
                assertEquals("TLSv1.3", startTls.negotiate(factory).getProtocol());
            } finally {
                startTls.close();
            }
        } finally {
            context.close();
        }
    }

    /**
     * Whether this JVM offers {@value #HYBRID_GROUP} by default. Both ends of these tests run in it, so one
     * probe gates client and server alike. A JDK without the group silently drops it from
     * {@code SSLParameters.setNamedGroups} (JDK-8389911) and falls back to a classical group, which would
     * make the assertions above vacuous rather than failing.
     */
    static boolean isHybridKeyExchangeSupported() {
        try {
            String[] groups = SSLContext.getDefault().getDefaultSSLParameters().getNamedGroups();
            return groups != null && List.of(groups).contains(HYBRID_GROUP);
        } catch (Exception e) {
            return false;
        }
    }

    private static String ldapsHandshake(String... enabledProtocols) throws Exception {
        return ldapsHandshake(enabledProtocols, null);
    }

    private static String ldapsHandshake(String[] enabledProtocols, String[] namedGroups) throws Exception {
        try (SSLSocket socket = (SSLSocket) trustAllContext().getSocketFactory().createSocket("localhost", port(true))) {
            configure(socket, enabledProtocols, namedGroups);
            socket.startHandshake();
            return socket.getSession().getProtocol();
        }
    }

    private static void configure(SSLSocket socket, String[] enabledProtocols, String[] namedGroups) {
        SSLParameters parameters = socket.getSSLParameters();
        if (enabledProtocols != null && enabledProtocols.length > 0) {
            parameters.setProtocols(enabledProtocols);
        }
        if (namedGroups != null) {
            parameters.setNamedGroups(namedGroups);
        }
        socket.setSSLParameters(parameters);
    }

    private static int port(boolean ssl) {
        Transport transport = List.of(server.ldapServer.getTransports()).stream()
                .filter(candidate -> candidate.isSSLEnabled() == ssl)
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("No " + (ssl ? "LDAPS" : "LDAP") + " transport"));
        return ((InetSocketAddress) transport.getAcceptor().getLocalAddress()).getPort();
    }

    /**
     * Supplies the trust-all socket factory to the JNDI LDAPS provider, which instantiates it reflectively
     * through {@code getDefault()}.
     */
    public static final class TrustAllSocketFactory extends SSLSocketFactory {

        /** The last socket this factory created. */
        static volatile SSLSocket createdSocket;

        private final SSLSocketFactory delegate;

        public TrustAllSocketFactory() {
            try {
                delegate = trustAllContext().getSocketFactory();
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }

        public static SocketFactory getDefault() {
            return new TrustAllSocketFactory();
        }

        @Override
        public String[] getDefaultCipherSuites() {
            return delegate.getDefaultCipherSuites();
        }

        @Override
        public String[] getSupportedCipherSuites() {
            return delegate.getSupportedCipherSuites();
        }

        @Override
        public Socket createSocket(Socket socket, String host, int port, boolean autoClose) throws IOException {
            return record(delegate.createSocket(socket, host, port, autoClose));
        }

        @Override
        public Socket createSocket(String host, int port) throws IOException {
            return record(delegate.createSocket(host, port));
        }

        @Override
        public Socket createSocket(String host, int port, InetAddress localHost, int localPort) throws IOException {
            return record(delegate.createSocket(host, port, localHost, localPort));
        }

        @Override
        public Socket createSocket(InetAddress host, int port) throws IOException {
            return record(delegate.createSocket(host, port));
        }

        @Override
        public Socket createSocket(InetAddress address, int port, InetAddress localAddress, int localPort) throws IOException {
            return record(delegate.createSocket(address, port, localAddress, localPort));
        }

        private static Socket record(Socket socket) {
            createdSocket = (SSLSocket) socket;
            return socket;
        }
    }

    /**
     * Applies TLS protocols and named groups to every socket it creates. {@code StartTlsResponse.negotiate()}
     * takes a factory rather than a socket, so this is the only way to constrain what the StartTLS
     * ClientHello offers.
     */
    private static final class ConstrainedSocketFactory extends SSLSocketFactory {

        private final SSLSocketFactory delegate;
        private final String[] enabledProtocols;
        private final String[] namedGroups;

        private ConstrainedSocketFactory(String[] enabledProtocols, String[] namedGroups) throws Exception {
            this.delegate = trustAllContext().getSocketFactory();
            this.enabledProtocols = enabledProtocols;
            this.namedGroups = namedGroups;
        }

        @Override
        public String[] getDefaultCipherSuites() {
            return delegate.getDefaultCipherSuites();
        }

        @Override
        public String[] getSupportedCipherSuites() {
            return delegate.getSupportedCipherSuites();
        }

        @Override
        public Socket createSocket(Socket socket, String host, int port, boolean autoClose) throws IOException {
            return constrain(delegate.createSocket(socket, host, port, autoClose));
        }

        @Override
        public Socket createSocket(String host, int port) throws IOException {
            return constrain(delegate.createSocket(host, port));
        }

        @Override
        public Socket createSocket(String host, int port, InetAddress localHost, int localPort) throws IOException {
            return constrain(delegate.createSocket(host, port, localHost, localPort));
        }

        @Override
        public Socket createSocket(InetAddress host, int port) throws IOException {
            return constrain(delegate.createSocket(host, port));
        }

        @Override
        public Socket createSocket(InetAddress address, int port, InetAddress localAddress, int localPort) throws IOException {
            return constrain(delegate.createSocket(address, port, localAddress, localPort));
        }

        private Socket constrain(Socket socket) {
            configure((SSLSocket) socket, enabledProtocols, namedGroups);
            return socket;
        }
    }

    private static SSLContext trustAllContext() throws Exception {
        TrustManager trustAll = new X509TrustManager() {
            @Override
            public void checkClientTrusted(X509Certificate[] chain, String authType) {
            }

            @Override
            public void checkServerTrusted(X509Certificate[] chain, String authType) {
            }

            @Override
            public X509Certificate[] getAcceptedIssuers() {
                return new X509Certificate[0];
            }
        };
        SSLContext context = SSLContext.getInstance("TLS");
        context.init(null, new TrustManager[] { trustAll }, new SecureRandom());
        return context;
    }

    private static Path createKeystore() throws Exception {
        if (!CryptoIntegration.isInitialised()) {
            CryptoIntegration.setProvider(new DefaultCryptoProvider());
        }
        CryptoProvider crypto = CryptoIntegration.getProvider();

        KeyPairGenerator generator = crypto.getKeyPairGen("RSA");
        generator.initialize(2048);
        KeyPair keyPair = generator.generateKeyPair();
        X509Certificate certificate = crypto.getCertificateUtils().generateV1SelfSignedCertificate(keyPair, "localhost");

        // ApacheDS loads the keystore with KeyStore.getDefaultType(), so it has to be written in that format.
        KeyStore keyStore = KeyStore.getInstance(KeyStore.getDefaultType());
        keyStore.load(null, STORE_PASSWORD.toCharArray());
        keyStore.setKeyEntry("localhost", keyPair.getPrivate(), STORE_PASSWORD.toCharArray(),
                new X509Certificate[] { certificate });

        Path path = workDir.resolve("embedded-ldap-keystore");
        try (OutputStream output = Files.newOutputStream(path)) {
            keyStore.store(output, STORE_PASSWORD.toCharArray());
        }
        return path;
    }
}
