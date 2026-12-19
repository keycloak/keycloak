package com.acme.provider.standalone.relative;

/**
 * Entity mapped only by the {@code META-INF/orm.xml} file of its provider JAR, which names it relative to the package
 * that the file declares.
 */
public class RelativeStandaloneEntity {

    private String id;

    public String getId() {
        return id;
    }

    public void setId(String id) {
        this.id = id;
    }
}
