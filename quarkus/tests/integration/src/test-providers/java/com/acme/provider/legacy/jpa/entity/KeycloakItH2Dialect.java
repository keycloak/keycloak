package com.acme.provider.legacy.jpa.entity;

import org.hibernate.dialect.H2Dialect;
import org.hibernate.engine.jdbc.dialect.spi.DialectResolutionInfo;

/**
 * A trivial H2 dialect subclass, behaving exactly like {@link H2Dialect}, used only in tests to prove that a dialect
 * set with the {@code db-dialect-<datasource>} option is honored rather than replaced by the dialect that Keycloak
 * derives from the {@code db-kind-<datasource>} option. A dialect of Hibernate ORM or Keycloak could not tell "honored"
 * from "ignored", because the derived dialect may be the same class.
 */
public class KeycloakItH2Dialect extends H2Dialect {

    public KeycloakItH2Dialect() {
        super();
    }

    public KeycloakItH2Dialect(DialectResolutionInfo info) {
        super(info);
    }
}
