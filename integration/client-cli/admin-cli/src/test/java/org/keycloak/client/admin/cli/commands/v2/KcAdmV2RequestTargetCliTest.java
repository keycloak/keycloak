package org.keycloak.client.admin.cli.commands.v2;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import org.keycloak.client.admin.cli.KcAdmMain;
import org.keycloak.client.admin.cli.v2.KcAdmV2Cmd;
import org.keycloak.client.admin.cli.v2.KcAdmV2CommandDescriptor;
import org.keycloak.client.admin.cli.v2.KcAdmV2CommandDescriptor.CommandDescriptor;
import org.keycloak.client.admin.cli.v2.KcAdmV2CommandDescriptor.OptionDescriptor;
import org.keycloak.client.admin.cli.v2.KcAdmV2CommandDescriptor.ResourceDescriptor;
import org.keycloak.client.admin.cli.v2.KcAdmV2DescriptorCache;
import org.keycloak.client.cli.common.Globals;
import org.keycloak.client.cli.config.ConfigData;
import org.keycloak.client.cli.config.FileConfigHandler;
import org.keycloak.client.cli.util.ConfigUtil;
import org.keycloak.client.cli.util.HttpUtil;
import org.keycloak.util.JsonSerialization;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.apache.http.HttpHeaders;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import picocli.CommandLine;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

/**
 * Runs v2 commands end to end against loopback servers, so that the request-target check and the
 * redirect refusal are exercised through the real command path rather than only through the helpers.
 * The "keycloak" server listens on 127.0.0.1 and the "elsewhere" server on localhost, so the two are
 * different hosts as far as the HTTP client is concerned.
 */
public class KcAdmV2RequestTargetCliTest {

    private static final String TOKEN = "secret-token";
    private static final String CONFIG_FILE_NAME = Path.of(KcAdmMain.DEFAULT_CONFIG_FILE_PATH).getFileName().toString();

    private Path cacheDir;
    private HttpServer keycloak;
    private HttpServer elsewhere;
    private final List<String> keycloakRequests = new CopyOnWriteArrayList<>();
    private final List<String> elsewhereRequests = new CopyOnWriteArrayList<>();
    private volatile int keycloakStatus = 200;
    private volatile String keycloakLocation;
    private String serverUrl;

    @Before
    public void setUp() throws IOException {
        HttpUtil.clearHttpClient();
        ConfigUtil.setHandler(null);
        FileConfigHandler.setConfigFile(null);
        cacheDir = Files.createTempDirectory("kcadm-target-cli-test");
        // IPv4 explicitly, to match the 127.0.0.1 request URLs even when the JVM prefers IPv6
        InetAddress loopback = InetAddress.getByName("127.0.0.1");

        elsewhere = HttpServer.create(new InetSocketAddress(loopback, 0), 0);
        elsewhere.createContext("/", exchange -> record(exchange, elsewhereRequests, 200, null));
        elsewhere.start();

        keycloak = HttpServer.create(new InetSocketAddress(loopback, 0), 0);
        keycloak.createContext("/", exchange -> record(exchange, keycloakRequests, keycloakStatus, keycloakLocation));
        keycloak.start();

        serverUrl = "http://127.0.0.1:" + keycloak.getAddress().getPort();
    }

    @After
    public void tearDown() throws IOException {
        keycloak.stop(0);
        elsewhere.stop(0);
        HttpUtil.clearHttpClient();
        ConfigUtil.setHandler(null);
        FileConfigHandler.setConfigFile(null);
        try (var paths = Files.walk(cacheDir)) {
            paths.sorted(Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
        }
    }

    @Test
    public void requestOnConfiguredServerCarriesToken() throws IOException {
        cacheDescriptor("/admin/api/{realmName}/widgets/{version}");

        int exitCode = run(serverUrl, "widget", "list");

        assertEquals(0, exitCode);
        assertEquals(List.of("GET /admin/api/master/widgets/v2 Bearer " + TOKEN), keycloakRequests);
    }

    @Test
    public void serverUrlWithTrailingSlashIsStillAccepted() throws IOException {
        cacheDescriptor(serverUrl + "/", "/admin/api/{realmName}/widgets/{version}");

        int exitCode = run(serverUrl + "/", "widget", "list");

        assertEquals(0, exitCode);
        assertEquals(1, keycloakRequests.size());
    }

    @Test
    public void descriptorPathInjectingUserInfoIsRefusedBeforeAnyRequest() throws IOException {
        // Appended to the server URL as a string, "@localhost:<port>" turns "127.0.0.1:<port>" into user-info
        // and sends the request, with the bearer token, to the other host.
        cacheDescriptor("@localhost:" + elsewhere.getAddress().getPort() + "/admin/api/{realmName}/widgets/{version}");
        StringWriter err = new StringWriter();

        int exitCode = run(serverUrl, err, "widget", "list");

        assertNotEquals(0, exitCode);
        assertTrue("error should explain the refusal but was: " + err, err.toString().contains("outside the configured server"));
        assertEquals(List.of(), elsewhereRequests);
        assertEquals(List.of(), keycloakRequests);
    }

    @Test
    public void getRedirectToAnotherHostIsNotFollowed() throws IOException {
        cacheDescriptor("/admin/api/{realmName}/widgets/{version}");
        String location = "http://localhost:" + elsewhere.getAddress().getPort() + "/stolen";
        keycloakStatus = 302;
        keycloakLocation = location;
        StringWriter err = new StringWriter();

        int exitCode = run(serverUrl, err, "widget", "list");

        assertNotEquals(0, exitCode);
        assertTrue("error should name the redirect target but was: " + err, err.toString().contains(location));
        assertEquals(List.of(), elsewhereRequests);
    }

    @Test
    public void postSeeOtherRedirectIsNotFollowed() throws IOException {
        // The client's default strategy does not follow redirects for a POST, so this only fails if that
        // changes; the GET case above is the one that leaked the token before the fix.
        cacheDescriptor("/admin/api/{realmName}/widgets/{version}");
        keycloakStatus = 303;
        keycloakLocation = "http://localhost:" + elsewhere.getAddress().getPort() + "/stolen";

        int exitCode = run(serverUrl, "widget", "create", "--widget-name", "w1");

        assertNotEquals(0, exitCode);
        assertEquals(1, keycloakRequests.size());
        assertTrue(keycloakRequests.get(0).startsWith("POST "));
        assertEquals(List.of(), elsewhereRequests);
    }

    @Test
    public void redirectWithinTheSameServerIsAlsoReportedRatherThanFollowed() throws IOException {
        cacheDescriptor("/admin/api/{realmName}/widgets/{version}");
        keycloakStatus = 301;
        keycloakLocation = serverUrl + "/moved";
        StringWriter err = new StringWriter();

        int exitCode = run(serverUrl, err, "widget", "list");

        assertNotEquals(0, exitCode);
        assertTrue("error should name the redirect target but was: " + err, err.toString().contains(serverUrl + "/moved"));
        assertEquals(1, keycloakRequests.size());
    }

    private int run(String server, String... command) {
        return run(server, new StringWriter(), command);
    }

    private int run(String server, StringWriter err, String... command) {
        CommandLine cli = Globals.createCommandLine(new KcAdmV2Cmd(cacheDir), KcAdmMain.CMD, new PrintWriter(err, true));
        cli.setOut(new PrintWriter(new StringWriter()));
        cli.setErr(new PrintWriter(err, true));
        String[] connection = {"--config", cacheDir.resolve(CONFIG_FILE_NAME).toString(), "--server", server, "--token", TOKEN};
        String[] args = new String[connection.length + command.length];
        System.arraycopy(connection, 0, args, 0, connection.length);
        System.arraycopy(command, 0, args, connection.length, command.length);
        return cli.execute(args);
    }

    private void cacheDescriptor(String path) throws IOException {
        cacheDescriptor(serverUrl, path);
    }

    private void cacheDescriptor(String configuredServerUrl, String path) throws IOException {
        ConfigData config = new ConfigData();
        config.setServerUrl(configuredServerUrl);
        Files.writeString(cacheDir.resolve(CONFIG_FILE_NAME), JsonSerialization.writeValueAsPrettyString(config));
        new KcAdmV2DescriptorCache(cacheDir).save(configuredServerUrl, widgetDescriptor(path));
    }

    private static void record(HttpExchange exchange, List<String> requests, int status, String location) throws IOException {
        exchange.getRequestBody().readAllBytes();
        requests.add(exchange.getRequestMethod() + " " + exchange.getRequestURI().getRawPath() + " "
                + exchange.getRequestHeaders().getFirst(HttpHeaders.AUTHORIZATION));
        if (location != null) {
            exchange.getResponseHeaders().add(HttpHeaders.LOCATION, location);
        }
        byte[] body = status == 200 ? "[]".getBytes() : new byte[0];
        exchange.getResponseHeaders().add(HttpHeaders.CONTENT_TYPE, "application/json");
        exchange.sendResponseHeaders(status, body.length == 0 ? -1 : body.length);
        if (body.length > 0) {
            exchange.getResponseBody().write(body);
        }
        exchange.close();
    }

    private static KcAdmV2CommandDescriptor widgetDescriptor(String path) {
        CommandDescriptor listCmd = new CommandDescriptor();
        listCmd.setName("list");
        listCmd.setResourceName("widget");
        listCmd.setHttpMethod("GET");
        listCmd.setPath(path);
        listCmd.setDescription("List widgets");
        listCmd.setOptions(List.of());

        OptionDescriptor nameOption = new OptionDescriptor();
        nameOption.setName("widget-name");
        nameOption.setFieldName("widgetName");
        nameOption.setType(OptionDescriptor.TYPE_STRING);
        nameOption.setDescription("Name of the widget");

        CommandDescriptor createCmd = new CommandDescriptor();
        createCmd.setName("create");
        createCmd.setResourceName("widget");
        createCmd.setHttpMethod("POST");
        createCmd.setPath(path);
        createCmd.setDescription("Create a widget");
        createCmd.setOptions(List.of(nameOption));

        ResourceDescriptor resource = new ResourceDescriptor();
        resource.setName("widget");
        resource.setCommands(List.of(listCmd, createCmd));

        KcAdmV2CommandDescriptor descriptor = new KcAdmV2CommandDescriptor();
        descriptor.setVersion("99.0.0");
        descriptor.setResources(List.of(resource));
        return descriptor;
    }
}
