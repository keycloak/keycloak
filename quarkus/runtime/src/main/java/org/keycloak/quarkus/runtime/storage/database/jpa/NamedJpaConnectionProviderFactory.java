/*
 * Copyright 2021 Red Hat, Inc. and/or its affiliates
 * and other contributors as indicated by the @author tags.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.keycloak.quarkus.runtime.storage.database.jpa;

import java.sql.Connection;
import java.util.function.Supplier;

import jakarta.persistence.EntityManagerFactory;

import org.keycloak.config.DatabaseOptions;
import org.keycloak.connections.jpa.JpaConnectionProvider;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.KeycloakSessionFactory;
import org.keycloak.quarkus.runtime.configuration.Configuration;
import org.keycloak.quarkus.runtime.configuration.mappers.DatabasePropertyMappers;

import io.agroal.api.AgroalDataSource;
import io.quarkus.agroal.DataSource;
import io.quarkus.arc.Arc;
import io.quarkus.datasource.common.runtime.DataSourceUtil;
import org.jboss.logging.Logger;

public final class NamedJpaConnectionProviderFactory extends AbstractJpaConnectionProviderFactory {

    private static final Logger logger = Logger.getLogger(NamedJpaConnectionProviderFactory.class);

    private String unitName;
    private String dataSourceName;
    private boolean dataSourceRequired = true;

    @Override
    public void postInit(KeycloakSessionFactory factory) {
        // Skip an inactive datasource's persistence unit instead of failing to resolve its (deactivated) EntityManagerFactory.
        String dsName = getDsName();
        if (dataSourceRequired && !DataSourceUtil.isDefault(dsName)) { // default DS is always active
            var dsInstance = Arc.requireContainer().select(AgroalDataSource.class, new DataSource.DataSourceLiteral(dsName));
            if (dsInstance.isResolvable() && !dsInstance.getHandle().getBean().isActive()) {
                if (!isExplicitlyDisabled(dsName)) {
                    logger.warnf("Datasource '%s' is not active, so the '%s' persistence unit is skipped."
                            + " If it should be active, configure it using datasource options like 'db-kind-%s'.", dsName, unitName, dsName);
                }
                return;
            }
        }
        super.postInit(factory);
    }

    private static boolean isExplicitlyDisabled(String dsName) {
        return "false".equalsIgnoreCase(Configuration.getConfigValue("quarkus.datasource.\"" + dsName + "\".active").getValue());
    }

    @Override
    public JpaConnectionProvider create(KeycloakSession session) {
        throwIfDatasourceInactive();
        return super.create(session);
    }

    /**
     * The schema of the persistence unit, see {@code db-schema-<datasource>}. Without that option, the schema of the
     * default datasource is returned for compatibility.
     */
    @Override
    public String getSchema() {
        return DatabasePropertyMappers.getDatasourceOptionValue(DatabaseOptions.DB_SCHEMA, getDsName()).orElseGet(super::getSchema);
    }

    /**
     * The persistence unit of an extension uses the flush mode of its configuration, see {@code db-orm-flush-mode-<datasource>}.
     * The Quarkus default is the automatic flush mode as well.
     */
    @Override
    protected boolean isAutoFlushModeRequired() {
        return false;
    }

    @Override
    public Connection getConnection() {
        throwIfDatasourceInactive();
        return super.getConnection();
    }

    @Override
    protected EntityManagerFactory getEntityManagerFactory() {
        return getEntityManagerFactory(unitName).orElseThrow(new Supplier<IllegalStateException>() {
            @Override
            public IllegalStateException get() {
                return new IllegalStateException("Could not resolve named EntityManagerFactory [" + unitName + "]");
            }
        });
    }

    public String getUnitName() {
        return unitName;
    }

    public void setUnitName(String unitName) {
        this.unitName = unitName;
    }

    public void setDataSourceName(String dataSourceName) {
        this.dataSourceName = dataSourceName;
    }

    /**
     * Whether the persistence unit is skipped when its datasource is inactive. A DATABASE multi-tenant persistence unit
     * gets its connections from the datasources of its tenants, so it works without its own datasource being active.
     */
    public boolean isDataSourceRequired() {
        return dataSourceRequired;
    }

    public void setDataSourceRequired(boolean dataSourceRequired) {
        this.dataSourceRequired = dataSourceRequired;
    }

    @Override
    public String getId() {
        return unitName;
    }

    private void throwIfDatasourceInactive() {
        if (entityManagerFactory == null) {
            throw new IllegalStateException("Cannot create connection provider for '" + unitName + "': datasource '" + getDsName() + "' is inactive.");
        }
    }

    private String getDsName() {
        return dataSourceName != null ? dataSourceName : unitName;
    }
}
