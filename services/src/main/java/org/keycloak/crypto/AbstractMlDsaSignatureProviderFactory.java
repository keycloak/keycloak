package org.keycloak.crypto;

import java.util.Set;

import org.keycloak.Config;
import org.keycloak.models.KeycloakSession;
import org.keycloak.provider.EnvironmentDependentProviderFactory;
import org.keycloak.utils.FeatureHelper;

public abstract class AbstractMlDsaSignatureProviderFactory implements SignatureProviderFactory, EnvironmentDependentProviderFactory {

    private static final Set<String> AKP_PRIVATE_JWK_CLAIMS = Set.of("priv");

    protected abstract String getAlgorithm();

    @Override
    public SignatureProvider create(KeycloakSession session) {
        return new MlDsaSignatureProvider(session, getAlgorithm());
    }

    @Override
    public Set<String> getJwkPrivateKeyClaims() {
        return AKP_PRIVATE_JWK_CLAIMS;
    }

    @Override
    public boolean isSupported(Config.Scope config) {
        return FeatureHelper.isMlDsaOAuthEnabled();
    }
}
