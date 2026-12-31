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
import static org.junit.Assert.assertFalse;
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
    private String otherServerUrl;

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
        otherServerUrl = "http://localhost:" + elsewhere.getAddress().getPort();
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
        assertTrue("error should explain the refusal but was: " + err, err.toString().contains("outside the Admin API"));
        assertEquals(List.of(), elsewhereRequests);
        assertEquals(List.of(), keycloakRequests);
    }

    @Test
    public void descriptorPathOutsideAdminApiIsRefusedBeforeAnyRequest() throws IOException {
        // Same host, but not an Admin API v2 endpoint: a descriptor must not turn "list" into a call elsewhere.
        cacheDescriptor("/admin/realms/{realmName}/users");
        StringWriter err = new StringWriter();

        int exitCode = run(serverUrl, err, "widget", "list");

        assertNotEquals(0, exitCode);
        assertTrue("error should explain the refusal but was: " + err, err.toString().contains("outside the Admin API"));
        assertEquals(List.of(), keycloakRequests);
    }

    @Test
    public void descriptorPathWithNonAsciiCharactersIsRefusedBeforeAnyRequest() throws IOException {
        // The HTTP client would send each U+042E as "." because of the empty segment, turning this path into
        // /admin/api/master/../../../realms/v2 on the wire.
        cacheDescriptor("/admin/api/{realmName}//\u042E\u042E/\u042E\u042E/\u042E\u042E/realms/{version}");
        StringWriter err = new StringWriter();

        int exitCode = run(serverUrl, err, "widget", "list");

        assertNotEquals(0, exitCode);
        assertTrue("error should explain the refusal but was: " + err, err.toString().contains("outside the Admin API"));
        assertEquals(List.of(), keycloakRequests);
    }

    @Test
    public void nonAsciiRealmNameIsSentPercentEncoded() throws IOException {
        cacheDescriptor("/admin/api/{realmName}/widgets/{version}");

        int exitCode = run(serverUrl, "-r", "r\u00E9alm", "widget", "list");

        assertEquals(0, exitCode);
        assertEquals(List.of("GET /admin/api/r%C3%A9alm/widgets/v2 Bearer " + TOKEN), keycloakRequests);
    }

    @Test
    public void descriptorPathForAnotherRealmIsRefusedBeforeAnyRequest() throws IOException {
        cacheDescriptor("/admin/api/other-realm/widgets/{version}");
        StringWriter err = new StringWriter();

        int exitCode = run(serverUrl, err, "widget", "list");

        assertNotEquals(0, exitCode);
        assertTrue("error should explain the refusal but was: " + err, err.toString().contains("outside the Admin API"));
        assertEquals(List.of(), keycloakRequests);
    }

    @Test
    public void targetRealmSelectsTheAdminApiOfThatRealm() throws IOException {
        cacheDescriptor("/admin/api/{realmName}/widgets/{version}");

        int exitCode = run(serverUrl, "-r", "other", "widget", "list");

        assertEquals(0, exitCode);
        assertEquals(List.of("GET /admin/api/other/widgets/v2 Bearer " + TOKEN), keycloakRequests);
    }

    @Test
    public void serverUrlWithContextPathKeepsRequestsUnderItsAdminApi() throws IOException {
        cacheDescriptor(serverUrl + "/auth", "/admin/api/{realmName}/widgets/{version}");

        int exitCode = run(serverUrl + "/auth", "widget", "list");

        assertEquals(0, exitCode);
        assertEquals(List.of("GET /auth/admin/api/master/widgets/v2 Bearer " + TOKEN), keycloakRequests);
    }

    @Test
    public void serverOptionSelectsDescriptorCachedForThatServer() throws IOException {
        // The config file points at another server; the request goes to --server, so its descriptor must be used.
        cacheDescriptor(otherServerUrl, "gadget", "/admin/api/{realmName}/gadgets/{version}");
        cacheDescriptorOnly(serverUrl, "widget", "/admin/api/{realmName}/widgets/{version}");

        int exitCode = execute(new StringWriter(), "--config", configFile(), "--server", serverUrl, "--token", TOKEN,
                "widget", "list");

        assertEquals(0, exitCode);
        assertEquals(List.of("GET /admin/api/master/widgets/v2 Bearer " + TOKEN), keycloakRequests);
        assertEquals(List.of(), elsewhereRequests);
    }

    @Test
    public void serverOptionWithAttachedValueSelectsDescriptorCachedForThatServer() throws IOException {
        cacheDescriptor(otherServerUrl, "gadget", "/admin/api/{realmName}/gadgets/{version}");
        cacheDescriptorOnly(serverUrl, "widget", "/admin/api/{realmName}/widgets/{version}");

        int exitCode = execute(new StringWriter(), "--config=" + configFile(), "--server=" + serverUrl,
                "--token=" + TOKEN, "widget", "list");

        assertEquals(0, exitCode);
        assertEquals(List.of("GET /admin/api/master/widgets/v2 Bearer " + TOKEN), keycloakRequests);
    }

    @Test
    public void commandsOfTheConfiguredServerAreNotOfferedForAnotherServer() throws IOException {
        cacheDescriptor(otherServerUrl, "gadget", "/admin/api/{realmName}/gadgets/{version}");
        StringWriter err = new StringWriter();

        // no descriptor is cached for --server, so the bundled one applies and "gadget" does not exist
        int exitCode = execute(err, "--config", configFile(), "--server", serverUrl, "--token", TOKEN, "gadget", "list");

        assertNotEquals(0, exitCode);
        assertTrue("the command should be unknown but was: " + err, err.toString().contains("'gadget'"));
        assertEquals(List.of(), keycloakRequests);
        assertEquals(List.of(), elsewhereRequests);

        exitCode = execute(new StringWriter(), "--config", configFile(), "--server", serverUrl, "--token", TOKEN,
                "client", "list");

        assertEquals(0, exitCode);
        assertEquals(List.of("GET /admin/api/master/clients/v2 Bearer " + TOKEN), keycloakRequests);
    }

    @Test
    public void configOptionWithAttachedValueSelectsDescriptorOfThatConfig() throws IOException {
        // the config file next to the cache points at another server than the one given with --config=
        cacheDescriptor(otherServerUrl, "gadget", "/admin/api/{realmName}/gadgets/{version}");
        cacheDescriptorOnly(serverUrl, "widget", "/admin/api/{realmName}/widgets/{version}");
        Path explicitConfig = cacheDir.resolve("explicit.config");
        writeConfig(explicitConfig, serverUrl);

        int exitCode = execute(new StringWriter(), "--config=" + explicitConfig, "--token", TOKEN, "widget", "list");

        assertEquals(0, exitCode);
        assertEquals(List.of("GET /admin/api/master/widgets/v2 Bearer " + TOKEN), keycloakRequests);
        assertEquals(List.of(), elsewhereRequests);
    }

    @Test
    public void noConfigIgnoresDescriptorOfTheConfiguredServer() throws IOException {
        cacheDescriptor(otherServerUrl, "gadget", "/admin/api/{realmName}/gadgets/{version}");

        StringWriter err = new StringWriter();

        int exitCode = execute(err, "--no-config", "--server", serverUrl, "--token", TOKEN, "gadget", "list");

        assertNotEquals(0, exitCode);
        assertTrue("the command should be unknown but was: " + err, err.toString().contains("'gadget'"));
        assertEquals(List.of(), keycloakRequests);
        assertEquals(List.of(), elsewhereRequests);

        exitCode = execute(new StringWriter(), "--no-config", "--server", serverUrl, "--token", TOKEN, "client", "list");

        assertEquals(0, exitCode);
        assertEquals(List.of("GET /admin/api/master/clients/v2 Bearer " + TOKEN), keycloakRequests);
    }

    @Test
    public void noConfigWithoutServerOptionUsesTheBundledDescriptor() throws IOException {
        cacheDescriptor(otherServerUrl, "gadget", "/admin/api/{realmName}/gadgets/{version}");
        StringWriter err = new StringWriter();

        int exitCode = execute(err, "--no-config", "--token", TOKEN, "gadget", "list");

        assertNotEquals(0, exitCode);
        assertTrue("the command should be unknown but was: " + err, err.toString().contains("'gadget'"));
        assertEquals(List.of(), elsewhereRequests);
    }

    @Test
    public void noConfigSwitchedOffKeepsDescriptorOfTheConfiguredServer() throws IOException {
        cacheDescriptor("/admin/api/{realmName}/widgets/{version}");

        int exitCode = execute(new StringWriter(), "--no-config=false", "--config", configFile(), "--token", TOKEN,
                "widget", "list");

        assertEquals(0, exitCode);
        assertEquals(List.of("GET /admin/api/master/widgets/v2 Bearer " + TOKEN), keycloakRequests);
    }

    @Test
    public void noConfigUsesDescriptorCachedForTheServerOption() throws IOException {
        cacheDescriptor(otherServerUrl, "gadget", "/admin/api/{realmName}/gadgets/{version}");
        cacheDescriptorOnly(serverUrl, "widget", "/admin/api/{realmName}/widgets/{version}");

        int exitCode = execute(new StringWriter(), "--no-config", "--server", serverUrl, "--token", TOKEN, "widget", "list");

        assertEquals(0, exitCode);
        assertEquals(List.of("GET /admin/api/master/widgets/v2 Bearer " + TOKEN), keycloakRequests);
    }

    @Test
    public void serverOptionOfASubcommandDoesNotSelectTheDescriptor() throws IOException {
        // Connection options are only read up to the sub-command, like the parser does; a later "--server" is an
        // argument of that sub-command (here an unknown one), not the server the request goes to.
        cacheDescriptor(serverUrl, "widget", "/admin/api/{realmName}/widgets/{version}");
        cacheDescriptorOnly(otherServerUrl, "gadget", "/admin/api/{realmName}/gadgets/{version}");
        StringWriter err = new StringWriter();

        int exitCode = execute(err, "--config", configFile(), "--token", TOKEN, "widget", "list", "--server", otherServerUrl);

        assertNotEquals(0, exitCode);
        assertTrue("the sub-command should come from the configured server's descriptor but was: " + err,
                err.toString().contains("Unknown options: '--server'"));
        assertEquals(List.of(), keycloakRequests);
        assertEquals(List.of(), elsewhereRequests);
    }

    @Test
    public void descriptorCachedForAnotherServerIsRefusedBeforeAnyRequest() throws IOException {
        // Built without the arguments, the command picks the descriptor of the configured server, as it would if
        // the connection options were ever read differently from how they are parsed. The request must not go out.
        cacheDescriptor(otherServerUrl, "widget", "/admin/api/{realmName}/widgets/{version}");
        StringWriter err = new StringWriter();
        CommandLine cli = Globals.createCommandLine(new KcAdmV2Cmd(cacheDir), KcAdmMain.CMD, new PrintWriter(err, true));
        cli.setOut(new PrintWriter(new StringWriter()));
        cli.setErr(new PrintWriter(err, true));

        int exitCode = cli.execute("--config", configFile(), "--server", serverUrl, "--token", TOKEN, "widget", "list");

        assertNotEquals(0, exitCode);
        assertTrue("error should explain the refusal but was: " + err,
                err.toString().contains("was cached for " + otherServerUrl));
        assertEquals(List.of(), keycloakRequests);
        assertEquals(List.of(), elsewhereRequests);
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
        // The client's default strategy follows a 303 for any method, but never for a request whose body cannot
        // be replayed, and "create" sends its body as a stream. So this only fails if that changes; the GET case
        // above and the DELETE case below are the ones that leaked the token before the fix.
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
    public void deleteSeeOtherRedirectIsNotFollowed() throws IOException {
        // A DELETE has no body, so the client's default strategy would follow the 303 as a GET and send the
        // bearer token to the other host.
        cacheDescriptor("/admin/api/{realmName}/widgets/{version}");
        String location = "http://localhost:" + elsewhere.getAddress().getPort() + "/stolen";
        keycloakStatus = 303;
        keycloakLocation = location;
        StringWriter err = new StringWriter();

        int exitCode = run(serverUrl, err, "widget", "delete", "w1");

        assertNotEquals(0, exitCode);
        assertTrue("error should name the redirect target but was: " + err, err.toString().contains(location));
        assertEquals(List.of("DELETE /admin/api/master/widgets/v2/w1 Bearer " + TOKEN), keycloakRequests);
        assertEquals(List.of(), elsewhereRequests);
    }

    @Test
    public void identifierThatIsAUrlIsSentPercentEncoded() throws IOException {
        // SAML client IDs are often URLs
        cacheDescriptor("/admin/api/{realmName}/widgets/{version}");

        int exitCode = run(serverUrl, "widget", "get", "https://sp.example.com/a/metadata");

        assertEquals(0, exitCode);
        assertEquals(List.of("GET /admin/api/master/widgets/v2/https%3A%2F%2Fsp.example.com%2Fa%2Fmetadata Bearer " + TOKEN),
                keycloakRequests);
    }

    @Test
    public void identifierWithDotSegmentIsRefusedWithAnErrorThatNamesIt() throws IOException {
        // A valid identifier, for example of a SAML client, but a server or proxy that decodes the path could
        // resolve its dot segment. The refusal must name the identifier, not blame the command descriptor.
        cacheDescriptor("/admin/api/{realmName}/widgets/{version}");

        for (String id : List.of("https://sp.example.com/a/./metadata", "https://sp.example.com/a/../metadata", "..")) {
            for (String command : List.of("get", "delete")) {
                StringWriter err = new StringWriter();

                int exitCode = run(serverUrl, err, "widget", command, id);

                assertNotEquals(0, exitCode);
                assertTrue("error should name the identifier but was: " + err,
                        err.toString().contains("the identifier '" + id + "' contains a path segment that reads as '.' or '..'"));
                assertFalse("error should not blame the descriptor but was: " + err, err.toString().contains("descriptor"));
            }
        }
        assertEquals(List.of(), keycloakRequests);
        assertEquals(List.of(), elsewhereRequests);
    }

    @Test
    public void realmNameThatIsADotSegmentIsRefusedWithAnErrorThatNamesIt() throws IOException {
        cacheDescriptor("/admin/api/{realmName}/widgets/{version}");
        StringWriter err = new StringWriter();

        int exitCode = run(serverUrl, err, "-r", "..", "widget", "list");

        assertNotEquals(0, exitCode);
        assertTrue("error should name the realm but was: " + err,
                err.toString().contains("the realm name '..' contains a path segment that reads as '.' or '..'"));
        assertFalse("error should not blame the descriptor but was: " + err, err.toString().contains("descriptor"));
        assertEquals(List.of(), keycloakRequests);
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
        String[] connection = {"--config", configFile(), "--server", server, "--token", TOKEN};
        String[] args = new String[connection.length + command.length];
        System.arraycopy(connection, 0, args, 0, connection.length);
        System.arraycopy(command, 0, args, connection.length, command.length);
        return execute(err, args);
    }

    private int execute(StringWriter err, String... args) {
        CommandLine cli = Globals.createCommandLine(new KcAdmV2Cmd(cacheDir, args), KcAdmMain.CMD, new PrintWriter(err, true));
        cli.setOut(new PrintWriter(new StringWriter()));
        cli.setErr(new PrintWriter(err, true));
        return cli.execute(args);
    }

    private String configFile() {
        return cacheDir.resolve(CONFIG_FILE_NAME).toString();
    }

    private void cacheDescriptor(String path) throws IOException {
        cacheDescriptor(serverUrl, path);
    }

    private void cacheDescriptor(String configuredServerUrl, String path) throws IOException {
        cacheDescriptor(configuredServerUrl, "widget", path);
    }

    // makes the server the configured one and caches a descriptor for it
    private void cacheDescriptor(String configuredServerUrl, String resource, String path) throws IOException {
        writeConfig(cacheDir.resolve(CONFIG_FILE_NAME), configuredServerUrl);
        cacheDescriptorOnly(configuredServerUrl, resource, path);
    }

    // caches a descriptor for a server without touching the config file
    private void cacheDescriptorOnly(String cachedServerUrl, String resource, String path) {
        new KcAdmV2DescriptorCache(cacheDir).save(cachedServerUrl, descriptor(resource, path));
    }

    private static void writeConfig(Path file, String configuredServerUrl) throws IOException {
        ConfigData config = new ConfigData();
        config.setServerUrl(configuredServerUrl);
        Files.writeString(file, JsonSerialization.writeValueAsPrettyString(config));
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

    private static KcAdmV2CommandDescriptor descriptor(String resourceName, String path) {
        CommandDescriptor listCmd = new CommandDescriptor();
        listCmd.setName("list");
        listCmd.setResourceName(resourceName);
        listCmd.setHttpMethod("GET");
        listCmd.setPath(path);
        listCmd.setDescription("List " + resourceName + "s");
        listCmd.setOptions(List.of());

        OptionDescriptor nameOption = new OptionDescriptor();
        nameOption.setName("widget-name");
        nameOption.setFieldName("widgetName");
        nameOption.setType(OptionDescriptor.TYPE_STRING);
        nameOption.setDescription("Name of the widget");

        CommandDescriptor createCmd = new CommandDescriptor();
        createCmd.setName("create");
        createCmd.setResourceName(resourceName);
        createCmd.setHttpMethod("POST");
        createCmd.setPath(path);
        createCmd.setDescription("Create a " + resourceName);
        createCmd.setOptions(List.of(nameOption));

        CommandDescriptor getCmd = new CommandDescriptor();
        getCmd.setName("get");
        getCmd.setResourceName(resourceName);
        getCmd.setHttpMethod("GET");
        getCmd.setPath(path + "/{id}");
        getCmd.setDescription("Get a " + resourceName);
        getCmd.setRequiresId(true);
        getCmd.setOptions(List.of());

        CommandDescriptor deleteCmd = new CommandDescriptor();
        deleteCmd.setName("delete");
        deleteCmd.setResourceName(resourceName);
        deleteCmd.setHttpMethod("DELETE");
        deleteCmd.setPath(path + "/{id}");
        deleteCmd.setDescription("Delete a " + resourceName);
        deleteCmd.setRequiresId(true);
        deleteCmd.setHasResponseBody(false);
        deleteCmd.setOptions(List.of());

        ResourceDescriptor resource = new ResourceDescriptor();
        resource.setName(resourceName);
        resource.setCommands(List.of(listCmd, createCmd, getCmd, deleteCmd));

        KcAdmV2CommandDescriptor descriptor = new KcAdmV2CommandDescriptor();
        descriptor.setVersion("99.0.0");
        descriptor.setResources(List.of(resource));
        return descriptor;
    }
}
