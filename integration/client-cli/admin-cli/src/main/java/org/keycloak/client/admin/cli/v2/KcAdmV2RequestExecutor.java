package org.keycloak.client.admin.cli.v2;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintWriter;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.keycloak.client.admin.cli.KcAdmMain;
import org.keycloak.client.admin.cli.commands.AbstractTargetAuthOptionsCmd;
import org.keycloak.client.admin.cli.v2.KcAdmV2CommandDescriptor.CommandDescriptor;
import org.keycloak.client.admin.cli.v2.KcAdmV2CommandDescriptor.OptionDescriptor;
import org.keycloak.client.admin.cli.v2.KcAdmV2CommandDescriptor.VariantDescriptor;
import org.keycloak.client.cli.common.Globals;
import org.keycloak.client.cli.config.ConfigData;
import org.keycloak.client.cli.config.FileConfigHandler;
import org.keycloak.client.cli.config.InMemoryConfigHandler;
import org.keycloak.client.cli.util.ConfigUtil;
import org.keycloak.client.cli.util.Header;
import org.keycloak.client.cli.util.Headers;
import org.keycloak.client.cli.util.HeadersBody;
import org.keycloak.client.cli.util.HeadersBodyStatus;
import org.keycloak.client.cli.util.HttpUtil;
import org.keycloak.client.cli.util.OutputUtil;
import org.keycloak.util.JsonSerialization;

import com.fasterxml.jackson.databind.JsonNode;
import org.apache.http.HttpHeaders;
import picocli.CommandLine;
import picocli.CommandLine.Model.CommandSpec;

import static org.keycloak.client.cli.util.ConfigUtil.credentialsAvailable;
import static org.keycloak.client.cli.util.ConfigUtil.loadConfig;
import static org.keycloak.client.cli.util.HttpUtil.APPLICATION_JSON;
import static org.keycloak.client.cli.util.IoUtil.readFully;
import static org.keycloak.common.util.ObjectUtil.capitalize;

class KcAdmV2RequestExecutor extends AbstractTargetAuthOptionsCmd implements Runnable {

    static final String MERGE_PATCH_JSON = "application/merge-patch+json";
    static final String API_VERSION = "v2";
    static final String DEFAULT_REALM = "master";
    // every Admin API v2 endpoint of a realm lives under this path
    static final String ADMIN_API_ROOT = "/admin/api/{realmName}/";

    // Maps resource name to the JSON field that holds its ID, used to extract
    // the path parameter from --file content when no positional <id> is given
    static final Map<String, String> RESOURCE_ID_FIELDS = Map.of(
            "client", "clientId"
    );

    protected final CommandSpec spec;
    protected final KcAdmV2Cmd root;
    private final CommandDescriptor descriptor;
    private final VariantDescriptor variant;
    private String requestServerUrl;
    private String requestRealm;

    KcAdmV2RequestExecutor(KcAdmV2Cmd root, CommandDescriptor descriptor, VariantDescriptor variant) {
        super();
        this.spec = CommandSpec.wrapWithoutInspection(this);
        this.root = root;
        this.descriptor = descriptor;
        this.variant = variant;
    }

    boolean isVariantParent() {
        return variant == null && descriptor.hasVariants();
    }

    @Override
    protected String help() {
        return "";
    }

    @Override
    protected void processOptions() {
        if (config != null && noconfig) {
            throw new IllegalArgumentException("Options --config and --no-config are mutually exclusive");
        }

        if (noconfig) {
            InMemoryConfigHandler handler = new InMemoryConfigHandler();
            handler.setConfigData(new ConfigData());
            ConfigUtil.setHandler(handler);
        } else {
            FileConfigHandler.setConfigFile(config != null ? config : getDefaultConfigFilePath());
            ConfigUtil.setHandler(new FileConfigHandler());
        }
    }

    protected record RequestContext(ConfigData configData, String token) {}

    protected final RequestContext prepareRequest() {
        processOptions();

        ConfigData configData = loadConfig();

        // Apply CLI overrides onto config
        if (server != null) {
            configData.setServerUrl(server);
        }
        if (realm != null) {
            configData.setRealm(realm);
        }
        if (externalToken != null) {
            configData.setExternalToken(externalToken);
        }

        // Default realm to master if not set anywhere
        if (configData.getRealm() == null) {
            configData.setRealm(DEFAULT_REALM);
        }

        String v2Cmd = KcAdmMain.CMD + " " + KcAdmMain.V2_FLAG;

        if (configData.getServerUrl() == null) {
            throw new RuntimeException(
                    "No server URL configured. Use --server or '" + v2Cmd + " config credentials' first.");
        }
        if (!configData.getServerUrl().startsWith("http://") && !configData.getServerUrl().startsWith("https://")) {
            throw new RuntimeException(
                    "Invalid server URL: " + configData.getServerUrl() + ". URL must start with http:// or https://");
        }

        // The commands, their paths and their options come from the descriptor, so one cached for another server
        // must not shape a request (and carry credentials) to this one.
        String descriptorServerUrl = root.getDescriptorServerUrl();
        if (descriptorServerUrl != null && !descriptorServerUrl.equals(configData.getServerUrl())) {
            throw new RuntimeException("Refusing to send request to " + configData.getServerUrl()
                    + " because the command descriptor in use was cached for " + descriptorServerUrl + ".");
        }

        setupTruststore(configData);

        // Set fields so ensureAuthInfo/BaseConfigCredentialsCmd can use them
        if (server == null) {
            server = configData.getServerUrl();
        }
        if (realm == null) {
            realm = configData.getRealm();
        }

        configData = ensureAuthInfo(configData);
        configData = copyWithServerInfo(configData);

        String token = null;
        if (credentialsAvailable(configData)) {
            token = ensureToken(configData);
        }

        requestRealm = getTargetRealm(configData);
        if (requestRealm == null) {
            requestRealm = DEFAULT_REALM;
        }
        configData.setRealm(requestRealm);
        requestServerUrl = configData.getServerUrl();

        return new RequestContext(configData, token);
    }

    @Override
    public void run() {
        if (Globals.help) {
            spec.commandLine().usage(spec.commandLine().getOut());
            return;
        }

        initFromParent(root);
        if (spec.commandLine().getParseResult().matchedOptionValue("-x", false)) {
            Globals.dumpTrace = true;
        }
        PrintWriter out = spec.commandLine().getOut();

        try {
            RequestContext ctx = prepareRequest();

            String body = descriptor.hasRequestBody() ? buildRequestBody() : null;
            if (body == null && isVariantParent()) {
                throw new RuntimeException(
                        "No file specified. Use -f/--file to provide a request body.");
            }
            String url = buildUrl(ctx.configData(), body);

            String contentType = body != null
                    ? ("PATCH".equals(descriptor.getHttpMethod()) ? MERGE_PATCH_JSON : APPLICATION_JSON)
                    : null;

            HeadersBodyStatus response = executeRequest(descriptor.getHttpMethod().toLowerCase(), url, ctx.token(), body,
                    contentType);

            String responseBody = response.getBody() != null ? readFully(response.getBody()) : "";

            if (!responseBody.isBlank()) {
                out.println(formatOutput(responseBody));
            } else if ("delete".equals(descriptor.getName()) && !descriptor.isHasResponseBody()) {
                out.println(capitalize(descriptor.getResourceName()) + " deleted");
            }
        } catch (CommandLine.ExecutionException e) {
            throw e;
        } catch (Exception e) {
            String message = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
            throw new CommandLine.ExecutionException(spec.commandLine(), message, e);
        }
    }

    protected final HeadersBodyStatus executeRequest(String method, String url, String token,
                                               String body, String contentType) throws IOException {
        if (requestServerUrl == null) {
            throw new IllegalStateException("prepareRequest() must be called before executeRequest()");
        }
        verifyTargetsAdminApi(requestServerUrl, requestRealm, url);

        Headers headers = new Headers();
        if (token != null) {
            headers.add(HttpHeaders.AUTHORIZATION, "Bearer " + token);
        }
        headers.add(HttpHeaders.ACCEPT, APPLICATION_JSON);

        InputStream bodyStream = null;
        if (body != null) {
            headers.add(HttpHeaders.CONTENT_TYPE, contentType);
            bodyStream = new ByteArrayInputStream(body.getBytes(StandardCharsets.UTF_8));
        }

        // Redirects are not followed: the HTTP client would forward the Authorization header to the redirect target.
        HeadersBodyStatus response = HttpUtil.doRequest(method, url, new HeadersBody(headers, bodyStream), true, false);
        int status = response.getStatusCode();
        if (status >= 300 && status < 400) {
            Header location = response.getHeaders().get(HttpHeaders.LOCATION);
            closeQuietly(response.getBody());
            throw new RuntimeException("Request was unsuccessful as the server responded with a redirect to "
                    + (location != null ? location.getValue() : "UNKNOWN") + " - please check that your server URL is correct.");
        }
        response.checkSuccess();
        return response;
    }

    protected final String buildUrl(ConfigData configData, String body) {
        verifyNoDotSegment("realm name", configData.getRealm());
        String path = descriptor.getPath()
                .replace("{realmName}", HttpUtil.urlencode(configData.getRealm()))
                .replace("{version}", API_VERSION);

        if (descriptor.isRequiresId()) {
            String id = getPositionalId();
            if (id == null) {
                id = extractIdFromBody(body);
            }
            verifyNoDotSegment("identifier", id);
            path = path.replace(KcAdmV2DescriptorBuilder.ID_PATH_PARAM, HttpUtil.urlencode(id));
        }

        String baseUrl = configData.getServerUrl() + path;
        return baseUrl + buildQueryString();
    }

    /**
     * Ensures that a request URL built from a (possibly cached or externally supplied) descriptor still
     * points at the Admin API of the configured server and realm before any credentials are attached to it.
     * The descriptor path is appended to the server URL as a string, so a path such as {@code @evil.example/...}
     * or {@code .evil.example/...} would otherwise change the host the bearer token is sent to, and any other
     * path would let a command reach an endpoint outside the Admin API it is meant for.
     */
    static void verifyTargetsAdminApi(String serverUrl, String realm, String requestUrl) {
        String adminApiRoot = ADMIN_API_ROOT.replace("{realmName}", HttpUtil.urlencode(realm));

        boolean valid = requestUrl.startsWith(serverUrl + adminApiRoot);
        if (valid) {
            try {
                URI server = new URI(serverUrl);
                URI target = new URI(requestUrl);
                String serverPath = server.getRawPath() == null ? "" : server.getRawPath();
                valid = server.getRawAuthority() != null
                        && server.getRawAuthority().equals(target.getRawAuthority())
                        && target.getRawPath() != null
                        && isAscii(target.getRawPath())
                        && !containsDotSegment(target.getRawPath())
                        && target.getRawPath().startsWith(serverPath + adminApiRoot);
            } catch (URISyntaxException e) {
                valid = false;
            }
        }

        if (!valid) {
            throw new IllegalArgumentException("Refusing to send request to " + requestUrl
                    + " because it is outside the Admin API of the configured server, " + serverUrl + adminApiRoot
                    + ". The cached command descriptor may be invalid; refresh it with 'config openapi'.");
        }
    }

    /**
     * A realm name or an identifier is percent-encoded into the request path, where a server or a proxy in front
     * of it may decode it again. One that reads as a {@code .} or {@code ..} path segment, such as the SAML client
     * ID {@code https://sp.example.com/a/./metadata}, is refused like any other dot segment in the path (see
     * {@link #containsDotSegment(String)}). It is refused here, so that the error names the value as the reason
     * rather than the command descriptor. Control characters are not printed as they are, since the value may
     * come from a file.
     */
    static void verifyNoDotSegment(String what, String value) {
        if (value != null && containsDotSegment(HttpUtil.urlencode(value))) {
            throw new IllegalArgumentException("Refusing to send the request because the " + what + " '"
                    + value.replaceAll("\\p{Cntrl}", "?")
                    + "' contains a path segment that reads as '.' or '..', which a server or a proxy in front of it"
                    + " could resolve to a different path. Admin CLI v2 does not support this " + what + ".");
        }
    }

    /**
     * Only ASCII is allowed in the path of a request. Realm names and identifiers are percent-encoded when the URL
     * is built and Admin API paths are ASCII, so anything else comes from the descriptor. The HTTP client does not
     * send such characters as they are: when the path has an empty segment it decodes and re-encodes every segment,
     * keeping only the low byte of a character, so that for example U+042E is sent as {@code .} and a segment of
     * two of them as {@code ..}, which {@link #containsDotSegment(String)} cannot see.
     */
    private static boolean isAscii(String rawPath) {
        return rawPath.chars().allMatch(c -> c < 0x80);
    }

    private static final int MAX_DECODE_PASSES = 10;

    /**
     * Returns true if any path segment could be read as {@code .} or {@code ..} by the server or a proxy in
     * front of it. Each segment is percent-decoded repeatedly (catching {@code %2e} and {@code %252e}),
     * split on any decoded {@code /} or {@code \}, and cut at {@code ;} path parameters. Control characters
     * and whitespace are ignored. Decoding stops after a fixed number of passes, so that the work stays linear
     * in the path length; a segment that is still changing after the last pass is treated as a dot segment.
     * Admin API paths never contain such segments, so they are rejected rather than resolved.
     */
    static boolean containsDotSegment(String rawPath) {
        for (String segment : rawPath.split("/", -1)) {
            String decoded = segment;
            int passes = 0;
            while (true) {
                String next = percentDecode(decoded);
                if (next.equals(decoded)) {
                    break;
                }
                if (++passes > MAX_DECODE_PASSES) {
                    // still changing after the limit: fail closed rather than check a partially decoded path
                    return true;
                }
                decoded = next;
            }
            for (String part : decoded.split("[/\\\\]", -1)) {
                int semicolon = part.indexOf(';');
                String name = (semicolon >= 0 ? part.substring(0, semicolon) : part)
                        .replaceAll("[\\p{Cntrl}\\s]", "");
                if (name.equals(".") || name.equals("..")) {
                    return true;
                }
            }
        }
        return false;
    }

    private static void closeQuietly(InputStream body) {
        if (body == null) {
            return;
        }
        try {
            body.close();
        } catch (IOException ignored) {
            // the request has already failed; nothing more to release
        }
    }

    private static String percentDecode(String value) {
        StringBuilder out = new StringBuilder(value.length());
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == '%' && i + 2 < value.length()) {
                int hi = Character.digit(value.charAt(i + 1), 16);
                int lo = Character.digit(value.charAt(i + 2), 16);
                if (hi >= 0 && lo >= 0) {
                    out.append((char) (hi * 16 + lo));
                    i += 2;
                    continue;
                }
            }
            out.append(c);
        }
        return out.toString();
    }

    private String buildQueryString() {
        List<OptionDescriptor> options = descriptor.getOptions();
        if (options == null || options.isEmpty()) {
            return "";
        }
        StringBuilder queryString = new StringBuilder();
        for (OptionDescriptor opt : options) {
            if (!opt.isQueryParam()) {
                continue;
            }
            Object value = spec.commandLine().getParseResult()
                    .matchedOptionValue("--" + opt.getName(), null);
            if (value == null) {
                continue;
            }
            if (opt.isArray() && value instanceof String[] array) {
                if (opt.isExplode()) {
                    for (String element : array) {
                        if (!queryString.isEmpty()) {
                            queryString.append("&");
                        }
                        queryString.append(HttpUtil.urlencode(opt.getFieldName())).append("=").append(HttpUtil.urlencode(element));
                    }
                } else if (array.length > 0) {
                    if (!queryString.isEmpty()) {
                        queryString.append("&");
                    }
                    queryString.append(HttpUtil.urlencode(opt.getFieldName())).append("=");
                    for (int i = 0; i < array.length; i++) {
                        if (i > 0) {
                            queryString.append(",");
                        }
                        queryString.append(HttpUtil.urlencode(array[i]));
                    }
                }
            } else {
                if (!queryString.isEmpty()) {
                    queryString.append("&");
                }
                queryString.append(HttpUtil.urlencode(opt.getFieldName())).append("=").append(HttpUtil.urlencode(value.toString()));
            }
        }
        return queryString.isEmpty() ? "" : "?" + queryString;
    }

    private String extractIdFromBody(String body) {
        if (body == null) {
            throw new RuntimeException("No <id> specified. Provide the identifier as an argument or use -f/--file.");
        }
        String idField = RESOURCE_ID_FIELDS.get(descriptor.getResourceName());
        if (idField == null) {
            throw new RuntimeException("Cannot extract '" + descriptor.getResourceName()
                    + "' resource ID from file. Use a subcommand that accepts <id> instead.");
        }
        try {
            JsonNode node = JsonSerialization.readValue(body, JsonNode.class);
            JsonNode idNode = node.get(idField);
            if (idNode == null || idNode.isNull() || idNode.asText().isBlank()) {
                throw new RuntimeException("File does not contain required '" + idField + "' field");
            }
            return idNode.asText();
        } catch (IOException e) {
            throw new RuntimeException("Cannot parse JSON to extract ID: " + e.getMessage(), e);
        }
    }

    private String buildRequestBody() throws IOException {
        String file = resolveFileOption();

        List<OptionDescriptor> options = variant != null
                ? variant.getOptions() : descriptor.getOptions();
        if (options == null) {
            options = List.of();
        }
        String idField = RESOURCE_ID_FIELDS.get(descriptor.getResourceName());
        String positionalId = getPositionalId();
        boolean injectPositionalId = positionalId != null && idField != null;

        if (file != null) {
            if (injectPositionalId && !descriptor.isRequiresId()) {
                throw new RuntimeException(
                        "The <id> argument and -f/--file are mutually exclusive");
            }
            if (hasAnyFieldOptionSet(options)) {
                throw new RuntimeException(
                        "Options -f/--file and field options are mutually exclusive");
            }
            Path filePath = new File(file).toPath();
            if (!Files.isRegularFile(filePath)) {
                throw new RuntimeException("File not found: " + file);
            }
            return Files.readString(filePath);
        }
        boolean anyFieldSet = false;
        Map<String, Object> fields = new LinkedHashMap<>();

        if (variant != null) {
            fields.put(variant.getDiscriminatorField(), variant.getDiscriminatorValue());
            anyFieldSet = true;
        }

        for (OptionDescriptor opt : options) {
            if (opt.isQueryParam()) {
                continue;
            }
            Object value = spec.commandLine().getParseResult()
                    .matchedOptionValue("--" + opt.getName(), null);
            if (value != null) {
                anyFieldSet = true;
                Object converted;
                if (opt.isArray() && value instanceof String[]) {
                    converted = List.of((String[]) value);
                } else if (OptionDescriptor.TYPE_BOOLEAN.equals(opt.getType())) {
                    converted = Boolean.parseBoolean(value.toString());
                } else {
                    converted = value;
                }

                if (opt.getParentFieldName() != null) {
                    @SuppressWarnings("unchecked")
                    Map<String, Object> nested = (Map<String, Object>)
                            fields.computeIfAbsent(opt.getParentFieldName(), k -> new LinkedHashMap<>());
                    nested.put(opt.getFieldName(), converted);
                } else {
                    fields.put(opt.getFieldName(), converted);
                }
            }
        }

        if (injectPositionalId) {
            Object existing = fields.get(idField);
            if (existing != null && !positionalId.equals(existing.toString())) {
                String optName = options.stream()
                        .filter(o -> idField.equals(o.getFieldName()))
                        .map(OptionDescriptor::getName)
                        .findFirst().orElse(idField);
                throw new RuntimeException(
                        "Conflicting <id> values: positional '" + positionalId
                                + "' vs --" + optName + " '" + existing + "'");
            }
            fields.put(idField, positionalId);
            anyFieldSet = true;
        } else if (!spec.positionalParameters().isEmpty() && idField != null && !fields.containsKey(idField)) {
            throw new RuntimeException(
                    "No <id> specified. Provide the identifier as an argument or use -f/--file.");
        }
        if (!anyFieldSet) {
            return null;
        }

        return JsonSerialization.writeValueAsString(fields);
    }

    private boolean hasAnyFieldOptionSet(List<OptionDescriptor> options) {
        if (options == null) {
            return false;
        }
        for (OptionDescriptor opt : options) {
            if (spec.commandLine().getParseResult()
                    .matchedOptionValue("--" + opt.getName(), null) != null) {
                return true;
            }
        }
        return false;
    }

    private String getPositionalId() {
        var positional = spec.commandLine().getParseResult().matchedPositional(0);
        if (positional != null) {
            String positionalValue = positional.getValue();
            if (positionalValue != null && !positionalValue.isBlank()) {
                return positionalValue.trim();
            }
        }
        return null;
    }

    private String resolveFileOption() {
        String file = spec.commandLine().getParseResult().matchedOptionValue(KcAdmV2CommandBuilder.OPT_FILE, null);
        CommandLine parent = spec.commandLine().getParent();
        String parentFile = parent != null
                ? parent.getParseResult().matchedOptionValue(KcAdmV2CommandBuilder.OPT_FILE, null)
                : null;

        if (file != null && parentFile != null) {
            throw new RuntimeException(
                    "Option -f/--file specified twice. Use it either before or after the subcommand, not both.");
        }
        return file != null ? file : parentFile;
    }

    protected final String formatOutput(String json) {
        try {
            var parseResult = spec.commandLine().getParseResult();
            boolean compressed = parseResult.matchedOptionValue(KcAdmV2CommandBuilder.OPT_COMPRESSED, false);

            JsonNode node = OutputUtil.MAPPER.readTree(json);

            String jsonOutput = compressed ? node.toString() : OutputUtil.MAPPER.writeValueAsString(node);

            if (CommandLine.Help.Ansi.AUTO.enabled()) {
                try {
                    return CliJsonOutputHighlighter.highlight(jsonOutput);
                } catch (IOException e) {
                    if (Globals.dumpTrace) {
                        System.err.println("Syntax highlighting failed, falling back to plain output: " + e.getMessage());
                    }
                }
            }

            return jsonOutput;
        } catch (Exception e) {
            throw new RuntimeException("Error processing results: " + e.getMessage(), e);
        }
    }

    final CommandSpec getSpec() {
        return spec;
    }
}
