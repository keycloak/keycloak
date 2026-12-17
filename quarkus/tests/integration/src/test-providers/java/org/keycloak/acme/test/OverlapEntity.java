package org.keycloak.acme.test;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;

/**
 * Entity of an extension in a package below {@code org.keycloak} that does not overlap with the packages of the default
 * persistence unit, so it belongs to the persistence unit whose packages contain it.
 */
@Entity
public class OverlapEntity {
    @Id
    private String id;
    public String getId() { return id; }
    public void setId(String id) { this.id = id; }
}
