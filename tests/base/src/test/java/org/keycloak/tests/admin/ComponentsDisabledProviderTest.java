package org.keycloak.tests.admin;

import java.util.List;

import org.keycloak.admin.client.Keycloak;
import org.keycloak.component.ComponentModel;
import org.keycloak.models.AdminRoles;
import org.keycloak.models.Constants;
import org.keycloak.models.LDAPConstants;
import org.keycloak.models.RealmModel;
import org.keycloak.models.jpa.RealmAdapter;
import org.keycloak.representations.idm.ComponentRepresentation;
import org.keycloak.storage.UserStorageProvider;
import org.keycloak.testframework.annotations.InjectAdminClient;
import org.keycloak.testframework.annotations.InjectRealm;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.realm.ClientBuilder;
import org.keycloak.testframework.realm.ManagedRealm;
import org.keycloak.testframework.realm.RealmBuilder;
import org.keycloak.testframework.realm.RealmConfig;
import org.keycloak.testframework.realm.UserBuilder;
import org.keycloak.testframework.remote.runonserver.InjectRunOnServer;
import org.keycloak.testframework.remote.runonserver.RunOnServerClient;
import org.keycloak.testframework.server.KeycloakServerConfig;
import org.keycloak.testframework.server.KeycloakServerConfigBuilder;

import org.junit.jupiter.api.Test;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.is;

@KeycloakIntegrationTest(config = ComponentsDisabledProviderTest.DisabledLdapServerConfig.class)
public class ComponentsDisabledProviderTest {

    @InjectRealm(config = ViewRealmConfig.class)
    ManagedRealm managedRealm;

    @InjectAdminClient(mode = InjectAdminClient.Mode.MANAGED_REALM, client = "myclient", user = "viewer")
    Keycloak viewer;

    @InjectRunOnServer
    RunOnServerClient runOnServer;

    @Test
    public void testConfigIsMaskedWhenProviderIsDisabled() {
        String realmName = managedRealm.getName();
        runOnServer.run(session -> {
            RealmModel realm = session.realms().getRealmByName(realmName);
            ComponentModel model = new ComponentModel();
            model.setName("disabled-ldap");
            model.setParentId(realm.getId());
            model.setProviderType(UserStorageProvider.class.getName());
            model.setProviderId(LDAPConstants.LDAP_PROVIDER);
            model.getConfig().putSingle(LDAPConstants.BIND_DN, "cn=admin");
            model.getConfig().putSingle(LDAPConstants.BIND_CREDENTIAL, "secret");

            // allows to store the component although its provider is disabled
            System.setProperty(RealmAdapter.COMPONENT_PROVIDER_EXISTS_DISABLED, "true");
            try {
                realm.importComponentModel(model);
            } finally {
                System.clearProperty(RealmAdapter.COMPONENT_PROVIDER_EXISTS_DISABLED);
            }
        });

        List<ComponentRepresentation> components = viewer.realm(realmName).components()
                .query(null, UserStorageProvider.class.getName());

        assertThat(components, hasSize(1));
        ComponentRepresentation component = components.get(0);
        assertThat(component.getName(), is("disabled-ldap"));
        assertThat(component.getConfig().get(LDAPConstants.BIND_CREDENTIAL), contains(ComponentRepresentation.SECRET_VALUE));
        // without the provider it is not known which properties are secret, so all of them are masked
        assertThat(component.getConfig().get(LDAPConstants.BIND_DN), contains(ComponentRepresentation.SECRET_VALUE));
    }

    public static class DisabledLdapServerConfig implements KeycloakServerConfig {
        @Override
        public KeycloakServerConfigBuilder configure(KeycloakServerConfigBuilder config) {
            return config.spiOption("storage", LDAPConstants.LDAP_PROVIDER, "enabled", "false");
        }
    }

    public static class ViewRealmConfig implements RealmConfig {
        @Override
        public RealmBuilder configure(RealmBuilder realm) {
            return realm.clients(ClientBuilder.create("myclient").secret("mysecret").directAccessGrantsEnabled(true))
                    .users(UserBuilder.create("viewer").password("password").name("View", "Er").email("viewer@localhost")
                            .emailVerified(true).clientRoles(Constants.REALM_MANAGEMENT_CLIENT_ID, AdminRoles.VIEW_REALM));
        }
    }
}
