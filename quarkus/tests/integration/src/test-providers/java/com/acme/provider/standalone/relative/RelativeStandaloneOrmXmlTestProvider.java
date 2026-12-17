package com.acme.provider.standalone.relative;

import java.util.Map;

import org.keycloak.it.TestProvider;

/**
 * A second provider JAR with a {@code META-INF/orm.xml} file, next to the one of
 * {@link com.acme.provider.standalone.StandaloneOrmXmlTestProvider}.
 */
public class RelativeStandaloneOrmXmlTestProvider implements TestProvider {
    @Override
    public String getName() {
        return "standalone-relative-orm-provider";
    }

    @Override
    public Class[] getClasses() {
        return new Class[] { RelativeStandaloneEntity.class };
    }

    @Override
    public Map<String, String> getManifestResources() {
        return Map.of("orm.xml", "orm.xml");
    }
}
