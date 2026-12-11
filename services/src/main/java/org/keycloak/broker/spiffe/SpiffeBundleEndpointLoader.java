package org.keycloak.broker.spiffe;

import java.util.List;
import java.util.concurrent.TimeUnit;

import org.keycloak.common.util.Time;
import org.keycloak.crypto.KeyWrapper;
import org.keycloak.crypto.PublicKeysWrapper;
import org.keycloak.http.simple.SimpleHttp;
import org.keycloak.jose.jwk.JWK;
import org.keycloak.keys.PublicKeyLoader;
import org.keycloak.models.KeycloakSession;
import org.keycloak.util.JWKSUtils;
import org.keycloak.util.JsonSerialization;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.JsonNode;

public class SpiffeBundleEndpointLoader implements PublicKeyLoader {

    private static final String JWKS_KEYS = "keys";
    private static final long BUNDLE_MAP_REFRESH_INTERVAL_MILLIS = TimeUnit.MINUTES.toMillis(5);

    private final KeycloakSession session;
    private final String bundleEndpoint;
    /** Domain name used to select a bundle from the map, without the {@code spiffe://} prefix. */
    private final String trustDomain;

    /** Stable discriminator across loader instances with the same trust domain and endpoint. */
    private final String keySource;

    public SpiffeBundleEndpointLoader(KeycloakSession session, String bundleEndpoint) {
        this(session, bundleEndpoint, null);
    }

    /**
     * Creates a loader for a SPIFFE bundle endpoint.
     *
     * @param session session used to fetch the bundle
     * @param bundleEndpoint URL of the bundle map or single bundle
     * @param trustDomain configured trust domain in {@code spiffe://<domain>} form, or {@code null} for a single bundle
     */
    public SpiffeBundleEndpointLoader(KeycloakSession session, String bundleEndpoint, String trustDomain) {
        this.session = session;
        this.bundleEndpoint = bundleEndpoint;
        this.trustDomain = trustDomain == null ? null : trustDomain.substring(SpiffeConstants.SPIFFE_URI_PREFIX.length());
        this.keySource = trustDomain + "\n" + bundleEndpoint;
    }

    /**
     * {@inheritDoc}
     * SPIFFE binds the source to both the configured trust domain and the endpoint that publishes its keys.
     */
    @Override
    public String getKeySource() {
        return keySource;
    }

    @Override
    public PublicKeysWrapper loadKeys() throws Exception {
        String response = SimpleHttp.create(session).doGet(bundleEndpoint).acceptJson().asString();
        JsonNode bundle = JsonSerialization.mapper.reader().with(JsonParser.Feature.STRICT_DUPLICATE_DETECTION).readTree(response);
        if (bundle == null || !bundle.isObject()) {
            throw new IllegalArgumentException("Invalid SPIFFE bundle response");
        }
        boolean bundleMap = bundle.has(SpiffeConstants.TRUST_DOMAINS);
        if (bundleMap) {
            JsonNode trustDomains = bundle.get(SpiffeConstants.TRUST_DOMAINS);
            if (!trustDomains.isObject()) {
                throw new IllegalArgumentException("Invalid SPIFFE bundle map");
            }
            JsonNode selected = trustDomain == null ? null : trustDomains.get(trustDomain);
            if (selected == null) {
                return bundleMapKeys(List.of());
            }
            bundle = selected;
        }
        if (!bundle.isObject() || !bundle.path(JWKS_KEYS).isArray()) {
            throw new IllegalArgumentException("Invalid SPIFFE bundle");
        }
        SpiffeJSONWebKeySet jwks = JsonSerialization.mapper.treeToValue(bundle, SpiffeJSONWebKeySet.class);
        PublicKeysWrapper keysWrapper = JWKSUtils.getKeyWrappersForUse(jwks, JWK.Use.JWT_SVID, !bundleMap);
        if (!bundleMap && keysWrapper.getKeys().isEmpty()) {
            keysWrapper = JWKSUtils.getKeyWrappersForUse(jwks, JWK.Use.SIG, true);
        }
        if (bundleMap) {
            return bundleMapKeys(keysWrapper.getKeys());
        }
        Long refreshHint = jwks.getSpiffeRefreshHint();
        if (refreshHint == null) {
            return keysWrapper;
        }
        // Give freshly fetched keys a validity window even for a zero-second hint.
        return new PublicKeysWrapper(keysWrapper.getKeys(), Time.currentTimeMillis() + TimeUnit.SECONDS.toMillis(Math.max(1, refreshHint)));
    }

    /** Wraps keys with the bundle map's five-minute refresh interval, including an empty set for a withdrawn domain. */
    private static PublicKeysWrapper bundleMapKeys(List<KeyWrapper> keys) {
        return new PublicKeysWrapper(keys, Time.currentTimeMillis() + BUNDLE_MAP_REFRESH_INTERVAL_MILLIS);
    }

}
