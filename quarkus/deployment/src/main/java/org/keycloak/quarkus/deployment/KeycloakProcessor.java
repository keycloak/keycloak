/*
 * Copyright 2020 Red Hat, Inc. and/or its affiliates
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

package org.keycloak.quarkus.deployment;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Optional;
import java.util.Properties;
import java.util.ServiceLoader;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.logging.Handler;

import jakarta.inject.Singleton;
import jakarta.persistence.Converter;
import jakarta.persistence.Embeddable;
import jakarta.persistence.Entity;
import jakarta.persistence.EntityListeners;
import jakarta.persistence.IdClass;
import jakarta.persistence.MappedSuperclass;

import org.keycloak.Config;
import org.keycloak.authentication.AuthenticatorSpi;
import org.keycloak.authentication.authenticators.browser.DeployedScriptAuthenticatorFactory;
import org.keycloak.authentication.authenticators.browser.WebAuthnMetadataService;
import org.keycloak.authorization.policy.provider.PolicySpi;
import org.keycloak.authorization.policy.provider.js.DeployedScriptPolicyFactory;
import org.keycloak.common.Profile;
import org.keycloak.common.crypto.FipsMode;
import org.keycloak.common.util.MultiSiteUtils;
import org.keycloak.common.util.StreamUtil;
import org.keycloak.config.DatabaseOptions;
import org.keycloak.config.HealthOptions;
import org.keycloak.config.HttpOptions;
import org.keycloak.config.LoggingOptions;
import org.keycloak.config.ManagementOptions;
import org.keycloak.config.MetricsOptions;
import org.keycloak.config.SecurityOptions;
import org.keycloak.config.TracingOptions;
import org.keycloak.config.TransactionOptions;
import org.keycloak.config.database.Database;
import org.keycloak.connections.jpa.JpaConnectionProvider;
import org.keycloak.connections.jpa.JpaConnectionSpi;
import org.keycloak.connections.jpa.updater.liquibase.LiquibaseJpaUpdaterProviderFactory;
import org.keycloak.connections.jpa.updater.liquibase.conn.DefaultLiquibaseConnectionProvider;
import org.keycloak.infinispan.util.InfinispanUtils;
import org.keycloak.policy.DenylistPasswordPolicyProviderFactory;
import org.keycloak.protocol.ProtocolMapperSpi;
import org.keycloak.protocol.oidc.mappers.DeployedScriptOIDCProtocolMapper;
import org.keycloak.protocol.saml.mappers.DeployedScriptSAMLProtocolMapper;
import org.keycloak.provider.EnvironmentDependentProviderFactory;
import org.keycloak.provider.Provider;
import org.keycloak.provider.ProviderFactory;
import org.keycloak.provider.ProviderManager;
import org.keycloak.provider.Spi;
import org.keycloak.quarkus.runtime.Environment;
import org.keycloak.quarkus.runtime.KeycloakRecorder;
import org.keycloak.quarkus.runtime.cli.Picocli;
import org.keycloak.quarkus.runtime.configuration.Configuration;
import org.keycloak.quarkus.runtime.configuration.KeycloakConfigSourceProvider;
import org.keycloak.quarkus.runtime.configuration.MicroProfileConfigProvider;
import org.keycloak.quarkus.runtime.configuration.PersistedConfigSource;
import org.keycloak.quarkus.runtime.configuration.PropertyMappingInterceptor;
import org.keycloak.quarkus.runtime.configuration.mappers.DatabasePropertyMappers;
import org.keycloak.quarkus.runtime.configuration.mappers.PropertyMappers;
import org.keycloak.quarkus.runtime.configuration.mappers.WildcardPropertyMapper;
import org.keycloak.quarkus.runtime.integration.QuarkusKeycloakSessionFactory;
import org.keycloak.quarkus.runtime.integration.resteasy.KeycloakHandlerChainCustomizer;
import org.keycloak.quarkus.runtime.integration.resteasy.KeycloakTracingCustomizer;
import org.keycloak.quarkus.runtime.logging.ClearMappedDiagnosticContextFilter;
import org.keycloak.quarkus.runtime.services.RejectSourceMapFilter;
import org.keycloak.quarkus.runtime.services.health.BootstrapReadyHealthCheck;
import org.keycloak.quarkus.runtime.services.health.KeycloakClusterReadyHealthCheck;
import org.keycloak.quarkus.runtime.services.health.KeycloakReadyHealthCheck;
import org.keycloak.quarkus.runtime.storage.database.jpa.NamedJpaConnectionProviderFactory;
import org.keycloak.quarkus.runtime.themes.FlatClasspathThemeResourceProviderFactory;
import org.keycloak.quarkus.runtime.tls.HybridKeyExchange;
import org.keycloak.representations.provider.ScriptProviderDescriptor;
import org.keycloak.representations.provider.ScriptProviderMetadata;
import org.keycloak.services.DefaultKeycloakSessionFactory;
import org.keycloak.services.ServicesLogger;
import org.keycloak.services.resources.LoadBalancerResource;
import org.keycloak.services.resources.admin.AdminRoot;
import org.keycloak.theme.ClasspathThemeProviderFactory;
import org.keycloak.theme.ClasspathThemeResourceProviderFactory;
import org.keycloak.theme.FolderThemeProviderFactory;
import org.keycloak.theme.JarThemeProviderFactory;
import org.keycloak.theme.ThemeResourceSpi;
import org.keycloak.transaction.JBossJtaTransactionManagerLookup;
import org.keycloak.userprofile.config.UPConfigUtils;
import org.keycloak.util.JsonSerialization;
import org.keycloak.utils.StringUtil;
import org.keycloak.vault.FilesKeystoreVaultProviderFactory;
import org.keycloak.vault.FilesPlainTextVaultProviderFactory;

import io.quarkus.agroal.runtime.DataSourcesJdbcBuildTimeConfig;
import io.quarkus.agroal.runtime.TransactionIntegration;
import io.quarkus.agroal.runtime.health.DataSourceHealthCheck;
import io.quarkus.agroal.spi.JdbcDataSourceBuildItem;
import io.quarkus.agroal.spi.JdbcDriverBuildItem;
import io.quarkus.arc.deployment.AnnotationsTransformerBuildItem;
import io.quarkus.arc.deployment.BuildTimeConditionBuildItem;
import io.quarkus.arc.deployment.SyntheticBeanBuildItem;
import io.quarkus.bootstrap.logging.InitialConfigurator;
import io.quarkus.datasource.runtime.DataSourcesBuildTimeConfig;
import io.quarkus.deployment.IsDevelopment;
import io.quarkus.deployment.annotations.BuildProducer;
import io.quarkus.deployment.annotations.BuildStep;
import io.quarkus.deployment.annotations.Consume;
import io.quarkus.deployment.annotations.ExecutionTime;
import io.quarkus.deployment.annotations.Produce;
import io.quarkus.deployment.annotations.Record;
import io.quarkus.deployment.builditem.CombinedIndexBuildItem;
import io.quarkus.deployment.builditem.FeatureBuildItem;
import io.quarkus.deployment.builditem.GeneratedResourceBuildItem;
import io.quarkus.deployment.builditem.HotDeploymentWatchedFileBuildItem;
import io.quarkus.deployment.builditem.IndexDependencyBuildItem;
import io.quarkus.deployment.builditem.LogHandlerBuildItem;
import io.quarkus.deployment.builditem.StaticInitConfigBuilderBuildItem;
import io.quarkus.hibernate.orm.deployment.HibernateOrmConfig;
import io.quarkus.hibernate.orm.deployment.HibernateOrmConfigPersistenceUnit;
import io.quarkus.hibernate.orm.deployment.JpaModelPersistenceUnitContributionBuildItem;
import io.quarkus.hibernate.orm.deployment.integration.HibernateOrmIntegrationRuntimeConfiguredBuildItem;
import io.quarkus.hibernate.orm.deployment.spi.AdditionalJpaModelBuildItem;
import io.quarkus.hibernate.orm.deployment.xml.QuarkusMappingFileParser;
import io.quarkus.hibernate.orm.runtime.PersistenceUnitUtil;
import io.quarkus.hibernate.orm.runtime.boot.xml.RecordableXmlMapping;
import io.quarkus.hibernate.orm.runtime.migration.MultiTenancyStrategy;
import io.quarkus.narayana.jta.runtime.TransactionManagerBuildTimeConfig;
import io.quarkus.narayana.jta.runtime.TransactionManagerBuildTimeConfig.UnsafeMultipleLastResourcesMode;
import io.quarkus.resteasy.reactive.server.spi.MethodScannerBuildItem;
import io.quarkus.resteasy.reactive.server.spi.PreExceptionMapperHandlerBuildItem;
import io.quarkus.runtime.LaunchMode;
import io.quarkus.runtime.configuration.ConfigurationException;
import io.quarkus.vertx.http.deployment.FilterBuildItem;
import io.quarkus.vertx.http.deployment.HttpRootPathBuildItem;
import io.quarkus.vertx.http.deployment.ManagementInterfaceFilterBuildItem;
import io.quarkus.vertx.http.deployment.NonApplicationRootPathBuildItem;
import io.quarkus.vertx.http.deployment.RouteBuildItem;
import io.quarkus.vertx.http.deployment.VertxWebRouterBuildItem;
import io.quarkus.vertx.http.runtime.security.SecurityHandlerPriorities;
import org.eclipse.microprofile.config.spi.ConfigSource;
import org.eclipse.microprofile.health.Readiness;
import org.hibernate.boot.archive.internal.ArchiveHelper;
import org.hibernate.boot.jaxb.mapping.spi.JaxbEmbeddable;
import org.hibernate.boot.jaxb.mapping.spi.JaxbEntity;
import org.hibernate.boot.jaxb.mapping.spi.JaxbEntityMappingsImpl;
import org.hibernate.boot.jaxb.mapping.spi.JaxbMappedSuperclass;
import org.infinispan.protostream.SerializationContextInitializer;
import org.jboss.jandex.AnnotationInstance;
import org.jboss.jandex.AnnotationTarget;
import org.jboss.jandex.AnnotationTransformation;
import org.jboss.jandex.AnnotationValue;
import org.jboss.jandex.ClassInfo;
import org.jboss.jandex.DotName;
import org.jboss.jandex.IndexView;
import org.jboss.jandex.MethodInfo;
import org.jboss.jandex.Type;
import org.jboss.logging.Logger;
import org.jboss.resteasy.reactive.server.model.HandlerChainCustomizer;
import org.jboss.resteasy.reactive.server.processor.scanning.MethodScanner;

import static org.keycloak.config.DatabaseOptions.DB;
import static org.keycloak.quarkus.runtime.Environment.getCurrentOrCreateFeatureProfile;
import static org.keycloak.quarkus.runtime.Providers.getProviderManager;
import static org.keycloak.quarkus.runtime.configuration.Configuration.getOptionalValue;
import static org.keycloak.quarkus.runtime.configuration.MicroProfileConfigProvider.NS_KEYCLOAK_PREFIX;
import static org.keycloak.quarkus.runtime.logging.KeycloakLogFilter.collectAllDefaultUnsupportedHibernateProperties;
import static org.keycloak.quarkus.runtime.logging.KeycloakLogFilter.collectNamedUnitUnsupportedHibernateProperties;
import static org.keycloak.representations.provider.ScriptProviderDescriptor.AUTHENTICATORS;
import static org.keycloak.representations.provider.ScriptProviderDescriptor.MAPPERS;
import static org.keycloak.representations.provider.ScriptProviderDescriptor.POLICIES;
import static org.keycloak.representations.provider.ScriptProviderDescriptor.SAML_MAPPERS;
import static org.keycloak.theme.ClasspathThemeProviderFactory.KEYCLOAK_THEMES_JSON;

class KeycloakProcessor {

    private static final Logger logger = Logger.getLogger(KeycloakProcessor.class);

    // Quarkus names the default (unnamed) persistence unit "<default>". The HibernateOrmIntegration*ConfiguredBuildItem
    // listeners for the default PU MUST target this exact name, NOT "keycloak-default",
    // which is only used by the legacy (test-only) DefaultJpaConnectionProviderFactory.
    private static final String QUARKUS_DEFAULT_PERSISTENCE_UNIT = PersistenceUnitUtil.DEFAULT_PERSISTENCE_UNIT_NAME;

    private static final DotName JPA_ENTITY = DotName.createSimple(Entity.class);
    private static final DotName JPA_MAPPED_SUPERCLASS = DotName.createSimple(MappedSuperclass.class);
    // annotations of the classes the Hibernate ORM extension collects as JPA model classes
    private static final List<DotName> JPA_MODEL_CLASS_ANNOTATIONS = List.of(JPA_ENTITY, JPA_MAPPED_SUPERCLASS,
            DotName.createSimple(Embeddable.class), DotName.createSimple(Converter.class));
    // annotations whose class value(s) the Hibernate ORM extension collects as JPA model classes
    private static final List<DotName> JPA_MODEL_CLASS_REFERENCE_ANNOTATIONS = List.of(
            DotName.createSimple(IdClass.class), DotName.createSimple(EntityListeners.class));
    // class hierarchy members the Hibernate ORM extension does not collect as JPA model classes
    private static final List<String> IGNORED_MODEL_HIERARCHY_PREFIXES = List.of("java.", "jakarta.persistence.", "org.hibernate.engine.spi.");

    private static final String ORM_XML = "META-INF/orm.xml";

    private static final String JAR_FILE_SEPARATOR = "!/";
    private static final Map<String, Function<ScriptProviderMetadata, ProviderFactory>> DEPLOYEABLE_SCRIPT_PROVIDERS = new HashMap<>();
    private static final String KEYCLOAK_SCRIPTS_JSON_PATH = "META-INF/keycloak-scripts.json";

    private static final List<Class<? extends ProviderFactory>> IGNORED_PROVIDER_FACTORY = List.of(
            JBossJtaTransactionManagerLookup.class,
            DefaultLiquibaseConnectionProvider.class,
            FolderThemeProviderFactory.class,
            LiquibaseJpaUpdaterProviderFactory.class,
            FilesKeystoreVaultProviderFactory.class,
            FilesPlainTextVaultProviderFactory.class,
            DenylistPasswordPolicyProviderFactory.class,
            ClasspathThemeResourceProviderFactory.class,
            JarThemeProviderFactory.class);

    static {
        DEPLOYEABLE_SCRIPT_PROVIDERS.put(AUTHENTICATORS, KeycloakProcessor::registerScriptAuthenticator);
        DEPLOYEABLE_SCRIPT_PROVIDERS.put(POLICIES, KeycloakProcessor::registerScriptPolicy);
        DEPLOYEABLE_SCRIPT_PROVIDERS.put(MAPPERS, KeycloakProcessor::registerScriptMapper);
        DEPLOYEABLE_SCRIPT_PROVIDERS.put(SAML_MAPPERS, KeycloakProcessor::registerSAMLScriptMapper);
    }

    private static ProviderFactory registerScriptAuthenticator(ScriptProviderMetadata metadata) {
        return new DeployedScriptAuthenticatorFactory(metadata);
    }

    private static ProviderFactory registerScriptPolicy(ScriptProviderMetadata metadata) {
        return new DeployedScriptPolicyFactory(metadata);
    }

    private static ProviderFactory registerScriptMapper(ScriptProviderMetadata metadata) {
        return new DeployedScriptOIDCProtocolMapper(metadata);
    }

    private static ProviderFactory registerSAMLScriptMapper(ScriptProviderMetadata metadata) {
        return new DeployedScriptSAMLProtocolMapper(metadata);
    }

    @BuildStep
    FeatureBuildItem getFeature() {
        return new FeatureBuildItem("keycloak");
    }

    /**
     * Initialize configuration in runtime during the runtime initialization.
     */
    @Record(ExecutionTime.STATIC_INIT)
    @BuildStep
    @Produce(ConfigBuildItem.class)
    void initConfig(KeycloakRecorder recorder) {
        Config.init(new MicroProfileConfigProvider());
        recorder.initConfig();
    }

    @Record(ExecutionTime.STATIC_INIT)
    @BuildStep
    @Consume(ConfigBuildItem.class)
    void createHttpAccessLogDirectory(KeycloakRecorder recorder) {
        recorder.createHttpAccessLogDirectory();
    }

    @Record(ExecutionTime.STATIC_INIT)
    @BuildStep
    @Consume(ConfigBuildItem.class)
    @Produce(ProfileBuildItem.class)
    void configureProfile(KeycloakRecorder recorder) {
        Profile profile = getCurrentOrCreateFeatureProfile();
        Profile.getInstance().logUnsupportedFeatures();
        // record the features so that they are not calculated again at runtime
        recorder.configureProfile(profile.getName(), profile.getFeatures(), profile.getEnablements());
    }

    @Record(ExecutionTime.STATIC_INIT)
    @BuildStep
    @Consume(ConfigBuildItem.class)
    void configureRedirectForRootPath(BuildProducer<RouteBuildItem> routes,
                                      HttpRootPathBuildItem httpRootPathBuildItem,
                                      KeycloakRecorder recorder) {
        Configuration.getOptionalKcValue(HttpOptions.HTTP_RELATIVE_PATH)
                .filter(StringUtil::isNotBlank)
                .filter(f -> !f.equals("/"))
                .ifPresent(relativePath ->
                        routes.produce(httpRootPathBuildItem.routeBuilder()
                                .route("/")
                                .handler(recorder.getRedirectHandler(relativePath))
                                .build())
                );
    }

    @Record(ExecutionTime.RUNTIME_INIT)
    @BuildStep
    @Consume(ConfigBuildItem.class)
    void filterAllRequests(VertxWebRouterBuildItem vertxWebRouterBuildItem, KeycloakRecorder recorder) {
        recorder.rejectNonNormalizedPathFilter(vertxWebRouterBuildItem.getHttpRouter());

        recorder.misdirectedRequestFilter(vertxWebRouterBuildItem.getHttpRouter());
    }

    @Record(ExecutionTime.RUNTIME_INIT)
    @BuildStep(onlyIf = IsManagementEnabled.class)
    @Consume(ConfigBuildItem.class)
    void filterAllManagementRequests(VertxWebRouterBuildItem vertxWebRouterBuildItem, BuildProducer<ManagementInterfaceFilterBuildItem> filters, KeycloakRecorder recorder) {
        recorder.rejectNonNormalizedPathFilter(vertxWebRouterBuildItem.getManagementRouter());
    }

    @BuildStep(onlyIfNot = IsKeycloakDevMode.class)
    void filterSourceMapRequests(BuildProducer<FilterBuildItem> filters) {
        filters.produce(new FilterBuildItem(new RejectSourceMapFilter(), SecurityHandlerPriorities.CORS + 1));
    }

    @Record(ExecutionTime.STATIC_INIT)
    @BuildStep(onlyIf = IsManagementEnabled.class)
    @Consume(ConfigBuildItem.class)
    void configureManagementInterface(BuildProducer<RouteBuildItem> routes,
                                      NonApplicationRootPathBuildItem nonApplicationRootPathBuildItem,
                                      KeycloakRecorder recorder) {
        final var relativePath = Configuration.getOptionalKcValue(ManagementOptions.HTTP_MANAGEMENT_RELATIVE_PATH).orElse("/");

        if (StringUtil.isNotBlank(relativePath) && !relativePath.equals("/")) {
            // redirect from / to the relativePath
            routes.produce(nonApplicationRootPathBuildItem.routeBuilder()
                    .management()
                    .route("/")
                    .handler(recorder.getRedirectHandler(relativePath))
                    .build());
        }

        routes.produce(nonApplicationRootPathBuildItem.routeBuilder()
                .management()
                .route(relativePath)
                .handler(recorder.getManagementHandler())
                .build());
    }

    /**
     * Check whether JDBC driver is present for the specified DB
     *
     * @param ignore used for changing build items execution order with regards to AgroalProcessor
     */
    @BuildStep
    @Produce(CheckJdbcBuildStep.class)
    void checkJdbcDriver(BuildProducer<JdbcDriverBuildItem> ignore) {
        final Optional<String> dbDriver = Configuration.getOptionalValue("quarkus.datasource.jdbc.driver");

        if (dbDriver.isPresent()) {
            try {
                // We do not want to initialize the JDBC driver class
                Class.forName(dbDriver.get(), false, Thread.currentThread().getContextClassLoader());
            } catch (ClassNotFoundException e) {
                throwConfigError(String.format("Unable to find the JDBC driver (%s). You need to install it.", dbDriver.get()));
            }
        }
    }

    // Inspired by AgroalProcessor
    @BuildStep
    @Produce(CheckMultipleDatasourcesBuildStep.class)
    void checkMultipleDatasourcesUseXA(TransactionManagerBuildTimeConfig transactionManagerConfig, DataSourcesBuildTimeConfig dataSourcesConfig, DataSourcesJdbcBuildTimeConfig jdbcConfig) {
        Set<String> datasources = dataSourcesConfig.dataSources().keySet();
        if (datasources.size() > 1) {
            logger.infof("Multiple datasources are specified: %s", String.join(", ", datasources));
        }

        if (transactionManagerConfig.unsafeMultipleLastResources()
                .orElse(UnsafeMultipleLastResourcesMode.DEFAULT) != UnsafeMultipleLastResourcesMode.FAIL) {
            return;
        }

        List<String> nonXADatasources = datasources.stream()
                .filter(ds -> !Configuration.isKcPropertyTrue(TransactionOptions.getNamedTxXADatasource(ds)))
                .filter(ds -> {
                    var jdbc = jdbcConfig.dataSources().get(ds).jdbc();
                    return jdbc.enabled() && jdbc.transactions() != TransactionIntegration.XA;
                })
                .toList();

        if (nonXADatasources.size() > 1) {
            throwConfigError("Multiple datasources are configured but more than 1 (%s) is using non-XA transactions. ".formatted(String.join(", ", nonXADatasources)) +
                    "All the datasources except one must must be XA to be able to use Last Resource Commit Optimization (LRCO). " +
                    "Please update your configuration by setting --transaction-xa-enabled=true " +
                    "and/or --transaction-xa-enabled-<your-datasource-name>=true.");
        }
    }

    private void throwConfigError(String msg) {
        // Ignore queued TRACE and DEBUG messages for not initialized log handlers
        InitialConfigurator.DELAYED_HANDLER.setBuildTimeHandlers(new Handler[]{});
        throw new ConfigurationException(msg);
    }

    @BuildStep
    @Consume(ProfileBuildItem.class)
    @Consume(CheckJdbcBuildStep.class)
    @Consume(CheckMultipleDatasourcesBuildStep.class)
    @Produce(ValidatePersistenceUnitsBuildItem.class)
    void checkPersistenceUnits(HibernateOrmConfig hibernateOrmConfig) {
        if (Database.Vendor.TIDB.isOfKind(Configuration.getConfigValue(DB).getValue())) {
            if (!Profile.isFeatureEnabled(Profile.Feature.DB_TIDB)){
                throw new RuntimeException("The feature TiDB is not enabled");
            }
        }

        validateConfiguredPersistenceUnits(hibernateOrmConfig, DatabasePropertyMappers::isPersistenceUnitConfigured).ifPresent(this::throwConfigError);

        List<String> notSetPersistenceUnitsDBKinds = getConfiguredPersistenceUnits(hibernateOrmConfig, DatabasePropertyMappers::isPersistenceUnitConfigured)
                .keySet().stream()
                .filter(this::missingDbKind)
                .map(datasourceName -> PropertyMappers.getWildcardPropertyMapper(DatabaseOptions.DB_KIND).orElseThrow().getFrom(datasourceName)).toList();

        if (!notSetPersistenceUnitsDBKinds.isEmpty()) {
            throwConfigError("Detected additional named datasources without a DB kind set, please specify: %s".formatted(String.join(",", notSetPersistenceUnitsDBKinds)));
        }
    }

    /**
     * The named persistence units that {@code db-jpa-packages-<datasource>} defines, sorted by name. Keycloak validates
     * and registers these persistence units only. A persistence unit defined with Quarkus properties alone is left to
     * Quarkus, as persistence units outside persistence.xml files were before.
     *
     * @param isConfigured whether {@code db-jpa-packages-<datasource>} defines the persistence unit of the given name,
     *        see {@link DatabasePropertyMappers#isPersistenceUnitConfigured}
     */
    static Map<String, HibernateOrmConfigPersistenceUnit> getConfiguredPersistenceUnits(HibernateOrmConfig hibernateOrmConfig,
            Predicate<String> isConfigured) {
        Map<String, HibernateOrmConfigPersistenceUnit> units = new TreeMap<>();
        hibernateOrmConfig.namedPersistenceUnits().forEach((name, unit) -> {
            if (isConfigured.test(name)) {
                units.put(name, unit);
            }
        });
        return units;
    }

    /**
     * A persistence unit that {@code db-jpa-packages-<datasource>} defines has the name of its datasource, so the
     * Keycloak database options of the datasource, such as {@code db-dialect-<datasource>}, configure it. Its packages
     * must not overlap with the packages of the default persistence unit. Quarkus assigns an entity to every persistence
     * unit whose packages contain it, and the entities of Keycloak belong to the default persistence unit only. For the
     * same reason it cannot use the {@code META-INF/orm.xml} mapping files, which Keycloak adds to the default
     * persistence unit.
     *
     * @param isConfigured see {@link #getConfiguredPersistenceUnits}
     */
    static Optional<String> validateConfiguredPersistenceUnits(HibernateOrmConfig hibernateOrmConfig, Predicate<String> isConfigured) {
        Set<String> defaultUnitPackages = getPackages(hibernateOrmConfig.defaultPersistenceUnit());
        for (Map.Entry<String, HibernateOrmConfigPersistenceUnit> unit : getConfiguredPersistenceUnits(hibernateOrmConfig, isConfigured).entrySet()) {
            String unitName = unit.getKey();
            String option = PropertyMappers.getWildcardPropertyMapper(DatabaseOptions.DB_JPA_PACKAGES).orElseThrow().getFrom(unitName);
            String datasource = unit.getValue().datasource().orElse(null);
            if (!unitName.equals(datasource)) {
                return Optional.of(("The persistence unit '%s' must use the datasource '%s' of the same name, but %s. "
                        + "Define the persistence unit of a datasource with the '%s' option.")
                        .formatted(unitName, unitName, datasource == null ? "no datasource is set" : "it uses the datasource '%s'".formatted(datasource), option));
            }
            if (unit.getValue().mappingFiles().orElse(Set.of()).contains(ORM_XML)) {
                return Optional.of(("The persistence unit '%s' cannot use the mapping file %s, which maps entities of the default persistence unit. "
                        + "Give the mapping file of the persistence unit another name, and set it with the '%s' option.")
                        .formatted(unitName, ORM_XML, getMappingFilesOption(unitName)));
            }
            for (String pkg : getPackages(unit.getValue())) {
                for (String defaultUnitPackage : defaultUnitPackages) {
                    if (isSameOrSubPackage(pkg, defaultUnitPackage) || isSameOrSubPackage(defaultUnitPackage, pkg)) {
                        return Optional.of(("The package '%s' of the persistence unit '%s' overlaps with the package '%s' of the default persistence unit, "
                                + "whose entities belong to the default persistence unit only. Set the '%s' option to the packages of the entities of your extension.")
                                .formatted(pkg, unitName, defaultUnitPackage, option));
                    }
                }
            }
        }
        return Optional.empty();
    }

    /**
     * Quarkus assigns a class that a {@code META-INF/orm.xml} file maps to the default persistence unit, and to every
     * persistence unit whose packages contain the class. Only the default persistence unit uses the mapping.
     *
     * @param mappingFile the location of the {@code META-INF/orm.xml} file
     * @param classNames the classes that the file maps
     * @param configuredUnits see {@link #getConfiguredPersistenceUnits}
     */
    static Optional<String> checkDefaultUnitMappingFile(URL mappingFile, List<String> classNames,
            Map<String, HibernateOrmConfigPersistenceUnit> configuredUnits) {
        for (String className : classNames) {
            for (Map.Entry<String, HibernateOrmConfigPersistenceUnit> unit : configuredUnits.entrySet()) {
                for (String pkg : getPackages(unit.getValue())) {
                    if (className.startsWith(pkg + ".")) {
                        return Optional.of(("The mapping file %s maps the class '%s' of the persistence unit '%s'. "
                                + "A %s file maps entities of the default persistence unit. "
                                + "Give the mapping file of the persistence unit another name, and set it with the '%s' option.")
                                .formatted(mappingFile, className, unit.getKey(), ORM_XML, getMappingFilesOption(unit.getKey())));
                    }
                }
            }
        }
        return Optional.empty();
    }

    private static String getMappingFilesOption(String unitName) {
        return NS_KEYCLOAK_PREFIX + DatabaseOptions.DB_ORM_PREFIX + "mapping-files-" + unitName;
    }

    private static Set<String> getPackages(HibernateOrmConfigPersistenceUnit unit) {
        Set<String> packages = new TreeSet<>();
        if (unit != null) {
            for (String pkg : unit.packages().orElse(Set.of())) {
                // Quarkus accepts a trailing package delimiter
                packages.add(pkg.endsWith(".") ? pkg.substring(0, pkg.length() - 1) : pkg);
            }
        }
        return packages;
    }

    private static boolean isSameOrSubPackage(String pkg, String parent) {
        return pkg.equals(parent) || pkg.startsWith(parent + ".");
    }

    /**
     * The multi-tenancy strategy of a persistence unit defined through configuration, see
     * {@code quarkus.hibernate-orm."<unit>".multitenant}, which the {@code db-orm-multitenant-<datasource>} option sets.
     */
    static MultiTenancyStrategy getMultiTenancyStrategy(HibernateOrmConfigPersistenceUnit unit) {
        // like HibernateOrmProcessor#getMultiTenancyStrategy, which fails the build for a value that is not a strategy
        return unit.multitenant().map(strategy -> {
            try {
                return MultiTenancyStrategy.valueOf(strategy.toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException e) {
                return MultiTenancyStrategy.NONE;
            }
        }).orElse(MultiTenancyStrategy.NONE);
    }

    /**
     * Try to find if DB kind is specified for the descriptor name.
     * <p>
     * Check it in order:
     * <ol>
     * <li> {@code db-kind-<descriptorName}
     * <li> {@code quarkus.datasource."<descriptorName>".db-kind}
     * <li> {@code quarkus.datasource.<descriptorName>.db-kind}
     * </ol>
     */
    private boolean missingDbKind(String datasourceName) {
        PropertyMappingInterceptor.disable();
        try {
            var from = DatabasePropertyMappers.getDatasourceOptionValue(DB, datasourceName);

            if (from.isPresent()) {
                return false; // user has directly specified
            }

            WildcardPropertyMapper<?> mapper = PropertyMappers.getWildcardPropertyMapper(DatabaseOptions.DB_KIND).orElseThrow();

            // quarkus properties
            boolean missing = Configuration.getOptionalValue(mapper.getTo(datasourceName))
                    .or(() -> Configuration.getOptionalValue(mapper.getTo(datasourceName).replaceAll("\"", "")))
                    .isEmpty();

            if (!missing) {
                logger.warnf(
                        "You have set DB kind for '%s' datasource via a Quarkus property. This approach is deprecated and you should use the Keycloak 'db-kind-%s' property.",
                        datasourceName, datasourceName);
            }
            return missing;
        } finally {
            PropertyMappingInterceptor.enable();
        }
    }

    private static String qualifyClassName(String packagePrefix, String name) {
        if (name == null) {
            return null;
        }
        return name.indexOf('.') < 0 ? packagePrefix + name : name;
    }

    /**
     * The {@code META-INF/orm.xml} file of a provider maps entities of the default persistence unit. Quarkus does not
     * look for the file itself, see {@code quarkus.hibernate-orm.mapping-files=no-file}, because it would accept one
     * such file in the class path only.
     */
    @BuildStep
    void contributeStandaloneMappingFilesToDefaultPU(HibernateOrmConfig hibernateOrmConfig,
                                                     BuildProducer<JpaModelPersistenceUnitContributionBuildItem> xmlProducer,
                                                     BuildProducer<AdditionalJpaModelBuildItem> modelProducer) {
        Optional<String> error = Optional.empty();
        try {
            List<URL> ormXmlUrls = Collections.list(Thread.currentThread().getContextClassLoader().getResources(ORM_XML));
            try (QuarkusMappingFileParser mappingParser = QuarkusMappingFileParser.create()) {
                for (URL ormUrl : ormXmlUrls) {
                    URL jarUrl = ArchiveHelper.getJarURLFromURLEntry(ormUrl, ORM_XML);
                    if (jarUrl != null) {
                        logger.debugf("Found standalone orm.xml at %s. Contributing to default persistence unit.", ormUrl);
                        xmlProducer.produce(new JpaModelPersistenceUnitContributionBuildItem(
                                QUARKUS_DEFAULT_PERSISTENCE_UNIT, jarUrl, Collections.emptySet(), Set.of(ORM_XML)));

                        if (hasDefaultPersistenceUnitPackages(hibernateOrmConfig)) {
                            // Quarkus assigns the classes of a mapping file by package like the annotated ones
                            List<String> classNames = getXmlMappedModels(mappingParser, jarUrl, ormUrl);
                            classNames.forEach(className -> modelProducer.produce(
                                    new AdditionalJpaModelBuildItem(className, Set.of(QUARKUS_DEFAULT_PERSISTENCE_UNIT))));
                            if (error.isEmpty()) {
                                error = checkDefaultUnitMappingFile(ormUrl, classNames,
                                        getConfiguredPersistenceUnits(hibernateOrmConfig, DatabasePropertyMappers::isPersistenceUnitConfigured));
                            }
                        }
                    }
                }
            }
        } catch (Exception e) {
            logger.warn("Failed to scan for standalone orm.xml files", e);
        }
        error.ifPresent(this::throwConfigError);
    }

    private static List<String> getXmlMappedModels(QuarkusMappingFileParser mappingParser, URL jarUrl, URL ormUrl) {
        List<String> classNames = new ArrayList<>();
        try {
            Optional<RecordableXmlMapping> mappingOptional = mappingParser.parse(QUARKUS_DEFAULT_PERSISTENCE_UNIT, jarUrl, ORM_XML);
            if (mappingOptional.isPresent() && mappingOptional.get().getOrmXmlRoot() != null) {
                JaxbEntityMappingsImpl ormRoot = mappingOptional.get().getOrmXmlRoot();
                String packagePrefix = ormRoot.getPackage() == null ? "" : ormRoot.getPackage() + ".";
                if (ormRoot.getEntities() != null) {
                    for (JaxbEntity entity : ormRoot.getEntities()) {
                        String className = qualifyClassName(packagePrefix, entity.getClazz());
                        if (className != null) {
                            classNames.add(className);
                        }
                    }
                }
                if (ormRoot.getMappedSuperclasses() != null) {
                    for (JaxbMappedSuperclass mappedSuperclass : ormRoot.getMappedSuperclasses()) {
                        String className = qualifyClassName(packagePrefix, mappedSuperclass.getClazz());
                        if (className != null) {
                            classNames.add(className);
                        }
                    }
                }
                if (ormRoot.getEmbeddables() != null) {
                    for (JaxbEmbeddable embeddable : ormRoot.getEmbeddables()) {
                        String className = qualifyClassName(packagePrefix, embeddable.getClazz());
                        if (className != null) {
                            classNames.add(className);
                        }
                    }
                }
            }
        } catch (Exception e) {
            logger.warnf(e, "Failed to parse classes from standalone orm.xml at %s", ormUrl);
        }
        return classNames;
    }

    /**
     * Assign the JPA model classes that Quarkus cannot assign to a persistence unit itself, once the default unit declares
     * its packages because a datasource defines a persistence unit (see {@code db-jpa-packages-<datasource>}).
     * <ul>
     * <li>Model classes (entities, mapped superclasses, embeddables, converters, id classes, entity listeners) that no
     * persistence unit claims, i.e. that are not within the packages of a configured unit, belong to the default unit.
     * This keeps the entities of providers in the default unit now that it declares its packages.</li>
     * <li>Superclasses and interfaces of a model class that are not in the index Quarkus assigns with, for example
     * {@code org.keycloak.models} interfaces implemented by entities, belong to the units of the model class. Quarkus
     * discovers them as model classes through the computing index, but its assignment stops at the first class it cannot
     * resolve, and it would warn that no suitable persistence unit exists for them.</li>
     * </ul>
     * Without packages for the default unit, Quarkus assigns every model class to the default unit itself.
     */
    @BuildStep
    void assignUnclaimedModelClasses(CombinedIndexBuildItem indexBuildItem, HibernateOrmConfig hibernateOrmConfig,
            BuildProducer<AdditionalJpaModelBuildItem> producer) {
        if (!hasDefaultPersistenceUnitPackages(hibernateOrmConfig)) {
            return;
        }

        Map<String, Set<String>> packageRules = new HashMap<>();
        for (Map.Entry<String, HibernateOrmConfigPersistenceUnit> unit : hibernateOrmConfig.persistenceUnits().entrySet()) {
            for (String pkg : unit.getValue().packages().orElse(Set.of())) {
                packageRules.computeIfAbsent(pkg, p -> new HashSet<>()).add(unit.getKey());
            }
        }

        Map<String, Set<String>> assignments = new JpaModelAssignment(indexBuildItem.getIndex(), indexBuildItem.getComputingIndex(),
                packageRules).compute();

        logger.tracef("Assigning JPA model classes to persistence units: %s", assignments);
        assignments.forEach((className, units) -> producer.produce(new AdditionalJpaModelBuildItem(className, units)));
    }

    private static boolean hasDefaultPersistenceUnitPackages(HibernateOrmConfig hibernateOrmConfig) {
        return hibernateOrmConfig.defaultPersistenceUnit().packages().filter(packages -> !packages.isEmpty()).isPresent();
    }

    /**
     * Mirrors how the Hibernate ORM extension assigns model classes to persistence units (see its
     * {@code buildJpaModelPerPersistenceUnit} method) to compute the assignments it cannot make.
     */
    static final class JpaModelAssignment {

        private final IndexView index;
        private final IndexView computingIndex;
        private final Map<String, Set<String>> packageRules;
        private final Map<String, Set<String>> assignments = new TreeMap<>();

        /**
         * @param packageRules the persistence units configured for each package
         */
        JpaModelAssignment(IndexView index, IndexView computingIndex, Map<String, Set<String>> packageRules) {
            this.index = index;
            this.computingIndex = computingIndex;
            this.packageRules = new HashMap<>();
            // same package matching as the Hibernate ORM extension. A package matches as a prefix of the class name, package
            // delimiter included, and the units of a package configured with and without the delimiter are merged.
            packageRules.forEach((pkg, units) -> this.packageRules.computeIfAbsent(pkg.endsWith(".") ? pkg : pkg + ".", p -> new HashSet<>()).addAll(units));
        }

        /**
         * @return the persistence units to assign to each model class the Hibernate ORM extension leaves unassigned
         */
        Map<String, Set<String>> compute() {
            for (DotName annotation : JPA_MODEL_CLASS_ANNOTATIONS) {
                for (AnnotationInstance instance : index.getAnnotations(annotation)) {
                    if (instance.target().kind() == AnnotationTarget.Kind.CLASS) {
                        assignModelClass(instance.target().asClass());
                    }
                }
            }
            for (DotName annotation : JPA_MODEL_CLASS_REFERENCE_ANNOTATIONS) {
                for (AnnotationInstance instance : index.getAnnotations(annotation)) {
                    AnnotationValue value = instance.value();
                    if (value == null) {
                        continue;
                    }
                    Type[] types = value.kind() == AnnotationValue.Kind.ARRAY ? value.asClassArray() : new Type[] { value.asClass() };
                    for (Type type : types) {
                        ClassInfo referenced = computingIndex.getClassByName(type.name());
                        if (referenced != null) {
                            assignModelClass(referenced);
                        }
                    }
                }
            }
            return assignments;
        }

        private void assignModelClass(ClassInfo modelClass) {
            String className = modelClass.name().toString();
            Set<String> units = new TreeSet<>();
            packageRules.forEach((pkg, unitNames) -> {
                if (className.startsWith(pkg)) {
                    units.addAll(unitNames);
                }
            });
            boolean claimed = !units.isEmpty();
            if (!claimed) {
                units.add(QUARKUS_DEFAULT_PERSISTENCE_UNIT);
                assign(className, units);
            }
            // Quarkus assigns the superclasses and interfaces of the entities and mapped superclasses it claims, as far
            // as it can resolve them in the index
            boolean assignedByQuarkus = claimed && (modelClass.hasDeclaredAnnotation(JPA_ENTITY) || modelClass.hasDeclaredAnnotation(JPA_MAPPED_SUPERCLASS));
            assignHierarchy(modelClass, units, assignedByQuarkus);
        }

        private void assignHierarchy(ClassInfo classInfo, Set<String> units, boolean assignedByQuarkus) {
            List<DotName> members = new ArrayList<>(classInfo.interfaceNames());
            if (classInfo.superName() != null) {
                members.add(classInfo.superName());
            }
            for (DotName memberName : members) {
                String name = memberName.toString();
                if (IGNORED_MODEL_HIERARCHY_PREFIXES.stream().anyMatch(name::startsWith)) {
                    continue;
                }
                ClassInfo member = computingIndex.getClassByName(memberName);
                if (member == null) {
                    continue; // the Hibernate ORM extension fails the build for model classes it cannot load
                }
                boolean memberAssignedByQuarkus = assignedByQuarkus && index.getClassByName(memberName) != null;
                if (!memberAssignedByQuarkus) {
                    assign(name, units);
                }
                assignHierarchy(member, units, memberAssignedByQuarkus);
            }
        }

        private void assign(String className, Set<String> units) {
            assignments.computeIfAbsent(className, c -> new TreeSet<>()).addAll(units);
        }
    }

    @Produce(LogHandlerBuildItem.class)
    @Record(ExecutionTime.STATIC_INIT)
    @BuildStep
    void prepareKeycloakLogFilter(KeycloakRecorder recorder) {
        recorder.setHibernateUnsupportedProperties(collectAllDefaultUnsupportedHibernateProperties(), collectNamedUnitUnsupportedHibernateProperties());
    }

    /**
     * Runtime-init configuration. The default unit's schema is applied at runtime (it can change without a rebuild).
     */
    @BuildStep
    @Consume(ValidatePersistenceUnitsBuildItem.class)
    @Record(ExecutionTime.RUNTIME_INIT)
    void configureRuntimePersistenceUnitProperties(BuildProducer<HibernateOrmIntegrationRuntimeConfiguredBuildItem> runtimeConfigured,
            KeycloakRecorder recorder) {
        runtimeConfigured.produce(new HibernateOrmIntegrationRuntimeConfiguredBuildItem("keycloak", QUARKUS_DEFAULT_PERSISTENCE_UNIT)
                .setInitListener(recorder.createDefaultUnitListener()));
    }

    /**
     * <p>Load the built-in provider factories during build time so we don't spend time looking up them at runtime. By loading
     * providers at this stage we are also able to perform a more dynamic configuration based on the default providers.
     *
     * <p>User-defined providers are going to be loaded at startup</p>
     *
     * @param recorder
     */
    @Record(ExecutionTime.STATIC_INIT)
    @BuildStep
    @Consume(ConfigBuildItem.class)
    @Consume(CryptoProviderInitBuildItem.class)
    @Produce(KeycloakSessionFactoryPreInitBuildItem.class)
    SyntheticBeanBuildItem configureKeycloakSessionFactory(KeycloakRecorder recorder, HibernateOrmConfig hibernateOrmConfig) {
        Map<Spi, Map<Class<? extends Provider>, Map<String, Class<? extends ProviderFactory>>>> factories = new HashMap<>();
        Map<Class<? extends Provider>, String> defaultProviders = new HashMap<>();
        Map<String, ProviderFactory> preConfiguredProviders = new HashMap<>();

        Map<Spi, Map<Class<? extends Provider>, Map<String, ProviderFactory>>> loadedFactories = loadFactories(preConfiguredProviders);
        // the ids of the providers of all SPIs, which a persistence unit must not be named after, see checkPersistenceUnitName
        Set<String> providerIds = new HashSet<>(preConfiguredProviders.keySet());
        loadedFactories.values().forEach(byProvider -> byProvider.values().forEach(byId -> providerIds.addAll(byId.keySet())));
        // registered later by configureThemeResourceProviders
        providerIds.add(FlatClasspathThemeResourceProviderFactory.ID);

        for (Entry<Spi, Map<Class<? extends Provider>, Map<String, ProviderFactory>>> entry : loadedFactories.entrySet()) {
            Spi spi = entry.getKey();

            checkProviders(spi, entry.getValue(), defaultProviders);

            for (Entry<Class<? extends Provider>, Map<String, ProviderFactory>> value : entry.getValue().entrySet()) {
                for (ProviderFactory factory : value.getValue().values()) {
                    factories.computeIfAbsent(spi,
                            key -> new HashMap<>())
                            .computeIfAbsent(spi.getProviderClass(), aClass -> new HashMap<>()).put(factory.getId(),factory.getClass());
                }
            }

            if (spi instanceof JpaConnectionSpi) {
                configureUserDefinedPersistenceUnits(hibernateOrmConfig, providerIds, factories, preConfiguredProviders, spi);
            }

            if (spi instanceof ThemeResourceSpi) {
                configureThemeResourceProviders(factories, spi);
            }
        }

        recorder.setDefaultUserProfileConfiguration(UPConfigUtils.parseSystemDefaultConfig());

        return SyntheticBeanBuildItem.configure(QuarkusKeycloakSessionFactory.class).scope(Singleton.class)
                .unremovable()
                .runtimeValue(recorder.createSessionFactory(factories, defaultProviders, preConfiguredProviders,
                        loadThemesFromClassPath())).done();
    }

    private List<ClasspathThemeProviderFactory.ThemesRepresentation> loadThemesFromClassPath() {
        try {
            List<ClasspathThemeProviderFactory.ThemesRepresentation> themes = new ArrayList<>();
            Enumeration<URL> resources = Thread.currentThread().getContextClassLoader().getResources(KEYCLOAK_THEMES_JSON);

            while (resources.hasMoreElements()) {
                themes.add(JsonSerialization.readValue(resources.nextElement().openStream(), ClasspathThemeProviderFactory.ThemesRepresentation.class));
            }

            return themes;
        } catch (IOException e) {
            throw new RuntimeException("Failed to load themes", e);
        }
    }

    private void configureThemeResourceProviders(Map<Spi, Map<Class<? extends Provider>, Map<String, Class<? extends ProviderFactory>>>> factories, Spi spi) {
        try {
            ClassLoader classLoader = Thread.currentThread().getContextClassLoader();
            Enumeration<URL> resources = classLoader.getResources(FlatClasspathThemeResourceProviderFactory.THEME_RESOURCES);

            if (resources.hasMoreElements()) {
                // make sure theme resources are loaded using a flat classpath. if no resources are available the provider is not registered
                factories.computeIfAbsent(spi, key -> new HashMap<>()).computeIfAbsent(spi.getProviderClass(), aClass -> new HashMap<>()).put(FlatClasspathThemeResourceProviderFactory.ID, FlatClasspathThemeResourceProviderFactory.class);
            }
        } catch (IOException e) {
            throw new RuntimeException("Failed to install default theme resource provider", e);
        }
    }

    private void configureUserDefinedPersistenceUnits(HibernateOrmConfig hibernateOrmConfig,
            Set<String> providerIds, Map<Spi, Map<Class<? extends Provider>, Map<String, Class<? extends ProviderFactory>>>> factories,
            Map<String, ProviderFactory> preConfiguredProviders, Spi spi) {
        // the persistence units of db-jpa-packages-<datasource> are named after their datasource, see validateConfiguredPersistenceUnits
        for (Map.Entry<String, HibernateOrmConfigPersistenceUnit> unit
                : getConfiguredPersistenceUnits(hibernateOrmConfig, DatabasePropertyMappers::isPersistenceUnitConfigured).entrySet()) {
            String unitName = unit.getKey();
            checkPersistenceUnitName(unitName, providerIds, preConfiguredProviders).ifPresent(this::throwConfigError);
            NamedJpaConnectionProviderFactory factory = new NamedJpaConnectionProviderFactory();
            factory.setUnitName(unitName);
            factory.setDataSourceName(unitName);
            // the tenants of a DATABASE multi-tenant unit are datasources of their own, resolved by the TenantResolver of
            // the extension. Quarkus derives the dialect from the datasource of the unit but never connects to it, so the
            // unit must work when that datasource is disabled (db-enabled-<datasource>=false).
            factory.setDataSourceRequired(getMultiTenancyStrategy(unit.getValue()) != MultiTenancyStrategy.DATABASE);
            factories.get(spi).get(JpaConnectionProvider.class).put(unitName, NamedJpaConnectionProviderFactory.class);
            preConfiguredProviders.put(unitName, factory);
        }
    }

    /**
     * The factory of a persistence unit is registered as the JPA connection provider of the unit's name, and the session
     * factory resolves the pre-configured factories of all SPIs by provider id (see {@code QuarkusKeycloakSessionFactory}).
     * A unit named after a provider, or after another unit, would replace that provider.
     */
    static Optional<String> checkPersistenceUnitName(String unitName, Set<String> providerIds, Map<String, ProviderFactory> preConfiguredProviders) {
        if (providerIds.contains(unitName) || preConfiguredProviders.containsKey(unitName)) {
            return Optional.of(("The persistence unit '%s' cannot use this name, which is the name of a provider or of another persistence unit. "
                    + "Rename the persistence unit, or the datasource that defines it.").formatted(unitName));
        }
        return Optional.empty();
    }

    /**
     * Register the custom {@link ConfigSource} implementations.
     *
     * @param configSources
     */
    @BuildStep
    void configureConfigSources(BuildProducer<StaticInitConfigBuilderBuildItem> configSources) {
        configSources.produce(new StaticInitConfigBuilderBuildItem(KeycloakConfigSourceProvider.class.getName()));
    }

    /**
     * <p>Make the build time configuration available at runtime so that the server can run without having to specify some of
     * the properties again.
     */
    @BuildStep(onlyIf = IsReAugmentation.class)
    void persistBuildTimeProperties(BuildProducer<GeneratedResourceBuildItem> resources) {
        Properties properties = Picocli.getNonPersistedBuildTimeOptions();

        try (ByteArrayOutputStream outputStream = new ByteArrayOutputStream()) {
            properties.store(outputStream, " Auto-generated, DO NOT change this file");
            resources.produce(new GeneratedResourceBuildItem(PersistedConfigSource.PERSISTED_PROPERTIES, outputStream.toByteArray()));
        } catch (Exception cause) {
            throw new RuntimeException("Failed to persist configuration", cause);
        }
    }

    @BuildStep
    @Consume(ProfileBuildItem.class)
    void parseWebAuthnMetadata(BuildProducer<WebAuthnMetadataBuildItem> producer) {
        if (Profile.isFeatureEnabled(Profile.Feature.WEB_AUTHN)) {
            producer.produce(new WebAuthnMetadataBuildItem(WebAuthnMetadataService.parseMetadata()));
        }
    }

    @Record(ExecutionTime.STATIC_INIT)
    @Consume(ProfileBuildItem.class)
    @Consume(WebAuthnMetadataBuildItem.class)
    @BuildStep
    void configureWebAuthnMetadata(KeycloakRecorder recorder, WebAuthnMetadataBuildItem metadataBuildItem) {
        if (Profile.isFeatureEnabled(Profile.Feature.WEB_AUTHN)) {
            recorder.setDefaultWebAuthnMetadata(metadataBuildItem.getMetadata());
        }
    }

    /**
     * This will cause quarkus to include specified modules in the jandex index. For example keycloak-services is needed as it includes
     * most of the JAX-RS resources, which are required to register Resteasy builtin providers.
     * Similar reason is liquibase
     *
     * @param indexDependencyBuildItemBuildProducer
     */
    @BuildStep
    void index(BuildProducer<IndexDependencyBuildItem> indexDependencyBuildItemBuildProducer) {
        indexDependencyBuildItemBuildProducer.produce(new IndexDependencyBuildItem("org.liquibase", "liquibase-core"));
        indexDependencyBuildItemBuildProducer.produce(new IndexDependencyBuildItem("org.keycloak", "keycloak-services"));
        indexDependencyBuildItemBuildProducer.produce(new IndexDependencyBuildItem("com.fasterxml.jackson.jakarta.rs", "jackson-jakarta-rs-yaml-provider"));
    }

    @BuildStep
    @Consume(CheckJdbcBuildStep.class)
    void indexJpaStore(BuildProducer<IndexDependencyBuildItem> indexDependencyBuildItemBuildProducer) {
        indexDependencyBuildItemBuildProducer.produce(new IndexDependencyBuildItem("org.keycloak", "keycloak-model-jpa"));
    }

    @BuildStep
    @Consume(ProfileBuildItem.class)
    void disableHealthCheckBean(BuildProducer<BuildTimeConditionBuildItem> removeBeans, CombinedIndexBuildItem index) {
        if (isHealthDisabled()) {
            disableReadyHealthCheck(removeBeans, index);
            disableClusterHealthCheck(removeBeans, index);
            disableBootstrapReadyHealthCheck(removeBeans, index);
            return;
        }
        if (isMetricsDisabled()) {
            // disables the single check we provide which depends on metrics enabled.
            disableReadyHealthCheck(removeBeans, index);
        }
        if (InfinispanUtils.isRemoteInfinispan()) {
            // no cluster when the remote infinispan is used.
            disableClusterHealthCheck(removeBeans, index);
        }
    }

    private static void disableClusterHealthCheck(BuildProducer<BuildTimeConditionBuildItem> removeBeans, CombinedIndexBuildItem index) {
        ClassInfo clusterHealth = index.getIndex().getClassByName(DotName.createSimple(KeycloakClusterReadyHealthCheck.class));
        removeBeans.produce(new BuildTimeConditionBuildItem(clusterHealth.asClass(), false));
    }

    private static void disableReadyHealthCheck(BuildProducer<BuildTimeConditionBuildItem> removeBeans, CombinedIndexBuildItem index) {
        ClassInfo disabledBean = index.getIndex().getClassByName(DotName.createSimple(KeycloakReadyHealthCheck.class.getName()));
        removeBeans.produce(new BuildTimeConditionBuildItem(disabledBean.asClass(), false));
    }

    private static void disableBootstrapReadyHealthCheck(BuildProducer<BuildTimeConditionBuildItem> removeBeans, CombinedIndexBuildItem index) {
        ClassInfo disabledBean = index.getIndex().getClassByName(DotName.createSimple(BootstrapReadyHealthCheck.class.getName()));
        removeBeans.produce(new BuildTimeConditionBuildItem(disabledBean.asClass(), false));
    }

    @BuildStep
    void disableMdcContextFilter(BuildProducer<BuildTimeConditionBuildItem> removeBeans, CombinedIndexBuildItem index) {
        if (!Configuration.isTrue(LoggingOptions.LOG_MDC_ENABLED)) {
            // disables the filter
            ClassInfo disabledBean = index.getIndex()
                    .getClassByName(DotName.createSimple(ClearMappedDiagnosticContextFilter.class.getName()));
            removeBeans.produce(new BuildTimeConditionBuildItem(disabledBean.asClass(), false));
        }
    }

    // We can't use quarkus.datasource.health.enabled=false as that would remove the DataSourceHealthCheck from CDI and
    // it can't be instantiated via constructor as it now includes some field injection points. So we just make it a regular
    // bean without the @Readiness annotation so it won't be used as a health check on it's own.
    @BuildStep
    AnnotationsTransformerBuildItem disableDefaultDataSourceHealthCheck() {
        return new AnnotationsTransformerBuildItem(AnnotationTransformation.forClasses()
                .whenClass(c -> c.name().equals(DotName.createSimple(DataSourceHealthCheck.class)))
                .transform(t -> t.remove(
                        a -> a.name().equals(DotName.createSimple(Readiness.class)))));
    }

    @BuildStep
    @Consume(ProfileBuildItem.class)
    void configureResteasy(CombinedIndexBuildItem index,
            BuildProducer<BuildTimeConditionBuildItem> buildTimeConditionBuildItemBuildProducer,
            BuildProducer<MethodScannerBuildItem> scanner,
           BuildProducer<PreExceptionMapperHandlerBuildItem> preExceptionMapperHandlerBuildItemBuildProducer) {
        if (!Profile.isFeatureEnabled(Profile.Feature.ADMIN_API)) {
            buildTimeConditionBuildItemBuildProducer.produce(new BuildTimeConditionBuildItem(index.getIndex().getClassByName(DotName.createSimple(
                    AdminRoot.class.getName())), false));
        }

        if (!MultiSiteUtils.isMultiSiteEnabled() && !Profile.isFeatureEnabled(Profile.Feature.STATELESS)) {
            buildTimeConditionBuildItemBuildProducer.produce(new BuildTimeConditionBuildItem(index.getIndex().getClassByName(DotName.createSimple(
                    LoadBalancerResource.class.getName())), false));
        }

        ArrayList<HandlerChainCustomizer> chainCustomizers = new ArrayList<>();

        chainCustomizers.add(new KeycloakHandlerChainCustomizer());

        if (Configuration.isTrue(TracingOptions.TRACING_ENABLED)) {
            chainCustomizers.add(new KeycloakTracingCustomizer());
            // Exception handler is necessary to handle exceptions that are thrown by the bean methods,
            // otherwise the spans will not be closed.
            preExceptionMapperHandlerBuildItemBuildProducer
                    .produce(new PreExceptionMapperHandlerBuildItem(new KeycloakTracingCustomizer.EndHandler()));
        }

        scanner.produce(new MethodScannerBuildItem(new MethodScanner() {
            @Override
            public List<HandlerChainCustomizer> scan(MethodInfo method, ClassInfo actualEndpointClass,
                    Map<String, Object> methodContext) {
                return chainCustomizers;
            }
        }));
    }

    @Consume(ProfileBuildItem.class)
    @Produce(CryptoProviderInitBuildItem.class)
    @BuildStep
    @Record(ExecutionTime.STATIC_INIT)
    void initCrypto(KeycloakRecorder recorder) {
        FipsMode fipsMode = getFipsMode();
        boolean hybridKeyExchange = HybridKeyExchange.isEnabled();
        if (hybridKeyExchange) {
            // needs to be done before anything initializes JSSE
            recorder.configureTlsHybridKeyExchange();
        }
        recorder.setCryptoProvider(fipsMode);
        recorder.configureTruststore(fipsMode);
        if (hybridKeyExchange) {
            recorder.verifyTlsHybridKeyExchange();
        }
    }

    private FipsMode getFipsMode() {
        FipsMode fipsMode = getOptionalValue(NS_KEYCLOAK_PREFIX + SecurityOptions.FIPS_MODE.getKey())
                .map(FipsMode::valueOfOption)
                .orElse(FipsMode.DISABLED);
        if (Profile.isFeatureEnabled(Profile.Feature.FIPS) && !fipsMode.isFipsEnabled()) {
            // default to non strict when fips feature enabled
            fipsMode = FipsMode.NON_STRICT;
        } else if (fipsMode.isFipsEnabled() && !Profile.isFeatureEnabled(Profile.Feature.FIPS)) {
            throw new RuntimeException("FIPS mode cannot be enabled without enabling the FIPS feature --features=fips");
        }
        return fipsMode;
    }

    @BuildStep(onlyIf = IsDevelopment.class)
    void configureDevMode(BuildProducer<HotDeploymentWatchedFileBuildItem> hotFiles) {
        hotFiles.produce(new HotDeploymentWatchedFileBuildItem("META-INF/keycloak.conf"));
    }

    @Record(ExecutionTime.STATIC_INIT)
    @BuildStep
    void configureProtoStreamSchemas(KeycloakRecorder recorder) {
        var schemas = ServiceLoader.load(SerializationContextInitializer.class).stream()
                .map(ServiceLoader.Provider::get)
                .toList();
        recorder.configureProtoStreamSchemas(schemas);
    }

    private Map<Spi, Map<Class<? extends Provider>, Map<String, ProviderFactory>>> loadFactories(
            Map<String, ProviderFactory> preConfiguredProviders) {
        ClassLoader classLoader = Thread.currentThread().getContextClassLoader();
        ProviderManager pm = getProviderManager(classLoader);
        Map<Spi, Map<Class<? extends Provider>, Map<String, ProviderFactory>>> factories = new HashMap<>();

        for (Spi spi : pm.loadSpis()) {
            Map<Class<? extends Provider>, Map<String, ProviderFactory>> providers = new HashMap<>();
            List<ProviderFactory> loadedFactories = new ArrayList<>();
            String provider = Config.getProvider(spi.getName());

            if (provider == null) {
                loadedFactories.addAll(pm.load(spi));
            } else {
                ProviderFactory factory = pm.load(spi, provider);

                if (factory != null) {
                    loadedFactories.add(factory);
                }
            }

            Map<String, ProviderFactory<?>> deployedScriptProviders = loadDeployedScriptProviders(classLoader, spi);

            loadedFactories.addAll(deployedScriptProviders.values());
            preConfiguredProviders.putAll(deployedScriptProviders);

            for (ProviderFactory<?> factory : loadedFactories) {
                if (IGNORED_PROVIDER_FACTORY.contains(factory.getClass())) {
                    continue;
                }

                Config.Scope scope = Config.scope(spi.getName(), factory.getId());

                if (isEnabled(factory, scope)) {
                    if (spi.isInternal() && !isInternal(factory)) {
                        ServicesLogger.LOGGER.spiMayChange(factory.getId(), factory.getClass().getName(), spi.getName());
                    }

                    providers.computeIfAbsent(spi.getProviderClass(), aClass -> new HashMap<>()).put(factory.getId(),
                            factory);
                } else {
                    logger.debugv("SPI {0} provider {1} disabled", spi.getName(), factory.getId());
                }
            }

            factories.put(spi, providers);
        }

        return factories;
    }

    private Map<String, ProviderFactory<?>> loadDeployedScriptProviders(ClassLoader classLoader, Spi spi) {
        Map<String, ProviderFactory<?>> providers = new HashMap<>();

        if (supportsDeployeableScripts(spi)) {
            try {
                Enumeration<URL> descriptorsUrls = classLoader.getResources(KEYCLOAK_SCRIPTS_JSON_PATH);

                while (descriptorsUrls.hasMoreElements()) {
                    URL url = descriptorsUrls.nextElement();
                    List<ScriptProviderDescriptor> descriptors = getScriptProviderDescriptorsFromJarFile(url);

                    if (LaunchMode.current().isDevOrTest() || Environment.getHomeDir().isEmpty()) {
                        // script providers are only loaded from classpath when running embedded
                        descriptors = new ArrayList<>(descriptors);
                        descriptors.addAll(getScriptProviderDescriptorsFromClassPath(url));
                    }

                    for (ScriptProviderDescriptor descriptor : descriptors) {
                        for (Entry<String, List<ScriptProviderMetadata>> entry : descriptor.getProviders().entrySet()) {
                            if (isScriptForSpi(spi, entry.getKey())) {
                                for (ScriptProviderMetadata metadata : entry.getValue()) {
                                    ProviderFactory<?> factory = DEPLOYEABLE_SCRIPT_PROVIDERS.get(entry.getKey()).apply(metadata);
                                    providers.put(metadata.getId(), factory);
                                }
                            }
                        }
                    }
                }
            } catch (IOException | URISyntaxException e) {
                throw new RuntimeException("Failed to discover script providers", e);
            }
        }

        return providers;
    }

    private List<ScriptProviderDescriptor> getScriptProviderDescriptorsFromClassPath(URL url) throws IOException {
        String file = url.getFile();

        if (!file.endsWith(".json")) {
            return List.of();
        }

        List<ScriptProviderDescriptor> descriptors = new ArrayList<>();

        try (InputStream is = url.openStream()) {
            ScriptProviderDescriptor descriptor = JsonSerialization.readValue(is, ScriptProviderDescriptor.class);

            configureScriptDescriptor(descriptor, fileName -> {
                // descriptor is at META-INF/
                try {
                    return new URL(url, "../" + fileName).openStream();
                } catch (IOException e) {
                    throw new RuntimeException("Failed to read script file from: " + fileName);
                }
            });
            descriptors.add(descriptor);
        }

        return descriptors;
    }

    private List<ScriptProviderDescriptor> getScriptProviderDescriptorsFromJarFile(URL url) throws IOException, URISyntaxException {
        String file = url.toURI().getSchemeSpecificPart();

        if (!file.contains(JAR_FILE_SEPARATOR)) {
            return List.of();
        }

        List<ScriptProviderDescriptor> descriptors = new ArrayList<>();

        try (JarFile jarFile = new JarFile(file.substring("file:".length(), file.indexOf(JAR_FILE_SEPARATOR)))) {
            JarEntry descriptorEntry = jarFile.getJarEntry(KEYCLOAK_SCRIPTS_JSON_PATH);

            if (descriptorEntry == null) {
                return descriptors;
            }

            try (InputStream is = jarFile.getInputStream(descriptorEntry)) {
                ScriptProviderDescriptor descriptor = JsonSerialization.readValue(is, ScriptProviderDescriptor.class);

                configureScriptDescriptor(descriptor, fileName -> {
                    try {
                        JarEntry scriptFile = jarFile.getJarEntry(fileName);
                        return jarFile.getInputStream(scriptFile);
                    } catch (IOException cause) {
                        throw new RuntimeException("Failed to read script file from file: " + fileName, cause);
                    }
                });

                descriptors.add(descriptor);
            }
        }

        return descriptors;
    }

    private static void configureScriptDescriptor(ScriptProviderDescriptor descriptor, Function<String, InputStream> jsFileLoader) throws IOException {
        for (List<ScriptProviderMetadata> metadatas : descriptor.getProviders().values()) {
            for (ScriptProviderMetadata metadata : metadatas) {
                String fileName = metadata.getFileName();

                if (fileName == null) {
                    throw new RuntimeException("You must provide the script file name");
                }

                try (InputStream in = jsFileLoader.apply(fileName)) {
                    metadata.setCode(StreamUtil.readString(in, StandardCharsets.UTF_8));
                }

                metadata.setId("script-" + fileName);

                String name = metadata.getName();

                if (name == null) {
                    name = fileName;
                }

                metadata.setName(name);
            }
        }
    }

    private boolean isScriptForSpi(Spi spi, String type) {
        if (spi instanceof ProtocolMapperSpi && (MAPPERS.equals(type) || SAML_MAPPERS.equals(type))) {
            return true;
        } else if (spi instanceof PolicySpi && POLICIES.equals(type)) {
            return true;
        } else if (spi instanceof AuthenticatorSpi && AUTHENTICATORS.equals(type)) {
            return true;
        }
        return false;
    }

    private boolean supportsDeployeableScripts(Spi spi) {
        return spi instanceof ProtocolMapperSpi || spi instanceof PolicySpi || spi instanceof AuthenticatorSpi;
    }

    private boolean isEnabled(ProviderFactory factory, Config.Scope scope) {
        if (!scope.getBoolean("enabled", true)) {
            return false;
        }
        if (factory instanceof EnvironmentDependentProviderFactory environmentDependentProviderFactory) {
            return environmentDependentProviderFactory.isSupported(scope);
        }
        return true;
    }

    private boolean isInternal(ProviderFactory<?> factory) {
        String packageName = factory.getClass().getPackage().getName();
        return packageName.startsWith("org.keycloak") && !packageName.startsWith("org.keycloak.examples");
    }

    private void checkProviders(Spi spi,
                                Map<Class<? extends Provider>, Map<String, ProviderFactory>> factoriesMap,
                                Map<Class<? extends Provider>, String> defaultProviders) {
        String provider = Config.getProvider(spi.getName());
        if (provider != null) {
            Map<String, ProviderFactory> map = factoriesMap.get(spi.getProviderClass());
            if (map == null || map.get(provider) == null) {
                throw new RuntimeException("Failed to find provider " + provider + " for " + spi.getName());
            }
            defaultProviders.put(spi.getProviderClass(), provider);
        } else {
            Map<String, ProviderFactory> factories = factoriesMap.get(spi.getProviderClass());
            String defaultProvider = DefaultKeycloakSessionFactory.resolveDefaultProvider(factories, spi);
            if (defaultProvider != null) {
                defaultProviders.put(spi.getProviderClass(), defaultProvider);
            }
        }
    }

    private static boolean isMetricsDisabled() {
        return !Configuration.isTrue(MetricsOptions.METRICS_ENABLED);
    }

    private static boolean isHealthDisabled() {
        return !Configuration.isTrue(HealthOptions.HEALTH_ENABLED);
    }

    static JdbcDataSourceBuildItem getDefaultDataSource(List<JdbcDataSourceBuildItem> jdbcDataSources) {
        for (JdbcDataSourceBuildItem jdbcDataSource : jdbcDataSources) {
            if (jdbcDataSource.isDefault()) {
                return jdbcDataSource;
            }
        }

        throw new RuntimeException("No default datasource found. The server datasource must be the default datasource.");
    }
}
