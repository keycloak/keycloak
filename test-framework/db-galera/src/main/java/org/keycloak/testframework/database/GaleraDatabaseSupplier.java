package org.keycloak.testframework.database;

public class GaleraDatabaseSupplier extends AbstractDatabaseSupplier {

    @Override
    public String getAlias() {
        return GaleraTestDatabase.NAME;
    }

    @Override
    TestDatabase getTestDatabase() {
        return new GaleraTestDatabase();
    }
}
