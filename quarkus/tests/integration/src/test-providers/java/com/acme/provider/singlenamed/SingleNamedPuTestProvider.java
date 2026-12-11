package com.acme.provider.singlenamed;

import java.util.Map;
import org.keycloak.it.TestProvider;

import org.hibernate.SessionFactory;
import org.hibernate.SessionFactoryObserver;
import org.jboss.logging.Logger;

public class SingleNamedPuTestProvider implements TestProvider {
    @Override
    public String getName() {
        return "single-named-pu-provider";
    }

    @Override
    public Class[] getClasses() {
        return new Class[] { SingleNamedPuEntity.class };
    }

    @Override
    public Map<String, String> getManifestResources() {
        return Map.of("persistence.xml", "persistence.xml", "orm.xml", "orm.xml");
    }

    public static class CacheEnabled extends SingleNamedPuTestProvider {
        @Override
        public Class[] getClasses() {
            return new Class[] { SingleNamedPuEntity.class, CacheDisabledObserver.class };
        }

        @Override
        public Map<String, String> getManifestResources() {
            return Map.of("cached-persistence.xml", "persistence.xml", "orm.xml", "orm.xml");
        }
    }


    public static class CacheDisabledObserver implements SessionFactoryObserver {
        @Override
        public void sessionFactoryCreated(SessionFactory factory) {
            var options = factory.getSessionFactoryOptions();
            if (options.isSecondLevelCacheEnabled() || options.isQueryCacheEnabled()) {
                throw new IllegalStateException("Hibernate caching must be disabled for the custom persistence unit");
            }
            Logger.getLogger(CacheDisabledObserver.class).info("Hibernate caching is disabled for the custom persistence unit");
        }
    }
}
