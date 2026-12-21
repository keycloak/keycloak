/*
 * Copyright 2026 Red Hat, Inc. and/or its affiliates
 * and other contributors as indicated by the @author tags.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.keycloak.models.jpa;

import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import jakarta.persistence.EntityManager;

import org.keycloak.connections.jpa.JpaConnectionProvider;
import org.keycloak.connections.jpa.dialect.KeycloakH2Dialect;
import org.keycloak.connections.jpa.updater.liquibase.custom.JpaUpdate27_0_0_IdentityProviderDisplayNameKey;
import org.keycloak.models.Constants;
import org.keycloak.models.IdentityProviderModel;
import org.keycloak.models.KeycloakContext;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.KeycloakSessionFactory;
import org.keycloak.models.ModelDuplicateException;
import org.keycloak.models.RealmModel;
import org.keycloak.models.jpa.entities.IdentityProviderEntity;

import liquibase.database.Database;
import liquibase.database.DatabaseFactory;
import liquibase.database.jvm.JdbcConnection;
import org.hibernate.Session;
import org.hibernate.SessionFactory;
import org.hibernate.boot.MetadataSources;
import org.hibernate.boot.registry.StandardServiceRegistry;
import org.hibernate.boot.registry.StandardServiceRegistryBuilder;
import org.hibernate.bytecode.internal.none.BytecodeProviderImpl;
import org.hibernate.bytecode.spi.BytecodeProvider;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;

/**
 * Verifies {@link JpaIdentityProviderStorageProvider} display name uniqueness and backward compatibility against an
 * in-memory H2 Hibernate session.
 */
public class JpaIdentityProviderStorageProviderDisplayNameTest {

    private StandardServiceRegistry registry;
    private SessionFactory sessionFactory;
    private EntityManager em;
    private Map<String, Object> sessionAttributes;
    private String currentRealmId;
    private JpaIdentityProviderStorageProvider provider;

    /**
     * Called with the JDBC URL of the empty database before Hibernate creates the schema.
     */
    protected void prepareDatabase(String url) throws Exception {
    }

    @Before
    public void setUp() throws Exception {
        String url = "jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1;NON_KEYWORDS=VALUE";
        prepareDatabase(url);
        registry = new StandardServiceRegistryBuilder()
                .applySetting("hibernate.connection.url", url)
                .applySetting("hibernate.dialect", KeycloakH2Dialect.class.getName())
                .applySetting("hibernate.hbm2ddl.auto", "create-drop")
                .addService(BytecodeProvider.class, new BytecodeProviderImpl())
                .build();
        sessionFactory = new MetadataSources(registry)
                .addAnnotatedClass(IdentityProviderEntity.class)
                .buildMetadata()
                .buildSessionFactory();

        em = sessionFactory.createEntityManager();
        em.getTransaction().begin();
        sessionAttributes = new HashMap<>();
        currentRealmId = "realm-1";

        RealmModel realmProxy = (RealmModel) Proxy.newProxyInstance(
                RealmModel.class.getClassLoader(),
                new Class<?>[]{RealmModel.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getId" -> currentRealmId;
                    case "getName" -> currentRealmId;
                    default -> throw new UnsupportedOperationException(method.getName());
                });

        KeycloakContext contextProxy = (KeycloakContext) Proxy.newProxyInstance(
                KeycloakContext.class.getClassLoader(),
                new Class<?>[]{KeycloakContext.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getRealm" -> realmProxy;
                    default -> throw new UnsupportedOperationException(method.getName());
                });

        KeycloakSessionFactory factoryProxy = (KeycloakSessionFactory) Proxy.newProxyInstance(
                KeycloakSessionFactory.class.getClassLoader(),
                new Class<?>[]{KeycloakSessionFactory.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "publish" -> null;
                    default -> throw new UnsupportedOperationException(method.getName());
                });

        JpaConnectionProvider jpaConnProxy = (JpaConnectionProvider) Proxy.newProxyInstance(
                JpaConnectionProvider.class.getClassLoader(),
                new Class<?>[]{JpaConnectionProvider.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getEntityManager" -> em;
                    default -> throw new UnsupportedOperationException(method.getName());
                });

        KeycloakSession session = (KeycloakSession) Proxy.newProxyInstance(
                KeycloakSession.class.getClassLoader(),
                new Class<?>[]{KeycloakSession.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getProvider" -> {
                        if (args != null && args.length == 1 && args[0] == JpaConnectionProvider.class) {
                            yield jpaConnProxy;
                        }
                        throw new UnsupportedOperationException(method.getName());
                    }
                    case "getContext" -> contextProxy;
                    case "getKeycloakSessionFactory" -> factoryProxy;
                    case "getAttribute" -> sessionAttributes.get(args[0]);
                    case "setAttribute" -> sessionAttributes.put((String) args[0], args[1]);
                    case "removeAttribute" -> sessionAttributes.remove(args[0]);
                    default -> throw new UnsupportedOperationException(method.getName());
                });

        provider = new JpaIdentityProviderStorageProvider(session);
    }

    @After
    public void tearDown() {
        if (em != null) {
            if (em.getTransaction().isActive()) {
                em.getTransaction().rollback();
            }
            em.close();
        }
        if (sessionFactory != null) {
            sessionFactory.close();
        }
        if (registry != null) {
            StandardServiceRegistryBuilder.destroy(registry);
        }
    }

    // https://github.com/keycloak/keycloak/issues/39100
    @Test
    public void testDuplicateDisplayNameInSameRealm() {
        provider.create(model("idp-1", "Corporate SSO", "oidc"));

        ModelDuplicateException ex = assertThrows(ModelDuplicateException.class,
                () -> provider.create(model("idp-2", "Corporate SSO", "oidc")));
        assertEquals(IdentityProviderModel.DISPLAY_NAME, ex.getDuplicateFieldName());
        assertEquals("Display name 'Corporate SSO' already exists.", ex.getMessage());

        // different provider type, same realm
        ex = assertThrows(ModelDuplicateException.class, () -> provider.create(model("idp-saml", "corporate sso", "saml")));
        assertEquals(IdentityProviderModel.DISPLAY_NAME, ex.getDuplicateFieldName());

        // same display name in another realm
        currentRealmId = "realm-2";
        provider.create(model("idp-other-realm", "Corporate SSO", "oidc"));
    }

    @Test
    public void testDisplayNameIgnoresCaseAndSurroundingWhitespace() {
        provider.create(model("idp-1", "Corporate SSO", "oidc"));

        for (String variant : new String[] {"CORPORATE SSO", "corporate sso", "  Corporate SSO  ", "\tCorporate SSO\n"}) {
            ModelDuplicateException ex = assertThrows(ModelDuplicateException.class,
                    () -> provider.create(model("idp-dup", variant, "oidc")));
            assertEquals("Display name '" + variant.trim() + "' already exists.", ex.getMessage());
        }

        // whitespace inside the name is not normalized
        provider.create(model("idp-2", "Corporate  SSO", "oidc"));
    }

    @Test
    public void testStoredDisplayNameWithTabsAndNewlines() {
        // The stored name is trimmed the same way as the new one, so the order of creation does not matter.
        provider.create(model("idp-1", "\tCorporate SSO\n", "oidc"));

        ModelDuplicateException ex = assertThrows(ModelDuplicateException.class,
                () -> provider.create(model("idp-2", "Corporate SSO", "oidc")));
        assertEquals("Display name 'Corporate SSO' already exists.", ex.getMessage());

        IdentityProviderModel other = provider.create(model("idp-3", "Partner SSO", "oidc"));
        other.setDisplayName("corporate sso");
        assertThrows(ModelDuplicateException.class, () -> provider.update(other));
    }

    @Test
    public void testRenameUsesTheSameCaseRuleAsTheDuplicateLookup() {
        // Java's equalsIgnoreCase treats the dotted capital I as the same letter as I, while SQL UPPER on H2 does not.
        provider.create(model("idp-1", "\u0130dP", "oidc"));

        assertThrows(ModelDuplicateException.class, () -> provider.create(model("idp-2", "IdP", "oidc")));

        IdentityProviderModel other = provider.create(model("idp-3", "Partner SSO", "oidc"));
        other.setDisplayName("IDP");
        assertThrows(ModelDuplicateException.class, () -> provider.update(other));
        other.setDisplayName("\u0130dP");
        assertThrows(ModelDuplicateException.class, () -> provider.update(other));
    }

    @Test
    public void testDuplicateOfAnUpgradedIdentityProviderIsRejected() {
        provider.create(model("idp-1", "Corporate SSO", "oidc"));
        em.flush();
        // An identity provider stored before the upgrade has no key until the migration computes it.
        em.createNativeQuery("UPDATE IDENTITY_PROVIDER SET DISPLAY_NAME_KEY = NULL").executeUpdate();
        em.createNativeQuery("CREATE TABLE REALM (ID VARCHAR(36) PRIMARY KEY)").executeUpdate();
        em.createNativeQuery("INSERT INTO REALM VALUES ('" + currentRealmId + "')").executeUpdate();
        em.clear();

        em.unwrap(Session.class).doWork(connection -> {
            try {
                Database database = DatabaseFactory.getInstance().findCorrectDatabaseImplementation(new JdbcConnection(connection));
                database.execute(new JpaUpdate27_0_0_IdentityProviderDisplayNameKey().generateStatements(database), List.of());
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });

        assertThrows(ModelDuplicateException.class, () -> provider.create(model("idp-2", " CORPORATE SSO ", "oidc")));
    }

    @Test
    public void testUnicodeSpacesAroundTheNameAreIgnored() {
        provider.create(model("idp-1", "Corporate SSO", "oidc"));

        ModelDuplicateException ex = assertThrows(ModelDuplicateException.class,
                () -> provider.create(model("idp-2", "\u00a0Corporate SSO\u2003", "oidc")));
        assertEquals("Display name 'Corporate SSO' already exists.", ex.getMessage());

        // a name made only of Unicode spaces is blank, and blank names may repeat
        provider.create(model("idp-3", "\u00a0", "oidc"));
        provider.create(model("idp-4", "\u3000", "oidc"));
    }

    @Test
    public void testAccentsAreNotIgnored() {
        provider.create(model("idp-1", "Cafe", "oidc"));
        provider.create(model("idp-2", "Caf\u00e9", "oidc"));

        assertThrows(ModelDuplicateException.class, () -> provider.create(model("idp-3", "CAF\u00c9", "oidc")));
    }

    @Test
    public void testDisplayNameStoredAsGiven() {
        IdentityProviderModel created = provider.create(model("idp-1", " Corporate SSO ", "oidc"));
        assertEquals(" Corporate SSO ", created.getDisplayName());
        assertEquals(" Corporate SSO ", em.find(IdentityProviderEntity.class, created.getInternalId()).getDisplayName());

        // stored untrimmed name still blocks a trimmed duplicate
        assertThrows(ModelDuplicateException.class, () -> provider.create(model("idp-2", "Corporate SSO", "oidc")));
    }

    @Test
    public void testBlankDisplayNames() {
        provider.create(model("idp-null-1", null, "oidc"));
        provider.create(model("idp-null-2", null, "oidc"));
        provider.create(model("idp-empty-1", "", "oidc"));
        provider.create(model("idp-empty-2", "   ", "oidc"));
        provider.create(model("idp-tabs", "\t\n", "oidc"));
        // only control characters or Unicode spaces
        provider.create(model("idp-control-1", "\u0000", "oidc"));
        provider.create(model("idp-control-2", "\u0007\u001F", "oidc"));
        provider.create(model("idp-emspace-1", "\u2003", "oidc"));
        provider.create(model("idp-emspace-2", "\u2003", "oidc"));

        IdentityProviderModel named = provider.create(model("idp-named", "Unique SSO", "oidc"));
        named.setDisplayName("");
        provider.update(named);
        assertEquals("", em.find(IdentityProviderEntity.class, named.getInternalId()).getDisplayName());
    }

    @Test
    public void testUpdateToExistingDisplayName() {
        provider.create(model("idp-1", "Corporate SSO", "oidc"));
        IdentityProviderModel other = provider.create(model("idp-2", "Partner SSO", "oidc"));

        // keep own name, or change only case and surrounding whitespace
        other.setEnabled(false);
        provider.update(other);
        other.setDisplayName(" partner sso ");
        provider.update(other);

        other.setDisplayName("corporate sso");
        ModelDuplicateException ex = assertThrows(ModelDuplicateException.class, () -> provider.update(other));
        assertEquals(IdentityProviderModel.DISPLAY_NAME, ex.getDuplicateFieldName());
    }

    @Test
    public void testUpdateToDisplayNameOfOtherProviderType() {
        provider.create(model("oidc-1", "Corporate SSO", "oidc"));
        IdentityProviderModel saml = provider.create(model("saml-1", "Partner SSO", "saml"));

        saml.setDisplayName("Corporate SSO");
        assertThrows(ModelDuplicateException.class, () -> provider.update(saml));
    }

    @Test
    public void testExistingDuplicateDisplayNames() {
        IdentityProviderEntity legacy1 = persistLegacyEntity("legacy-1", " Legacy SSO ", "oidc");
        IdentityProviderEntity legacy2 = persistLegacyEntity("legacy-2", "Legacy SSO", "oidc");
        persistLegacyEntity("legacy-3", "Other SSO", "oidc");
        em.flush();

        // edit a duplicate without changing its display name
        IdentityProviderModel updateLegacy2 = model("legacy-2", "Legacy SSO", "oidc");
        updateLegacy2.setInternalId(legacy2.getInternalId());
        updateLegacy2.setEnabled(false);
        provider.update(updateLegacy2);
        assertFalse(em.find(IdentityProviderEntity.class, legacy2.getInternalId()).isEnabled());

        // change only case and surrounding whitespace of a duplicate
        IdentityProviderModel updateLegacy1 = model("legacy-1", "LEGACY sso", "oidc");
        updateLegacy1.setInternalId(legacy1.getInternalId());
        provider.update(updateLegacy1);
        assertEquals("LEGACY sso", em.find(IdentityProviderEntity.class, legacy1.getInternalId()).getDisplayName());

        // create another duplicate
        assertThrows(ModelDuplicateException.class, () -> provider.create(model("new-dup", "Legacy SSO", "oidc")));

        // rename a duplicate to another existing display name
        updateLegacy2.setDisplayName("Other SSO");
        assertThrows(ModelDuplicateException.class, () -> provider.update(updateLegacy2));

        // rename a duplicate to a unique display name
        updateLegacy2.setDisplayName("Legacy SSO 2");
        provider.update(updateLegacy2);
        assertEquals("Legacy SSO 2", em.find(IdentityProviderEntity.class, legacy2.getInternalId()).getDisplayName());
    }

    @Test
    public void testDisplayNameNotNormalizedInside() {
        provider.create(model("idp-1", "Corporate SSO", "oidc"));

        // only case and surrounding whitespace are ignored
        for (String variant : new String[] {"Corporate  SSO", "Corporate\tSSO", "CorporateSSO", "Corporate\u00A0SSO",
                "Corporate\u200BSSO", "\u0421orporate SSO"}) {
            provider.create(model("idp-" + variant.hashCode(), variant, "oidc"));
        }
    }

    @Test
    public void testDuplicateDisplayNameErrorMessage() {
        provider.create(model("idp-1", "Corporate SSO", "oidc"));
        ModelDuplicateException ex = assertThrows(ModelDuplicateException.class,
                () -> provider.create(model("idp-2", "\tCorporate SSO\r\n", "oidc")));
        assertEquals("Display name 'Corporate SSO' already exists.", ex.getMessage());
    }

    @Test
    public void testRealmImportSkipsDisplayNameCheck() {
        sessionAttributes.put(Constants.IDP_SKIP_DISPLAY_NAME_UNIQUENESS_CHECK, Boolean.TRUE);
        provider.create(model("import-1", "Imported SSO", "oidc"));
        provider.create(model("import-2", "Imported SSO", "oidc"));
    }

    private IdentityProviderEntity persistLegacyEntity(String alias, String displayName, String providerId) {
        IdentityProviderEntity entity = new IdentityProviderEntity();
        entity.setInternalId(UUID.randomUUID().toString());
        entity.setRealmId(currentRealmId);
        entity.setAlias(alias);
        entity.setDisplayName(displayName);
        entity.setProviderId(providerId);
        entity.setEnabled(true);
        em.persist(entity);
        return entity;
    }

    private static IdentityProviderModel model(String alias, String displayName, String providerId) {
        IdentityProviderModel model = new IdentityProviderModel();
        model.setAlias(alias);
        model.setDisplayName(displayName);
        model.setProviderId(providerId);
        model.setEnabled(true);
        return model;
    }
}
