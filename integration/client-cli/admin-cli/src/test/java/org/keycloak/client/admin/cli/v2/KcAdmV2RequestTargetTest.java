package org.keycloak.client.admin.cli.v2;

import org.junit.Test;

import static org.junit.Assert.assertThrows;

public class KcAdmV2RequestTargetTest {

    private static void allowed(String server, String url) {
        KcAdmV2RequestExecutor.verifyTargetsServer(server, url);
    }

    private static void rejected(String server, String url) {
        assertThrows(IllegalArgumentException.class, () -> KcAdmV2RequestExecutor.verifyTargetsServer(server, url));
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
        rejected("http://localhost:8080", "http://localhost:8080:9090/admin");
    }

    @Test
    public void rejectsPathOutsideServerContextPath() {
        rejected("https://kc.example.com/auth", "https://kc.example.com/authx/admin/api/master/clients/v2");
        rejected("https://kc.example.com", "https://kc.example.com");
        rejected("https://kc.example.com/auth", "https://kc.example.com/auth/../admin/api/master/clients/v2");
    }

    @Test
    public void rejectsRegistryBasedHostChange() {
        rejected("http://my_keycloak:8080", "http://my_keycloak:8080@evil.example/admin");
        rejected("http://my_keycloak", "http://my_keycloak.evil.example/admin");
    }

    @Test
    public void rejectsDifferentScheme() {
        rejected("https://kc.example.com", "http://kc.example.com/admin/api/master/clients/v2");
    }

    @Test
    public void rejectsMalformedUrl() {
        rejected("https://kc.example.com", "https://kc.example.com/admin/{bad}");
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
        allowed("https://kc.example.com", "https://kc.example.com/admin/api/my%20realm/clients/v2/a%2Fb%40c");
    }

    @Test
    public void acceptsServerUrlWithSeveralTrailingSlashes() {
        allowed("http://localhost:8080//", "http://localhost:8080///admin/api/master/clients/v2");
    }

    @Test
    public void acceptsContextPathWithTrailingSlash() {
        allowed("https://kc.example.com/auth/", "https://kc.example.com/auth//admin/api/master/clients/v2");
    }

    @Test
    public void acceptsRootPathOnServerWithoutContextPath() {
        allowed("http://localhost:8080", "http://localhost:8080/");
    }

    @Test
    public void rejectsDotSegmentEvenInsideContextPath() {
        rejected("https://kc.example.com/auth", "https://kc.example.com/auth/admin/api/../api/master/clients/v2");
    }

    @Test
    public void rejectsQueryStringImmediatelyAfterAuthority() {
        rejected("https://kc.example.com", "https://kc.example.com?@evil.example/admin");
    }

    @Test
    public void rejectsFragmentImmediatelyAfterAuthority() {
        rejected("https://kc.example.com", "https://kc.example.com#@evil.example/admin");
    }

    @Test
    public void rejectsBackslashThatBrowsersTreatAsPathSeparator() {
        rejected("https://kc.example.com", "https://kc.example.com/\\@evil.example/admin");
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

    @Test
    public void rejectsDotSegmentsThatClimbAboveContextPathAfterSeveralLevels() {
        rejected("https://kc.example.com/auth", "https://kc.example.com/auth/admin/../../other/secret");
    }

    @Test
    public void rejectsSingleDotThenDotDotOutOfContextPath() {
        rejected("https://kc.example.com/auth", "https://kc.example.com/auth/./../other");
    }

    // "%2e" is equivalent to "." (RFC 3986 section 6.2.2.2) and servlet containers ignore ";" path parameters,
    // so a server or proxy may resolve these segments. Admin API paths never contain dot segments, so any
    // path with one is rejected, even if it would resolve back under the context path.
    @Test
    public void rejectsPercentEncodedDotSegments() {
        rejected("https://kc.example.com/auth", "https://kc.example.com/auth/%2e%2e/other/secret");
        rejected("https://kc.example.com/auth", "https://kc.example.com/auth/%2E./other/secret");
        rejected("https://kc.example.com/auth", "https://kc.example.com/auth/..;/other/secret");
        rejected("https://kc.example.com/auth", "https://kc.example.com/auth/admin/%2e%2e/admin/api/master/clients/v2");
    }

    // Encoded separators and terminators, matching the variants RedirectUtilsTest covers.
    @Test
    public void rejectsEncodedSeparatorsAndTerminatorsAroundDotSegments() {
        String server = "https://kc.example.com/auth";
        for (String path : new String[] {
                "/auth/..%3b/other", "/auth/..%3B/other", "/auth/..%3Bsomething/other",
                "/auth/%2e%2e%2fother", "/auth/%2E%2E%2Fother", "/auth/%2F%2E%2E%2Fother",
                "/auth/x%2f%2E%2e%2F", "/auth/x%5C%2E.%5c", "/auth/x%5C..", "/auth/x%5C..;/",
                "/auth/%2e%2e;param=value/other",
                "/auth/..%09/other", "/auth/..%0A/other", "/auth/..%0D/other", "/auth/..%00/other",
                "/auth/%252E%252E/other", "/auth/%25252e%25252e/other",
                "/auth/.", "/auth/%2e" }) {
            rejected(server, "https://kc.example.com" + path);
        }
    }

    @Test
    public void rejectsDeeplyEncodedDotSegments() {
        // six levels of encoding, still a ".." segment once fully decoded
        rejected("https://kc.example.com/auth", "https://kc.example.com/auth/%25252525252e%25252525252e/other");
    }

    @Test(timeout = 5000)
    public void rejectsLongEncodingChainsWithoutQuadraticWork() {
        // "%" followed by many "25" pairs and "2e" would take one decoding pass per pair if decoding were unbounded
        String segment = "%" + "25".repeat(200_000) + "2e";
        rejected("https://kc.example.com/auth", "https://kc.example.com/auth/" + segment + "/admin/api/master/clients/v2");
    }

    @Test
    public void acceptsDotsThatAreNotDotSegments() {
        allowed("https://kc.example.com/auth", "https://kc.example.com/auth/admin/api/master/clients/v2/my.client");
        allowed("https://kc.example.com/auth", "https://kc.example.com/auth/admin/api/master/clients/v2/...");
        allowed("https://kc.example.com/auth", "https://kc.example.com/auth/admin/api/master/clients/v2/a..b");
        allowed("https://kc.example.com/auth", "https://kc.example.com/auth/admin/api/master/clients/v2/a%2Eb");
    }

}
