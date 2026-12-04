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
package org.keycloak.it.cli.dist;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLServerSocket;
import javax.net.ssl.SSLSocket;

/**
 * A server accepting TLS connections and recording the key exchange groups offered by the client and the group
 * negotiated. It does not speak any application protocol, apart from what a client needs before it starts the TLS
 * handshake, so the client fails once the handshake is over.
 * <p>
 * The server enables both classical and hybrid groups, with the classical ones first, so a hybrid group is negotiated
 * only if the client prefers it.
 * <p>
 * As JSSE does not expose the negotiated group, the connections are passed through to a regular TLS server and the
 * hello messages, which are not encrypted, are read on the way.
 */
public class FakeTlsServer implements AutoCloseable {

    /**
     * What the client and the server exchange before the TLS handshake.
     */
    public enum Preamble {
        /** TLS from the first byte */
        NONE,
        /** The SSLRequest of the client answered with 'S' */
        POSTGRESQL,
        /** The initial handshake of the server followed by the SSLRequest of the client, used by MySQL and MariaDB */
        MYSQL
    }

    /**
     * @param offeredGroups the groups supported by the client, in the order of its preference
     * @param keyShares the groups the client sent a key share for
     * @param negotiatedGroup the group selected by the server, {@code null} if the server refused the handshake
     */
    public record Handshake(List<String> offeredGroups, List<String> keyShares, String negotiatedGroup) {
    }

    public static final List<String> HYBRID_GROUPS = List.of("X25519MLKEM768", "SecP256r1MLKEM768", "SecP384r1MLKEM1024");

    private static final String[] SERVER_GROUPS = {"x25519", "secp256r1", "X25519MLKEM768", "SecP256r1MLKEM768", "SecP384r1MLKEM1024"};

    private static final Map<Integer, String> GROUP_NAMES = Map.ofEntries(
            Map.entry(0x0017, "secp256r1"), Map.entry(0x0018, "secp384r1"), Map.entry(0x0019, "secp521r1"),
            Map.entry(0x001d, "x25519"), Map.entry(0x001e, "x448"),
            Map.entry(0x0100, "ffdhe2048"), Map.entry(0x0101, "ffdhe3072"), Map.entry(0x0102, "ffdhe4096"),
            Map.entry(0x0103, "ffdhe6144"), Map.entry(0x0104, "ffdhe8192"),
            Map.entry(0x11eb, "SecP256r1MLKEM768"), Map.entry(0x11ec, "X25519MLKEM768"), Map.entry(0x11ed, "SecP384r1MLKEM1024"));

    private static final String HOST = "127.0.0.1";
    private static final String KEYSTORE = "/server.keystore";
    private static final char[] KEYSTORE_PASSWORD = "password".toCharArray();
    private static final int TIMEOUT_MILLIS = 10000;

    private static final int RECORD_HEADER_LENGTH = 5;
    private static final int RECORD_HANDSHAKE = 22;
    private static final int HANDSHAKE_CLIENT_HELLO = 1;
    private static final int HANDSHAKE_SERVER_HELLO = 2;
    private static final int EXTENSION_SUPPORTED_GROUPS = 10;
    private static final int EXTENSION_KEY_SHARE = 51;

    private final Preamble preamble;
    private final ServerSocket frontend;
    private final SSLServerSocket backend;
    private final BlockingQueue<Handshake> handshakes = new LinkedBlockingQueue<>();
    private final ExecutorService executor = Executors.newCachedThreadPool(runnable -> {
        Thread thread = new Thread(runnable, "fake-tls-server");
        thread.setDaemon(true);
        return thread;
    });

    public FakeTlsServer() {
        this(Preamble.NONE);
    }

    public FakeTlsServer(Preamble preamble) {
        this.preamble = preamble;
        try {
            KeyStore keyStore = KeyStore.getInstance("PKCS12");
            try (InputStream is = FakeTlsServer.class.getResourceAsStream(KEYSTORE)) {
                keyStore.load(is, KEYSTORE_PASSWORD);
            }
            KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
            kmf.init(keyStore, KEYSTORE_PASSWORD);
            SSLContext context = SSLContext.getInstance("TLS");
            context.init(kmf.getKeyManagers(), null, null);

            backend = (SSLServerSocket) context.getServerSocketFactory().createServerSocket(0, 50, InetAddress.getByName(HOST));
            SSLParameters parameters = backend.getSSLParameters();
            parameters.setProtocols(new String[] {"TLSv1.3"});
            // SSLParameters.setNamedGroups() is available since Java 20
            SSLParameters.class.getMethod("setNamedGroups", String[].class).invoke(parameters, (Object) SERVER_GROUPS);
            backend.setSSLParameters(parameters);

            frontend = new ServerSocket(0, 50, InetAddress.getByName(HOST));
        } catch (Exception e) {
            throw new IllegalStateException("Failed to start the server", e);
        }
        executor.submit(this::acceptBackend);
        executor.submit(this::acceptFrontend);
    }

    public String getHost() {
        return HOST;
    }

    public int getPort() {
        return frontend.getLocalPort();
    }

    /**
     * @return the first handshake recorded, or {@code null} if no client started one in time
     */
    public Handshake awaitHandshake(Duration timeout) throws InterruptedException {
        return handshakes.poll(timeout.toMillis(), TimeUnit.MILLISECONDS);
    }

    @Override
    public void close() throws IOException {
        executor.shutdownNow();
        frontend.close();
        backend.close();
    }

    private void acceptBackend() {
        while (!backend.isClosed()) {
            try {
                SSLSocket socket = (SSLSocket) backend.accept();
                executor.submit(() -> {
                    try (socket) {
                        socket.setSoTimeout(TIMEOUT_MILLIS);
                        socket.startHandshake();
                        // nothing to say, waiting for the client to give up
                        socket.getInputStream().read();
                    } catch (IOException ignored) {
                        // the client did not complete the handshake or closed the connection
                    }
                });
            } catch (IOException ignored) {
                // closed
            }
        }
    }

    private void acceptFrontend() {
        while (!frontend.isClosed()) {
            try {
                Socket client = frontend.accept();
                executor.submit(() -> serve(client));
            } catch (IOException ignored) {
                // closed
            }
        }
    }

    private void serve(Socket client) {
        try (client; Socket server = new Socket(HOST, backend.getLocalPort())) {
            client.setSoTimeout(TIMEOUT_MILLIS);
            server.setSoTimeout(TIMEOUT_MILLIS);
            exchangePreamble(client);

            ByteArrayOutputStream fromClient = new ByteArrayOutputStream();
            ByteArrayOutputStream fromServer = new ByteArrayOutputStream();
            boolean[] recorded = {false};
            Runnable record = () -> {
                synchronized (recorded) {
                    if (recorded[0]) {
                        return;
                    }
                    byte[] clientHello = firstRecord(fromClient);
                    byte[] serverReply = firstRecord(fromServer);
                    if (clientHello != null && serverReply != null) {
                        recorded[0] = true;
                        handshakes.add(new Handshake(
                                groups(clientHello, HANDSHAKE_CLIENT_HELLO, EXTENSION_SUPPORTED_GROUPS),
                                groups(clientHello, HANDSHAKE_CLIENT_HELLO, EXTENSION_KEY_SHARE),
                                groups(serverReply, HANDSHAKE_SERVER_HELLO, EXTENSION_KEY_SHARE).stream().findFirst().orElse(null)));
                    }
                }
            };

            var toServer = executor.submit(() -> pump(client, server, fromClient, record));
            pump(server, client, fromServer, record);
            toServer.cancel(true);
        } catch (Exception ignored) {
            // the client gave up
        }
    }

    private void exchangePreamble(Socket client) throws IOException {
        switch (preamble) {
            case POSTGRESQL -> {
                new DataInputStream(client.getInputStream()).readFully(new byte[8]);
                client.getOutputStream().write('S');
                client.getOutputStream().flush();
            }
            case MYSQL -> {
                client.getOutputStream().write(mysqlInitialHandshake());
                client.getOutputStream().flush();
                DataInputStream in = new DataInputStream(client.getInputStream());
                byte[] header = new byte[4];
                in.readFully(header);
                in.readFully(new byte[(header[0] & 0xff) | (header[1] & 0xff) << 8 | (header[2] & 0xff) << 16]);
            }
            default -> {
            }
        }
    }

    /**
     * A minimal initial handshake packet (protocol version 10) advertising TLS support.
     */
    private static byte[] mysqlInitialHandshake() throws IOException {
        int capabilities = 0x00000200 /* protocol 4.1 */ | 0x00000800 /* SSL */ | 0x00008000 /* secure connection */ | 0x00080000 /* plugin auth */;

        ByteArrayOutputStream payload = new ByteArrayOutputStream();
        payload.write(10);
        payload.write("8.0.0\0".getBytes(StandardCharsets.US_ASCII));
        payload.write(new byte[] {1, 0, 0, 0}); // connection id
        payload.write("12345678".getBytes(StandardCharsets.US_ASCII)); // auth plugin data, part 1
        payload.write(0);
        payload.write(capabilities & 0xff);
        payload.write(capabilities >> 8 & 0xff);
        payload.write(33); // utf8
        payload.write(new byte[] {2, 0}); // status
        payload.write(capabilities >> 16 & 0xff);
        payload.write(capabilities >> 24 & 0xff);
        payload.write(21); // auth plugin data length
        payload.write(new byte[10]);
        payload.write("123456789012\0".getBytes(StandardCharsets.US_ASCII)); // auth plugin data, part 2
        payload.write("mysql_native_password\0".getBytes(StandardCharsets.US_ASCII));

        ByteArrayOutputStream packet = new ByteArrayOutputStream();
        packet.write(payload.size() & 0xff);
        packet.write(payload.size() >> 8 & 0xff);
        packet.write(payload.size() >> 16 & 0xff);
        packet.write(0); // sequence id
        payload.writeTo(packet);
        return packet.toByteArray();
    }

    private static void pump(Socket from, Socket to, ByteArrayOutputStream recording, Runnable onData) {
        byte[] buffer = new byte[8192];
        try {
            InputStream in = from.getInputStream();
            OutputStream out = to.getOutputStream();
            int read;
            while ((read = in.read(buffer)) != -1) {
                synchronized (recording) {
                    recording.write(buffer, 0, read);
                }
                onData.run();
                out.write(buffer, 0, read);
                out.flush();
            }
        } catch (IOException ignored) {
            // one of the sides closed the connection
        } finally {
            try {
                to.close();
            } catch (IOException ignored) {
                // already closed
            }
        }
    }

    // ---- parsing of the hello messages ----

    /**
     * @return the first TLS record received, or {@code null} if it is not complete yet
     */
    private static byte[] firstRecord(ByteArrayOutputStream recording) {
        byte[] data;
        synchronized (recording) {
            data = recording.toByteArray();
        }
        if (data.length < RECORD_HEADER_LENGTH) {
            return null;
        }
        int length = RECORD_HEADER_LENGTH + ((data[3] & 0xff) << 8 | data[4] & 0xff);
        return data.length < length ? null : java.util.Arrays.copyOf(data, length);
    }

    /**
     * @return the groups in the given extension of a hello message, an empty list if the record is not such a message
     */
    private static List<String> groups(byte[] record, int handshakeType, int extensionType) {
        List<String> groups = new ArrayList<>();
        ByteBuffer buffer = ByteBuffer.wrap(record);
        if (buffer.get() != RECORD_HANDSHAKE) {
            return groups;
        }
        buffer.position(RECORD_HEADER_LENGTH);
        if (buffer.get() != handshakeType) {
            return groups;
        }
        skip(buffer, 3 /* length */ + 2 /* version */ + 32 /* random */);
        skip(buffer, buffer.get() & 0xff); // session id
        if (handshakeType == HANDSHAKE_CLIENT_HELLO) {
            skip(buffer, buffer.getShort() & 0xffff); // cipher suites
            skip(buffer, buffer.get() & 0xff); // compression methods
        } else {
            skip(buffer, 2 /* cipher suite */ + 1 /* compression method */);
        }

        int extensionsEnd = (buffer.getShort() & 0xffff) + buffer.position();
        while (buffer.position() < extensionsEnd) {
            int type = buffer.getShort() & 0xffff;
            int end = (buffer.getShort() & 0xffff) + buffer.position();
            if (type == extensionType) {
                if (handshakeType == HANDSHAKE_SERVER_HELLO) {
                    // the selected group, followed by the key share unless it is a HelloRetryRequest
                    groups.add(groupName(buffer.getShort()));
                } else {
                    skip(buffer, 2); // length of the list
                    while (buffer.position() < end) {
                        groups.add(groupName(buffer.getShort()));
                        if (extensionType == EXTENSION_KEY_SHARE) {
                            skip(buffer, buffer.getShort() & 0xffff); // key share
                        }
                    }
                }
            }
            buffer.position(end);
        }
        return groups;
    }

    private static void skip(ByteBuffer buffer, int length) {
        buffer.position(buffer.position() + length);
    }

    private static String groupName(short id) {
        return GROUP_NAMES.getOrDefault(id & 0xffff, "0x%04x".formatted(id & 0xffff));
    }
}
