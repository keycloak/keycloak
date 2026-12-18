package org.keycloak.rest.admin.api;

import org.keycloak.admin.api.AdminApi;
import org.keycloak.admin.api.client.ClientsApi;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.RealmModel;
import org.keycloak.rest.admin.api.client.DefaultClientsApi;
import org.keycloak.services.error.ProblemException;
import org.keycloak.services.error.ProblemType;
import org.keycloak.services.resources.admin.AdminRoot;

public class DefaultAdminApi implements AdminApi {
    private final KeycloakSession session;
    private final RealmModel realm;

    public DefaultAdminApi(KeycloakSession session, String realmName) {
        this.session = session;
        AdminRoot.authenticateRealmAdminRequest(session);
        RealmModel realm = session.realms().getRealmByName(realmName);
        if (realm == null) throw new ProblemException(ProblemType.NOT_FOUND, "Realm not found.");
        session.getContext().setRealm(realm);
        this.realm = realm;
    }

    @Override
    public ClientsApi clientsV2() {
        return new DefaultClientsApi(session, realm);
    }
}
