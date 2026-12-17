package org.keycloak.quarkus.runtime.configuration.mappers;

import java.util.Collection;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.keycloak.quarkus.runtime.configuration.HibernateOrmProperties;
import org.keycloak.quarkus.runtime.configuration.HibernateOrmProperties.HibernateOrmProperty;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class DatabasePropertyMappersTest {

    private static final Set<String> LISTED = Stream.of(DatabasePropertyMappers.HIBERNATE_ORM_PROPERTIES_NOT_EXPOSED,
            DatabasePropertyMappers.HIBERNATE_ORM_PROPERTIES_OF_NAMED_UNITS_ONLY).flatMap(Set::stream).collect(Collectors.toSet());

    private static final Set<String> LISTED_DEPRECATED_PROPERTIES = new TreeSet<>(Set.of("blocking", "multitenant-schema-datasource",
            "database.generation", "database.generation.create-schemas", "database.generation.halt-on-error",
            "database.globally-quoted-identifiers", "metadata-builder-contributor"));

    // After a Quarkus rename, the old entry restricts nothing and the new name gets an option.
    @Test
    public void theListedHibernateOrmPropertiesExist() {
        Collection<HibernateOrmProperty> properties = HibernateOrmProperties.getProperties().values();
        LISTED.forEach(listed -> assertTrue(("Quarkus no longer has the Hibernate ORM property or group quarkus.hibernate-orm.%s, which DatabasePropertyMappers lists. "
                + "Replace it with its new name or remove it, and update the lists in docs/guides/server/db.adoc.").formatted(listed),
                properties.stream().anyMatch(property -> !DatabasePropertyMappers.matchesNone(property.suffix(), Set.of(listed)))));
    }

    // Quarkus deprecates a property when it adds the one that replaces it. The deprecated one stays listed, so only this
    // test notices that the new one is not listed.
    @Test
    public void theListedDeprecatedHibernateOrmPropertiesAreKnown() {
        Set<String> listedDeprecated = HibernateOrmProperties.getProperties().values().stream()
                .filter(HibernateOrmProperty::deprecated)
                .map(HibernateOrmProperty::suffix)
                .filter(suffix -> !DatabasePropertyMappers.matchesNone(suffix, LISTED))
                .collect(Collectors.toCollection(TreeSet::new));
        assertEquals("The deprecated Hibernate ORM properties that DatabasePropertyMappers lists changed. List the property that replaces a newly "
                + "deprecated one like the deprecated one. Then update LISTED_DEPRECATED_PROPERTIES and the lists in docs/guides/server/db.adoc.",
                LISTED_DEPRECATED_PROPERTIES, listedDeprecated);
    }
}
