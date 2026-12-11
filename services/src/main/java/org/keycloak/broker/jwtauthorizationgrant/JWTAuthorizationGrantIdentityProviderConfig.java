package org.keycloak.broker.jwtauthorizationgrant;

import org.keycloak.broker.oidc.IssuerValidation;
import org.keycloak.models.IdentityProviderModel;
import org.keycloak.models.IdentityProviderType;
import org.keycloak.models.RealmModel;

import static org.keycloak.broker.oidc.OIDCIdentityProviderConfig.JWKS_URL;
import static org.keycloak.broker.oidc.OIDCIdentityProviderConfig.SUPPORTS_CLIENT_ASSERTIONS;
import static org.keycloak.broker.oidc.OIDCIdentityProviderConfig.SUPPORTS_CLIENT_ASSERTION_REUSE;
import static org.keycloak.common.util.UriUtils.checkUrl;

public class JWTAuthorizationGrantIdentityProviderConfig extends IdentityProviderModel implements JWTAuthorizationGrantConfig, IssuerValidation {

    public JWTAuthorizationGrantIdentityProviderConfig() {
    }

    public JWTAuthorizationGrantIdentityProviderConfig(IdentityProviderModel model) {
        super(model);
    }

    public boolean isSupportsClientAssertions() {
        return Boolean.parseBoolean(getConfig().get(SUPPORTS_CLIENT_ASSERTIONS));
    }

    public void setSupportsClientAssertions(boolean supportsClientAssertions) {
        getConfig().put(SUPPORTS_CLIENT_ASSERTIONS, String.valueOf(supportsClientAssertions));
    }

    public boolean isSupportsClientAssertionReuse() {
        return Boolean.parseBoolean(getConfig().get(SUPPORTS_CLIENT_ASSERTION_REUSE));
    }

    public void setSupportsClientAssertionReuse(boolean supportsClientAssertionReuse) {
        getConfig().put(SUPPORTS_CLIENT_ASSERTION_REUSE, String.valueOf(supportsClientAssertionReuse));
    }

    @Override
    public void validate(RealmModel realm) {
        checkUrl(realm.getSslRequired(), getJwksUrl(), JWKS_URL);
        validateIssuer(realm, IdentityProviderType.JWT_AUTHORIZATION_GRANT);
        if (isSupportsClientAssertions()) {
            validateIssuer(realm, IdentityProviderType.CLIENT_ASSERTION);
        }
    }
}
