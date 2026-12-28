package org.keycloak.broker.kubernetes;

import java.util.List;
import java.util.Set;

import org.keycloak.Config;
import org.keycloak.provider.ProviderConfigProperty;
import org.keycloak.utils.JsonConfigProvider;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import static org.keycloak.broker.kubernetes.KubernetesIdentityProviderFactory.ADDITIONAL_TOKEN_FORWARDING_ALLOWED_ORIGINS;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

class KubernetesIdentityProviderFactoryTest {

    @Test
    void initSetsEmptyOriginsWhenNoOriginsConfigured() {
        KubernetesIdentityProviderFactory factory = new KubernetesIdentityProviderFactory();

        factory.init(scope());

        assertEquals(Set.of(), factory.getAdditionalTokenForwardingAllowedOrigins());
        assertNotNull(factory.create(null, new KubernetesIdentityProviderConfig()));
    }

    @Test
    void initParsesAndNormalizesValidHttpsOrigins() {
        KubernetesIdentityProviderFactory factory = new KubernetesIdentityProviderFactory();

        factory.init(scope(
                "https://EXAMPLE.COM",
                " https://api.cluster.local:8443 ",
                "https://oidc.eks.us-east-1.amazonaws.com/",
                "https://example.com:443"));

        assertEquals(Set.of(
                "https://example.com",
                "https://api.cluster.local:8443",
                "https://oidc.eks.us-east-1.amazonaws.com"),
                factory.getAdditionalTokenForwardingAllowedOrigins());
        assertNotNull(factory.create(null, new KubernetesIdentityProviderConfig()));
    }

    @Test
    void initThrowsIllegalArgumentExceptionForInvalidHttpsOrigins() {
        KubernetesIdentityProviderFactory factory = new KubernetesIdentityProviderFactory();

        assertThrows(IllegalArgumentException.class, () -> factory.init(scope("http://insecure.example.com")));
        assertThrows(IllegalArgumentException.class, () -> factory.init(scope("https://example.com/path/not/allowed")));
        assertThrows(IllegalArgumentException.class, () -> factory.init(scope("not-a-url")));
    }

    @Test
    void getConfigMetadataContainsAllowedOriginsProperty() {
        KubernetesIdentityProviderFactory factory = new KubernetesIdentityProviderFactory();
        List<ProviderConfigProperty> metadata = factory.getConfigMetadata();

        assertNotNull(metadata);
        assertEquals(1, metadata.size());
        ProviderConfigProperty property = metadata.get(0);
        assertEquals(ADDITIONAL_TOKEN_FORWARDING_ALLOWED_ORIGINS, property.getName());
        assertEquals(ProviderConfigProperty.MULTIVALUED_STRING_TYPE, property.getType());
    }

    private static Config.Scope scope(String... origins) {
        ObjectNode config = JsonNodeFactory.instance.objectNode();
        if (origins.length > 0) {
            ArrayNode array = config.putArray(ADDITIONAL_TOKEN_FORWARDING_ALLOWED_ORIGINS);
            for (String origin : origins) {
                array.add(origin);
            }
        }
        return new JsonConfigProvider(config).new JsonScope(config);
    }
}
