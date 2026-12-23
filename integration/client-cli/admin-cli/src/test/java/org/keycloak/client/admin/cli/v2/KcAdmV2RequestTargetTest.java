package org.keycloak.client.admin.cli.v2;

import org.keycloak.client.cli.util.HttpUtil;

import org.junit.Test;

import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public class KcAdmV2RequestTargetTest {

    private static final String REALM = "master";

    private static void allowed(String server, String url) {
        allowed(server, REALM, url);
    }

    private static void allowed(String server, String realm, String url) {
        KcAdmV2RequestExecutor.verifyTargetsAdminApi(server, realm, url);
    }

    private static void rejected(String server, String url) {
        rejected(server, REALM, url);
    }

    private static void rejected(String server, String realm, String url) {
        assertThrows(IllegalArgumentException.class,
                () -> KcAdmV2RequestExecutor.verifyTargetsAdminApi(server, realm, url));
    }

    @Test
    public void acceptsRequestsOnConfiguredServer() {
        allowed("http://localhost:8080", "http://localhost:8080/admin/api/master/clients/v2");
        allowed("https://kc.example.com", "https://kc.example.com/admin/api/master/clients/v2?first=0&max=10");
        allowed("https://kc.example.com/", "https://kc.example.com//admin/api/master/clients/v2");
        allowed("https://kc.example.com/auth", "https://kc.example.com/auth/admin/api/master/clients/v2");
        allowed("https://kc.example.com:8443", "https://kc.example.com:8443/admin/api/master/clients/v2");
        allowed("http://[::1]:8080", "http://[::1]:8080/admin/api/master/clients/v2");
    }

    @Test
    public void acceptsHostsThatJavaUriTreatsAsRegistryBased() {
        allowed("http://my_keycloak:8080", "http://my_keycloak:8080/admin/api/master/clients/v2");
        allowed("http://keycloak_1", "http://keycloak_1/admin/api/master/clients/v2");
    }

    @Test
    public void rejectsPathThatInjectsUserInfo() {
        rejected("https://kc.example.com", "https://kc.example.com@evil.example/admin/api/master/clients/v2");
    }

    @Test
    public void rejectsPathThatExtendsHost() {
        rejected("https://kc.example.com", "https://kc.example.com.evil.example/admin/api/master/clients/v2");
    }

    @Test
    public void rejectsPathThatChangesPort() {
        rejected("http://localhost:8080", "http://localhost:80801/admin/api/master/clients/v2");
        rejected("http://localhost:8080", "http://localhost:8080:9090/admin/api/master/clients/v2");
    }

    @Test
    public void rejectsPathOutsideServerContextPath() {
        rejected("https://kc.example.com/auth", "https://kc.example.com/authx/admin/api/master/clients/v2");
        rejected("https://kc.example.com/auth", "https://kc.example.com/admin/api/master/clients/v2");
        rejected("https://kc.example.com", "https://kc.example.com");
        rejected("https://kc.example.com/auth", "https://kc.example.com/auth/../admin/api/master/clients/v2");
    }

    @Test
    public void rejectsRegistryBasedHostChange() {
        rejected("http://my_keycloak:8080", "http://my_keycloak:8080@evil.example/admin/api/master/clients/v2");
        rejected("http://my_keycloak", "http://my_keycloak.evil.example/admin/api/master/clients/v2");
    }

    @Test
    public void rejectsDifferentScheme() {
        rejected("https://kc.example.com", "http://kc.example.com/admin/api/master/clients/v2");
    }

    @Test
    public void rejectsMalformedUrl() {
        rejected("https://kc.example.com", "https://kc.example.com/admin/api/master/{bad}");
    }

    @Test
    public void acceptsQueryStringContainingAtSignAndSlashes() {
        allowed("https://kc.example.com", "https://kc.example.com/admin/api/master/users/v2?email=a@evil.example/x");
    }

    @Test
    public void acceptsFragmentContainingAtSign() {
        allowed("https://kc.example.com", "https://kc.example.com/admin/api/master/clients/v2#@evil.example");
    }

    @Test
    public void acceptsPercentEncodedCharactersInPath() {
        allowed("https://kc.example.com", "https://kc.example.com/admin/api/master/clients/v2/a%2Fb%40c");
    }

    @Test
    public void acceptsServerUrlWithSeveralTrailingSlashes() {
        allowed("http://localhost:8080//", "http://localhost:8080///admin/api/master/clients/v2");
    }

    @Test
    public void acceptsContextPathWithTrailingSlash() {
        allowed("https://kc.example.com/auth/", "https://kc.example.com/auth//admin/api/master/clients/v2");
    }

    // A descriptor is only meant to describe the Admin API of the realm the command runs against, so a path that
    // stays on the configured server but leaves that API is refused as well.
    @Test
    public void rejectsPathsOutsideTheAdminApi() {
        String server = "https://kc.example.com";
        rejected(server, server + "/");
        rejected(server, server + "/admin");
        rejected(server, server + "/admin/api");
        rejected(server, server + "/admin/api/");
        rejected(server, server + "/admin/realms/master/users");
        rejected(server, server + "/admin/realms/master/users/admin/api/master/clients/v2");
        rejected(server, server + "/realms/master/protocol/openid-connect/token");
        rejected(server, server + "/admin/API/master/clients/v2");
        rejected(server, server + "/%61dmin/api/master/clients/v2");
        rejected(server, server + "//admin/api/master/clients/v2");
    }

    @Test
    public void rejectsPathsOutsideTheAdminApiUnderContextPath() {
        String server = "https://kc.example.com/auth";
        rejected(server, server + "/");
        rejected(server, server + "/admin/realms/master/users");
        rejected(server, server + "/realms/master/account");
        rejected(server, server + "/other/admin/api/master/clients/v2");
    }

    @Test
    public void rejectsAdminApiOfAnotherRealm() {
        String server = "https://kc.example.com";
        rejected(server, server + "/admin/api/other/clients/v2");
        rejected(server, server + "/admin/api/master");
        rejected(server, server + "/admin/api/masterx/clients/v2");
        rejected(server, server + "/admin/api/mast%65r/clients/v2");
        rejected(server, "other", server + "/admin/api/master/clients/v2");
        allowed(server, "other", server + "/admin/api/other/clients/v2");
    }

    @Test
    public void comparesTheRealmAsItIsEncodedIntoThePath() {
        String server = "https://kc.example.com";
        // the same encoding buildUrl() applies to the realm name
        allowed(server, "my realm", server + "/admin/api/my+realm/clients/v2");
        allowed(server, "a/b", server + "/admin/api/a%2Fb/clients/v2");
        rejected(server, "a/b", server + "/admin/api/a/b/clients/v2");
        rejected(server, "..", server + "/admin/api/../clients/v2");
    }

    @Test
    public void rejectsDotSegmentEvenInsideContextPath() {
        rejected("https://kc.example.com/auth", "https://kc.example.com/auth/admin/api/../api/master/clients/v2");
    }

    @Test
    public void rejectsQueryStringImmediatelyAfterAuthority() {
        rejected("https://kc.example.com", "https://kc.example.com?@evil.example/admin/api/master/clients/v2");
    }

    @Test
    public void rejectsFragmentImmediatelyAfterAuthority() {
        rejected("https://kc.example.com", "https://kc.example.com#@evil.example/admin/api/master/clients/v2");
    }

    @Test
    public void rejectsBackslashThatBrowsersTreatAsPathSeparator() {
        rejected("https://kc.example.com", "https://kc.example.com/\\@evil.example/admin/api/master/clients/v2");
    }

    @Test
    public void rejectsIpv6PortExtension() {
        rejected("http://[::1]:8080", "http://[::1]:80801/admin/api/master/clients/v2");
    }

    @Test
    public void rejectsIpv6UserInfoInjection() {
        rejected("http://[::1]:8080", "http://[::1]:8080@evil.example/admin/api/master/clients/v2");
    }

    @Test
    public void rejectsSchemeThatDiffersOnlyInCase() {
        // Fail closed: the request URL is always built from the server URL, so a mismatch means something rewrote it.
        rejected("https://kc.example.com", "HTTPS://kc.example.com/admin/api/master/clients/v2");
    }

    @Test
    public void rejectsExplicitDefaultPortThatTheServerUrlOmits() {
        rejected("https://kc.example.com", "https://kc.example.com:443/admin/api/master/clients/v2");
    }

    // The paths below all start with the Admin API root, so they pass the prefix comparison and are only refused
    // because of the dot segment that would take them out of it again.
    private static final String ADMIN_API = "https://kc.example.com/auth/admin/api/master";

    @Test
    public void rejectsDotSegmentsThatClimbOutOfTheAdminApi() {
        String server = "https://kc.example.com/auth";
        rejected(server, ADMIN_API + "/../../../realms/master/account");
        rejected(server, ADMIN_API + "/../../../../other/secret");
        rejected(server, ADMIN_API + "/./clients/v2");
        rejected(server, ADMIN_API + "/clients/v2/..");
        rejected(server, ADMIN_API + "/clients/../../master/clients/v2");
    }

    // "%2e" is equivalent to "." (RFC 3986 section 6.2.2.2) and servlet containers ignore ";" path parameters,
    // so a server or proxy may resolve these segments. Admin API paths never contain dot segments, so any
    // path with one is rejected, even if it would resolve back under the Admin API root.
    @Test
    public void rejectsPercentEncodedDotSegments() {
        String server = "https://kc.example.com/auth";
        rejected(server, ADMIN_API + "/%2e%2e/%2e%2e/%2e%2e/other/secret");
        rejected(server, ADMIN_API + "/%2E./other/secret");
        rejected(server, ADMIN_API + "/..;/other/secret");
        rejected(server, ADMIN_API + "/%2e%2e/master/clients/v2");
    }

    // Encoded separators and terminators, matching the variants RedirectUtilsTest covers.
    @Test
    public void rejectsEncodedSeparatorsAndTerminatorsAroundDotSegments() {
        String server = "https://kc.example.com/auth";
        for (String path : new String[] {
                "/..%3b/other", "/..%3B/other", "/..%3Bsomething/other",
                "/%2e%2e%2fother", "/%2E%2E%2Fother", "/%2F%2E%2E%2Fother",
                "/x%2f%2E%2e%2F", "/x%5C%2E.%5c", "/x%5C..", "/x%5C..;/",
                "/%2e%2e;param=value/other",
                "/..%09/other", "/..%0A/other", "/..%0D/other", "/..%00/other",
                "/%252E%252E/other", "/%25252e%25252e/other",
                "/.", "/%2e" }) {
            rejected(server, ADMIN_API + path);
        }
    }

    @Test
    public void rejectsDeeplyEncodedDotSegments() {
        // six levels of encoding, still a ".." segment once fully decoded
        rejected("https://kc.example.com/auth", ADMIN_API + "/%25252525252e%25252525252e/other");
    }

    @Test(timeout = 5000)
    public void rejectsLongEncodingChainsWithoutQuadraticWork() {
        // "%" followed by many "25" pairs and "2e" would take one decoding pass per pair if decoding were unbounded
        String segment = "%" + "25".repeat(200_000) + "2e";
        rejected("https://kc.example.com/auth", ADMIN_API + "/" + segment + "/clients/v2");
    }

    @Test
    public void rejectsNonAsciiCharactersInThePath() {
        // The HTTP client keeps only the low byte of such a character when it rewrites a path with an empty
        // segment: U+042E, U+012E and U+FF2E are all sent as ".", U+042F as "/".
        String server = "https://kc.example.com/auth";
        rejected(server, ADMIN_API + "//\u042E\u042E/\u042E\u042E/\u042E\u042E/realms/master");
        rejected(server, ADMIN_API + "/\u042E\u042E/clients/v2");
        rejected(server, ADMIN_API + "/clients/v2/\u012E.");
        rejected(server, ADMIN_API + "/clients/v2/%2e\uFF2E");
        rejected(server, ADMIN_API + "//x\u042F\u042E\u042E\u042Fother");
        rejected("https://kc.example.com/", "https://kc.example.com//admin/api/master/\u042E\u042E/other");
    }

    @Test
    public void acceptsPercentEncodedNonAsciiCharacters() {
        String server = "https://kc.example.com/auth";
        allowed(server, ADMIN_API + "/clients/v2/caf%C3%A9");
        allowed(server, "r\u00E9alm", "https://kc.example.com/auth/admin/api/r%C3%A9alm/clients/v2");
    }

    // The identifier and the realm name are percent-encoded into the path, so a dot segment in them is refused
    // like one in the descriptor path. They are checked on their own first, for an error that names them.
    @Test
    public void rejectsIdentifiersThatReadAsDotSegments() {
        for (String id : new String[] {
                "https://sp.example.com/a/./metadata",
                "https://sp.example.com/a/../metadata",
                ".", "..", "a/..", "../a", "a\\..\\b", "..;x", "%2e%2e", "%252e%252e/a" }) {
            IllegalArgumentException e = assertThrows(id, IllegalArgumentException.class,
                    () -> KcAdmV2RequestExecutor.verifyNoDotSegment("identifier", id));
            assertTrue(e.getMessage(), e.getMessage().contains("the identifier '" + id + "'"));
            // the request itself would be refused as well, with the general error
            rejected("https://kc.example.com/auth", ADMIN_API + "/clients/v2/"
                    + HttpUtil.urlencode(id));
        }
    }

    @Test
    public void doesNotPrintControlCharactersOfARefusedIdentifier() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> KcAdmV2RequestExecutor.verifyNoDotSegment("identifier", "\u001b[2J\r\n/.."));

        assertTrue(e.getMessage(), e.getMessage().contains("the identifier '?[2J??/..'"));
    }

    @Test
    public void acceptsIdentifiersWithDotsThatAreNotDotSegments() {
        for (String id : new String[] {
                "https://sp.example.com/a/metadata", "https://sp.example.com/.well-known/saml", "my.client",
                "...", "a..b", ".hidden", "urn:example:sp", "a/.b/c..", null }) {
            KcAdmV2RequestExecutor.verifyNoDotSegment("identifier", id);
        }
    }

    @Test
    public void acceptsDotsThatAreNotDotSegments() {
        String server = "https://kc.example.com/auth";
        allowed(server, ADMIN_API + "/clients/v2/my.client");
        allowed(server, ADMIN_API + "/clients/v2/...");
        allowed(server, ADMIN_API + "/clients/v2/a..b");
        allowed(server, ADMIN_API + "/clients/v2/a%2Eb");
    }

}
