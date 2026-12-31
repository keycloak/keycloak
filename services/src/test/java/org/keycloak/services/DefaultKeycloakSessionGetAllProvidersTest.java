package org.keycloak.services;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import org.keycloak.models.KeycloakSession;
import org.keycloak.provider.Provider;

import org.junit.Assert;
import org.junit.Test;

public class DefaultKeycloakSessionGetAllProvidersTest {

    @Test
    public void testGetAllProvidersIsOrderedByProviderId() {
        Map<String, NamedProvider> providers = new HashMap<>();
        // Identity-independent hash codes that place the providers in the reverse of id order in a HashSet
        providers.put("alpha", new NamedProvider("alpha", 3));
        providers.put("bravo", new NamedProvider("bravo", 2));
        providers.put("charlie", new NamedProvider("charlie", 1));

        DefaultKeycloakSessionFactory factory = new DefaultKeycloakSessionFactory() {
            @Override
            public KeycloakSession create() {
                return null;
            }
        };

        DefaultKeycloakSession session = new DefaultKeycloakSession(factory) {
            @Override
            protected DefaultKeycloakContext createKeycloakContext(KeycloakSession session) {
                return null;
            }

            @Override
            public <T extends Provider> Set<String> listProviderIds(Class<T> clazz) {
                return new HashSet<>(providers.keySet());
            }

            @Override
            public <T extends Provider> T getProvider(Class<T> clazz, String id) {
                return clazz.cast(providers.get(id));
            }
        };

        List<String> ids = session.getAllProviders(Provider.class).stream()
                .map(p -> ((NamedProvider) p).id)
                .collect(Collectors.toCollection(ArrayList::new));

        Assert.assertEquals(List.of("alpha", "bravo", "charlie"), ids);
    }

    private static class NamedProvider implements Provider {

        final String id;
        final int hash;

        NamedProvider(String id, int hash) {
            this.id = id;
            this.hash = hash;
        }

        @Override
        public void close() {
        }

        @Override
        public int hashCode() {
            return hash;
        }
    }
}
