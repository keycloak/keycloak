package com.acme.provider.legacy.jpa.entity.client;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;

/**
 * Entity of the persistence unit of the {@code client-store} datasource, whose packages contain this package.
 */
@Entity
public class Client {
    @Id
    private String id;

    public String getId() {
        return id;
    }

    public void setId(String id) {
        this.id = id;
    }
}
