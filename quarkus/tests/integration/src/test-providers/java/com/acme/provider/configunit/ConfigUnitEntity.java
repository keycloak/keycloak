package com.acme.provider.configunit;

import jakarta.persistence.Cacheable;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import org.keycloak.provider.Provider;

/**
 * Entity of a persistence unit defined through {@code db-jpa-packages-<datasource>}.
 * Implements an interface of keycloak-server-spi to assert that the class hierarchy is assigned to the unit as well.
 * Marked as cacheable to assert that the unit works without the second-level cache, which Keycloak does not support
 * and whose JCache implementation the server does not include.
 */
@Entity
@Cacheable
@Table(name = "CONFIG_UNIT_ENTITY")
public class ConfigUnitEntity implements Provider {

    @Id
    private String id;

    public String getId() {
        return id;
    }

    public void setId(String id) {
        this.id = id;
    }

    @Override
    public void close() {
    }
}
