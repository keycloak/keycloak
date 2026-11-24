package org.keycloak.scim.model.user;

import org.keycloak.Config.Scope;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.KeycloakSessionFactory;
import org.keycloak.scim.resource.ScimOrganizationContext;
import org.keycloak.scim.resource.spi.ScimResourceTypeProviderFactory;

public class UserResourceTypeProviderFactory implements ScimResourceTypeProviderFactory<UserResourceTypeProvider> {

    @Override
    public UserResourceTypeProvider create(KeycloakSession session) {
        ScimOrganizationContext organization = ScimOrganizationContext.get(session);

        if (organization != null) {
            return new OrganizationMemberResourceTypeProvider(session, organization);
        }

        return new UserResourceTypeProvider(session);
    }

    @Override
    public void init(Scope config) {

    }

    @Override
    public void postInit(KeycloakSessionFactory factory) {

    }

    @Override
    public void close() {

    }

    @Override
    public String getId() {
        return "Users";
    }
}
