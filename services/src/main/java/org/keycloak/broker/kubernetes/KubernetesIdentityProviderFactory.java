package org.keycloak.broker.kubernetes;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import org.keycloak.Config;
import org.keycloak.broker.provider.AbstractIdentityProviderFactory;
import org.keycloak.common.Profile;
import org.keycloak.models.IdentityProviderModel;
import org.keycloak.models.KeycloakSession;
import org.keycloak.provider.EnvironmentDependentProviderFactory;
import org.keycloak.provider.ProviderConfigProperty;
import org.keycloak.provider.ProviderConfigurationBuilder;

public class KubernetesIdentityProviderFactory extends AbstractIdentityProviderFactory<KubernetesIdentityProvider> implements EnvironmentDependentProviderFactory {

    public static final String PROVIDER_ID = "kubernetes";
    public static final String ADDITIONAL_TOKEN_FORWARDING_ALLOWED_ORIGINS = "additional-token-forwarding-allowed-origins";

    private Set<String> additionalTokenForwardingAllowedOrigins = Set.of();

    @Override
    public String getName() {
        return "Kubernetes";
    }

    @Override
    public KubernetesIdentityProvider create(KeycloakSession session, IdentityProviderModel model) {
        return new KubernetesIdentityProvider(session, new KubernetesIdentityProviderConfig(model), additionalTokenForwardingAllowedOrigins);
    }

    @Override
    public void init(Config.Scope config) {
        super.init(config);
        String[] configuredOrigins = config.getArray(ADDITIONAL_TOKEN_FORWARDING_ALLOWED_ORIGINS);
        if (configuredOrigins == null) {
            additionalTokenForwardingAllowedOrigins = Set.of();
            return;
        }
        additionalTokenForwardingAllowedOrigins = Arrays.stream(configuredOrigins)
                .map(String::trim)
                .filter(origin -> !origin.isEmpty())
                .map(origin -> {
                    String normalized = KubernetesUtils.endpointOrigin(origin);
                    if (!KubernetesUtils.isValidHttpsOrigin(origin)) {
                        throw new IllegalArgumentException("Invalid HTTPS origin in " + ADDITIONAL_TOKEN_FORWARDING_ALLOWED_ORIGINS + ": " + origin);
                    }
                    return normalized;
                })
                .collect(Collectors.toUnmodifiableSet());
    }

    Set<String> getAdditionalTokenForwardingAllowedOrigins() {
        return additionalTokenForwardingAllowedOrigins;
    }

    @Override
    public List<ProviderConfigProperty> getConfigMetadata() {
        return ProviderConfigurationBuilder.create()
                .property()
                .name(ADDITIONAL_TOKEN_FORWARDING_ALLOWED_ORIGINS)
                .type(ProviderConfigProperty.MULTIVALUED_STRING_TYPE)
                .helpText("HTTPS origins allowed to receive the Kubernetes pod service account token in addition to trusted Kubernetes API server endpoints. Configure only origins that require the token.")
                .add()
                .build();
    }

    @Override
    public Map<String, String> parseConfig(KeycloakSession session, String configString) {
        throw new UnsupportedOperationException();
    }

    @Override
    public IdentityProviderModel createConfig() {
        return new KubernetesIdentityProviderConfig();
    }

    @Override
    public String getId() {
        return PROVIDER_ID;
    }

    @Override
    public boolean isSupported(Config.Scope config) {
        return Profile.isFeatureEnabled(Profile.Feature.KUBERNETES_SERVICE_ACCOUNTS);
    }

}
