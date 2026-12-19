package com.acme.provider.legacy.jpa.entity.custom;

/**
 * Entity of the persistence unit of the {@code explicit-custom-store} datasource, whose packages contain this package.
 * It has no annotations. Only {@code META-INF/custom.xml} maps it, which the unit reads because the
 * {@code db-orm-mapping-files-explicit-custom-store} option names it.
 */
public class UnlistedEntity {

    private String id;

    public String getId() {
        return id;
    }

    public void setId(String id) {
        this.id = id;
    }
}
