package org.keycloak.headers;

import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.Map;

import jakarta.ws.rs.core.MultivaluedHashMap;
import jakarta.ws.rs.core.MultivaluedMap;

import org.keycloak.models.BrowserSecurityHeaders;
import org.keycloak.models.KeycloakContext;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.RealmModel;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

public class DefaultSecurityHeadersProviderTest {

    private static final String REPORTING_ENDPOINTS_VALUE = "csp-endpoint=\"https://reports.example.com/csp\"";

    private DefaultSecurityHeadersProvider providerWithHeaders(Map<String, String> browserSecurityHeaders) {
        RealmModel realm = (RealmModel) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{RealmModel.class},
                (proxy, method, args) -> {
                    if (method.getName().equals("getBrowserSecurityHeaders")) {
                        return browserSecurityHeaders;
                    }
                    throw new UnsupportedOperationException(method.getName());
                });
        KeycloakContext context = (KeycloakContext) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{KeycloakContext.class},
                (proxy, method, args) -> {
                    if (method.getName().equals("getRealm")) {
                        return realm;
                    }
                    throw new UnsupportedOperationException(method.getName());
                });
        KeycloakSession session = (KeycloakSession) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{KeycloakSession.class},
                (proxy, method, args) -> {
                    if (method.getName().equals("getContext")) {
                        return context;
                    }
                    throw new UnsupportedOperationException(method.getName());
                });
        return new DefaultSecurityHeadersProvider(session);
    }

    @Test
    public void testReportingEndpointsAbsentWhenUnset() {
        Map<String, String> realmHeaders = new HashMap<>(BrowserSecurityHeaders.realmDefaultHeaders);

        MultivaluedMap<String, Object> headers = new MultivaluedHashMap<>();
        providerWithHeaders(realmHeaders).addHeaders(headers);

        assertFalse(headers.containsKey(BrowserSecurityHeaders.REPORTING_ENDPOINTS.getHeaderName()));
        // the other default headers are emitted unchanged
        assertEquals(BrowserSecurityHeaders.X_FRAME_OPTIONS.getDefaultValue(), headers.getFirst(BrowserSecurityHeaders.X_FRAME_OPTIONS.getHeaderName()));
        assertEquals(BrowserSecurityHeaders.CONTENT_SECURITY_POLICY.getDefaultValue(), headers.getFirst(BrowserSecurityHeaders.CONTENT_SECURITY_POLICY.getHeaderName()));
        assertEquals(BrowserSecurityHeaders.REFERRER_POLICY.getDefaultValue(), headers.getFirst(BrowserSecurityHeaders.REFERRER_POLICY.getHeaderName()));
    }

    @Test
    public void testReportingEndpointsEmittedExactlyWhenSet() {
        Map<String, String> realmHeaders = new HashMap<>(BrowserSecurityHeaders.realmDefaultHeaders);
        realmHeaders.put(BrowserSecurityHeaders.REPORTING_ENDPOINTS.getKey(), REPORTING_ENDPOINTS_VALUE);

        MultivaluedMap<String, Object> headers = new MultivaluedHashMap<>();
        providerWithHeaders(realmHeaders).addHeaders(headers);

        assertEquals(REPORTING_ENDPOINTS_VALUE, headers.getFirst(BrowserSecurityHeaders.REPORTING_ENDPOINTS.getHeaderName()));
        // setting the new header does not change the other headers
        assertEquals(BrowserSecurityHeaders.X_FRAME_OPTIONS.getDefaultValue(), headers.getFirst(BrowserSecurityHeaders.X_FRAME_OPTIONS.getHeaderName()));
        assertEquals(BrowserSecurityHeaders.STRICT_TRANSPORT_SECURITY.getDefaultValue(), headers.getFirst(BrowserSecurityHeaders.STRICT_TRANSPORT_SECURITY.getHeaderName()));
    }
}
