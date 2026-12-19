/*
 * Copyright 2022 Red Hat, Inc. and/or its affiliates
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

package org.keycloak.operator.testsuite.unit;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.stream.Collectors;

import jakarta.inject.Inject;

import org.keycloak.operator.Config;
import org.keycloak.operator.Constants;
import org.keycloak.operator.ContextUtils;
import org.keycloak.operator.Utils;
import org.keycloak.operator.controllers.KeycloakDeploymentDependentResource;
import org.keycloak.operator.controllers.KeycloakDistConfigurator;
import org.keycloak.operator.controllers.KeycloakRealmImportJobDependentResource;
import org.keycloak.operator.controllers.KeycloakUpdateJobDependentResource;
import org.keycloak.operator.controllers.SecretTracker;
import org.keycloak.operator.controllers.WatchedResources;
import org.keycloak.operator.controllers.WatchedResources.Watched;
import org.keycloak.operator.crds.v2beta1.CRDUtils;
import org.keycloak.operator.crds.v2beta1.deployment.Keycloak;
import org.keycloak.operator.crds.v2beta1.deployment.KeycloakBuilder;
import org.keycloak.operator.crds.v2beta1.deployment.KeycloakSpecBuilder;
import org.keycloak.operator.crds.v2beta1.deployment.ValueOrSecret;
import org.keycloak.operator.crds.v2beta1.deployment.spec.HostnameSpecBuilder;
import org.keycloak.operator.crds.v2beta1.deployment.spec.HttpSpecBuilder;
import org.keycloak.operator.crds.v2beta1.deployment.spec.UnsupportedSpec;
import org.keycloak.operator.crds.v2beta1.realmimport.KeycloakRealmImportBuilder;
import org.keycloak.operator.crds.v2beta1.realmimport.KeycloakRealmImportSpecBuilder;
import org.keycloak.representations.idm.RealmRepresentation;

import io.fabric8.kubernetes.api.model.Affinity;
import io.fabric8.kubernetes.api.model.AffinityBuilder;
import io.fabric8.kubernetes.api.model.ConfigMap;
import io.fabric8.kubernetes.api.model.Container;
import io.fabric8.kubernetes.api.model.EnvVar;
import io.fabric8.kubernetes.api.model.EnvVarBuilder;
import io.fabric8.kubernetes.api.model.IntOrString;
import io.fabric8.kubernetes.api.model.LocalObjectReference;
import io.fabric8.kubernetes.api.model.PodTemplateSpec;
import io.fabric8.kubernetes.api.model.PodTemplateSpecBuilder;
import io.fabric8.kubernetes.api.model.ProbeBuilder;
import io.fabric8.kubernetes.api.model.Secret;
import io.fabric8.kubernetes.api.model.SecretKeySelector;
import io.fabric8.kubernetes.api.model.Toleration;
import io.fabric8.kubernetes.api.model.TopologySpreadConstraint;
import io.fabric8.kubernetes.api.model.TopologySpreadConstraintBuilder;
import io.fabric8.kubernetes.api.model.Volume;
import io.fabric8.kubernetes.api.model.VolumeMount;
import io.fabric8.kubernetes.api.model.apps.StatefulSet;
import io.fabric8.kubernetes.api.model.apps.StatefulSetBuilder;
import io.fabric8.kubernetes.api.model.apps.StatefulSetSpec;
import io.fabric8.kubernetes.api.model.batch.v1.Job;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.utils.Serialization;
import io.javaoperatorsdk.operator.api.config.informer.InformerConfiguration;
import io.javaoperatorsdk.operator.api.reconciler.Context;
import io.javaoperatorsdk.operator.api.reconciler.dependent.managed.ManagedWorkflowAndDependentResourceContext;
import io.quarkus.test.InjectMock;
import io.quarkus.test.junit.QuarkusTest;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

import static org.keycloak.operator.ContextUtils.DIST_CONFIGURATOR_KEY;
import static org.keycloak.operator.ContextUtils.NEW_DEPLOYMENT_KEY;
import static org.keycloak.operator.ContextUtils.OLD_DEPLOYMENT_KEY;
import static org.keycloak.operator.ContextUtils.OPERATOR_CONFIG_KEY;
import static org.keycloak.operator.ContextUtils.WATCHED_RESOURCES_KEY;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@QuarkusTest
public class PodTemplateTest {

    @InjectMock
    WatchedResources watchedResources;

    @Inject
    Config operatorConfig;

    @Inject
    KeycloakDistConfigurator distConfigurator;

    KeycloakDeploymentDependentResource deployment;

    @Inject
    KeycloakUpdateJobDependentResource jobResource;

    @Inject
    KeycloakRealmImportJobDependentResource importJobResource;
    
    Context context;

    @BeforeEach
    protected void setup() {
        this.deployment = new KeycloakDeploymentDependentResource();
        context = Mockito.mock(Context.class, Mockito.RETURNS_DEEP_STUBS);
        Mockito.when(context.getClient()).thenReturn(Mockito.mock(KubernetesClient.class));
        Mockito.when(context.getControllerConfiguration().getInformerConfig()).thenReturn(Mockito.mock(InformerConfiguration.class));
    }

    private StatefulSet getDeployment(PodTemplateSpec podTemplate, StatefulSet existingDeployment, Consumer<KeycloakSpecBuilder> additionalSpec) {
        var kc = createKeycloak(podTemplate, additionalSpec);

        existingDeployment = new StatefulSetBuilder(existingDeployment).editOrNewMetadata().endMetadata().editOrNewSpec().editOrNewSelector()
                .withMatchLabels(Utils.allInstanceLabels(kc))
                .endSelector().endSpec().build();

        //noinspection unchecked
        mockContext(null);
        return deployment.initialDesired(kc, context);
    }

    private Keycloak createKeycloak(PodTemplateSpec podTemplate, Consumer<KeycloakSpecBuilder> additionalSpec) {
        var kc = new KeycloakBuilder().withNewMetadata().withName("instance").withNamespace("keycloak-ns").endMetadata().build();
        var httpSpec = new HttpSpecBuilder().withTlsSecret("example-tls-secret").build();
        var hostnameSpec = new HostnameSpecBuilder().withHostname("example.com").build();

        var keycloakSpecBuilder = new KeycloakSpecBuilder()
                .withUnsupported(new UnsupportedSpec(podTemplate))
                .withHttpSpec(httpSpec)
                .withHostnameSpec(hostnameSpec);

        if (additionalSpec != null) {
            additionalSpec.accept(keycloakSpecBuilder);
        }

        kc.setSpec(keycloakSpecBuilder.build());
        return kc;
    }

    private void mockContext(StatefulSet existingDeployment) {
        ManagedWorkflowAndDependentResourceContext managedWorkflowAndDependentResourceContext = Mockito.mock(ManagedWorkflowAndDependentResourceContext.class);
        Mockito.when(context.managedWorkflowAndDependentResourceContext()).thenReturn(managedWorkflowAndDependentResourceContext);
        Mockito.when(managedWorkflowAndDependentResourceContext.get(OLD_DEPLOYMENT_KEY, StatefulSet.class)).thenReturn(Optional.ofNullable(existingDeployment));
        Mockito.when(managedWorkflowAndDependentResourceContext.getMandatory(OPERATOR_CONFIG_KEY, Config.class)).thenReturn(operatorConfig);
        Mockito.when(managedWorkflowAndDependentResourceContext.getMandatory(WATCHED_RESOURCES_KEY, WatchedResources.class)).thenReturn(watchedResources);
        Mockito.when(managedWorkflowAndDependentResourceContext.getMandatory(DIST_CONFIGURATOR_KEY, KeycloakDistConfigurator.class)).thenReturn(distConfigurator);
    }

    private StatefulSet getDeployment(PodTemplateSpec podTemplate, StatefulSet existingDeployment) {
        return getDeployment(podTemplate, existingDeployment, null);
    }

    private StatefulSet getDeployment(PodTemplateSpec podTemplate) {
        return getDeployment(podTemplate, new StatefulSet());
    }

    @Test
    public void testEmpty() {
        // Arrange
        PodTemplateSpec additionalPodTemplate = null;

        // Act
        var podTemplate = getDeployment(additionalPodTemplate).getSpec().getTemplate();

        // Assert
        assertEquals("keycloak", podTemplate.getSpec().getContainers().get(0).getName());
    }

    @Test
    public void testMetadataIsMerged() {
        // Arrange
        var additionalPodTemplate = new PodTemplateSpecBuilder()
                .withNewMetadata()
                .addToLabels("one", "1")
                .addToAnnotations("two", "2")
                .endMetadata()
                .build();

        // Act
        var podTemplate = getDeployment(additionalPodTemplate).getSpec().getTemplate();

        // Assert
        assertTrue(podTemplate.getMetadata().getLabels().containsKey("one"));
        assertTrue(podTemplate.getMetadata().getLabels().containsValue("1"));
        assertTrue(podTemplate.getMetadata().getAnnotations().containsKey("two"));
        assertTrue(podTemplate.getMetadata().getAnnotations().containsValue("2"));
    }

    @Test
    public void testVolumesAreMerged() {
        // Arrange
        var volumeName = "foo-volume";
        var additionalPodTemplate = new PodTemplateSpecBuilder()
                .withNewSpec()
                .addNewVolume()
                .withName("foo-volume")
                .withNewEmptyDir()
                .endEmptyDir()
                .endVolume()
                .endSpec()
                .build();

        // Act
        var podTemplate = getDeployment(additionalPodTemplate).getSpec().getTemplate();

        // Assert
        assertEquals(volumeName, podTemplate.getSpec().getVolumes().get(1).getName());
    }

    @Test
    public void testVolumeMountsAreMerged() {
        // Arrange
        var volumeMountName = "foo";
        var volumeMountPath = "/mnt/path";
        var additionalPodTemplate = new PodTemplateSpecBuilder()
                .withNewSpec()
                .addNewContainer()
                .addNewVolumeMount()
                .withName(volumeMountName)
                .withMountPath(volumeMountPath)
                .endVolumeMount()
                .endContainer()
                .endSpec()
                .build();

        // Act
        var podTemplate = getDeployment(additionalPodTemplate).getSpec().getTemplate();

        // Assert
        assertEquals(volumeMountName, podTemplate.getSpec().getContainers().get(0).getVolumeMounts().get(1).getName());
        assertEquals(volumeMountPath, podTemplate.getSpec().getContainers().get(0).getVolumeMounts().get(1).getMountPath());
    }

    @Test
    public void testCommandsAndArgsAreMerged() {
        // Arrange
        var command = "foo";
        var arg = "bar";
        var additionalPodTemplate = new PodTemplateSpecBuilder()
                .withNewSpec()
                .addNewContainer()
                .withCommand(command)
                .withArgs(arg)
                .endContainer()
                .endSpec()
                .build();

        // Act
        var podTemplate = getDeployment(additionalPodTemplate).getSpec().getTemplate();

        // Assert
        assertEquals(1, podTemplate.getSpec().getContainers().get(0).getCommand().size());
        assertEquals(command, podTemplate.getSpec().getContainers().get(0).getCommand().get(0));
        assertEquals(2, podTemplate.getSpec().getContainers().get(0).getArgs().size());
        assertEquals(arg, podTemplate.getSpec().getContainers().get(0).getArgs().get(1));
    }

    @Test
    public void testProbesAreMerged() {
        // Arrange
        var ready = new ProbeBuilder()
                .withNewExec()
                .withCommand("foo")
                .endExec()
                .withFailureThreshold(1)
                .withInitialDelaySeconds(2)
                .withTimeoutSeconds(3)
                .build();
        var live = new ProbeBuilder()
                .withNewHttpGet()
                .withPort(new IntOrString(1000))
                .withScheme("UDP")
                .withPath("/foo")
                .endHttpGet()
                .withFailureThreshold(4)
                .withInitialDelaySeconds(5)
                .withTimeoutSeconds(6)
                .build();
        var additionalPodTemplate = new PodTemplateSpecBuilder()
                .withNewSpec()
                .addNewContainer()
                .withReadinessProbe(ready)
                .withLivenessProbe(live)
                .endContainer()
                .endSpec()
                .build();

        // Act
        var podTemplate = getDeployment(additionalPodTemplate).getSpec().getTemplate();

        // Assert
        var readyProbe = podTemplate.getSpec().getContainers().get(0).getReadinessProbe();
        var liveProbe = podTemplate.getSpec().getContainers().get(0).getLivenessProbe();
        assertEquals("foo", ready.getExec().getCommand().get(0));
        assertEquals(1, readyProbe.getFailureThreshold());
        assertEquals(2, readyProbe.getInitialDelaySeconds());
        assertEquals(3, readyProbe.getTimeoutSeconds());
        assertEquals(1000, liveProbe.getHttpGet().getPort().getIntVal());
        assertEquals("UDP", liveProbe.getHttpGet().getScheme());
        assertEquals("/foo", liveProbe.getHttpGet().getPath());
        assertEquals(4, liveProbe.getFailureThreshold());
        assertEquals(5, liveProbe.getInitialDelaySeconds());
        assertEquals(6, liveProbe.getTimeoutSeconds());
    }

    @Test
    public void testEnvVarsAreMerged() {
        // Arrange
        var env = "KC_SOMETHING";
        var value = "some-value";
        var additionalPodTemplate = new PodTemplateSpecBuilder()
                .withNewSpec()
                .addNewContainer()
                .addNewEnv()
                .withName(env)
                .withValue(value)
                .endEnv()
                .endContainer()
                .endSpec()
                .build();

        // Act
        var podTemplate = getDeployment(additionalPodTemplate).getSpec().getTemplate();

        // Assert
        var envVar = podTemplate.getSpec().getContainers().get(0).getEnv().stream().filter(e -> e.getName().equals(env)).findFirst().get();
        assertEquals(env, envVar.getName());
        assertEquals(value, envVar.getValue());
    }

    @Test
    public void testEnvVarConflict() {
        // Arrange
        var additionalPodTemplate = new PodTemplateSpecBuilder()
                .withNewSpec()
                .addNewContainer()
                .addNewEnv()
                .withName("KC_CACHE_CONFIG_FILE")
                .withValue("template_cache.xml")
                .endEnv()
                .addNewEnv()
                .withName("KC_DB_URL_HOST")
                .withValue("template_host")
                .endEnv()
                .endContainer()
                .endSpec()
                .build();

        // Act
        var podTemplate = getDeployment(additionalPodTemplate, null,
                s -> s.addNewAdditionalOption("cache.config-file", "additional_cache.xml")
                        .addNewAdditionalOption("http.port", "additional_port").withNewDatabaseSpec().withHost("spec-host")
                        .endDatabaseSpec())
                .getSpec().getTemplate();

        // Assert
        var envVar = podTemplate.getSpec().getContainers().get(0).getEnv();
        var envVarMap = envVar.stream().collect(Collectors.toMap(EnvVar::getName, Function.identity(), (e1, e2) -> {
            Assertions.fail("duplicate env" + e1.getName());
            return e1;
        }));
        // template spec takes the most priority for envs - only fields called out in the KeycloakDeployment warning are overriden by the rest of the spec
        assertThat(envVarMap.get("KC_CACHE_CONFIG_FILE").getValue()).isEqualTo("template_cache.xml");
        assertThat(envVarMap.get("KC_DB_URL_HOST").getValue()).isEqualTo("template_host");
        // the main spec takes priority over the additional options
        assertThat(envVarMap.get("KC_HTTP_PORT").getValue()).isEqualTo("8080");
    }

    @Test
    public void testAnnotationsAreNotMerged() {
        // Arrange
        var existingDeployment = new StatefulSetBuilder()
                .withNewSpec()
                .withNewTemplate()
                .withNewMetadata()
                .addToAnnotations("one", "1")
                .addToAnnotations("two", "3")
                .endMetadata()
                .endTemplate()
                .endSpec()
                .build();
        var additionalPodTemplate = new PodTemplateSpecBuilder()
                .withNewMetadata()
                .addToAnnotations("two", "2")
                .endMetadata()
                .build();

        // Act
        var podTemplate = getDeployment(additionalPodTemplate, existingDeployment).getSpec().getTemplate();

        // Assert
        assertThat(podTemplate.getMetadata().getAnnotations()).containsEntry("two", "2");
    }
    
    @Test
    public void testServiceAccountName() {
        // in a single namespace, we'll still allow setting via the template 
        
        // Arrange
        var additionalPodTemplate = new PodTemplateSpecBuilder()
                .withNewSpec()
                .withServiceAccount("foo")
                .endSpec()
                .build();

        // Act
        var podTemplate = getDeployment(additionalPodTemplate).getSpec().getTemplate();

        // Assert
        assertThat(podTemplate.getSpec().getServiceAccount()).isEqualTo("foo");
        
        // in multinamespace we won't
        
        Mockito.when(context.getControllerConfiguration().getInformerConfig().watchAllNamespaces()).thenReturn(true);

        // Act
        podTemplate = getDeployment(additionalPodTemplate).getSpec().getTemplate();

        // Assert
        assertThat(podTemplate.getSpec().getServiceAccount()).isNull();
        
        // test again with serviceAccountName
        
        additionalPodTemplate = new PodTemplateSpecBuilder()
                .withNewSpec()
                .withServiceAccountName("bar")
                .endSpec()
                .build();
        
        Mockito.when(context.getControllerConfiguration().getInformerConfig().watchAllNamespaces()).thenReturn(false);
        Mockito.when(context.getControllerConfiguration().getInformerConfig().getNamespaces()).thenReturn(Set.of("one", "two"));

        // Act
        podTemplate = getDeployment(additionalPodTemplate).getSpec().getTemplate();

        // Assert
        assertThat(podTemplate.getSpec().getServiceAccountName()).isNull();
    }

    @Test
    public void testHttpManagment() {
        var result = getDeployment(null, new StatefulSet(),
                spec -> spec.withAdditionalOptions(new ValueOrSecret(KeycloakDeploymentDependentResource.HTTP_MANAGEMENT_SCHEME, "http")))
                .getSpec()
                .getTemplate()
                .getSpec()
                .getContainers()
                .get(0);

        assertEquals("HTTP", result.getReadinessProbe().getHttpGet().getScheme());
        assertEquals(9000, result.getReadinessProbe().getHttpGet().getPort().getIntVal());
    }

    @Test
    public void testHealthOnMain() {
        var result = getDeployment(null, new StatefulSet(),
                spec -> spec.withAdditionalOptions(new ValueOrSecret(CRDUtils.HTTP_MANAGEMENT_HEALTH_ENABLED, "false")))
                .getSpec()
                .getTemplate()
                .getSpec()
                .getContainers()
                .get(0);

        assertEquals("HTTPS", result.getReadinessProbe().getHttpGet().getScheme());
        assertEquals(8443, result.getReadinessProbe().getHttpGet().getPort().getIntVal());
    }

    @Test
    public void testRelativePathHealthProbes() {
        final Function<String, Container> setUpRelativePath = (path) -> getDeployment(null, new StatefulSet(),
                spec -> spec.withAdditionalOptions(new ValueOrSecret("http-management-relative-path", path)))
                .getSpec()
                .getTemplate()
                .getSpec()
                .getContainers()
                .get(0);

        var first = setUpRelativePath.apply("/");
        assertEquals("/health/ready", first.getReadinessProbe().getHttpGet().getPath());
        assertEquals("/health/live", first.getLivenessProbe().getHttpGet().getPath());
        assertEquals("/health/started", first.getStartupProbe().getHttpGet().getPath());

        var second = setUpRelativePath.apply("some");
        assertEquals("some/health/ready", second.getReadinessProbe().getHttpGet().getPath());
        assertEquals("some/health/live", second.getLivenessProbe().getHttpGet().getPath());
        assertEquals("some/health/started", second.getStartupProbe().getHttpGet().getPath());

        var third = setUpRelativePath.apply("");
        assertEquals("/health/ready", third.getReadinessProbe().getHttpGet().getPath());
        assertEquals("/health/live", third.getLivenessProbe().getHttpGet().getPath());
        assertEquals("/health/started", third.getStartupProbe().getHttpGet().getPath());

        var fourth = setUpRelativePath.apply("/some/");
        assertEquals("/some/health/ready", fourth.getReadinessProbe().getHttpGet().getPath());
        assertEquals("/some/health/live", fourth.getLivenessProbe().getHttpGet().getPath());
        assertEquals("/some/health/started", fourth.getStartupProbe().getHttpGet().getPath());
    }

    @Test
    public void testDefaults() {
        // Arrange
        PodTemplateSpec additionalPodTemplate = null;

        // Act
        StatefulSetSpec spec = getDeployment(additionalPodTemplate).getSpec();
        var podTemplate = spec.getTemplate();
        var container = podTemplate.getSpec().getContainers().get(0);

        // Assert
        assertThat(spec.getServiceName()).isEqualTo("instance-discovery");
        assertNotNull(container);
        assertThat(container.getArgs()).doesNotContain(KeycloakDeploymentDependentResource.OPTIMIZED_ARG);
        assertThat(container.getArgs()).contains("-Djgroups.bind.address=$(POD_IP)");

        var envVars = container.getEnv();
        assertThat(envVars.stream()).anyMatch(envVar -> envVar.getName().equals(KeycloakDeploymentDependentResource.KC_TELEMETRY_SERVICE_NAME));
        assertThat(envVars.stream()).anyMatch(envVar -> envVar.getName().equals(KeycloakDeploymentDependentResource.KC_TELEMETRY_RESOURCE_ATTRIBUTES));
        assertThat(envVars.stream()).noneMatch(envVar -> envVar.getName().equals(KeycloakDeploymentDependentResource.KC_TRACING_RESOURCE_ATTRIBUTES));
        assertThat(envVars.stream()).anyMatch(envVar -> envVar.getName().equals(KeycloakDeploymentDependentResource.POD_IP));
        assertThat(envVars.stream()).anyMatch(envVar -> envVar.getName().equals(KeycloakDeploymentDependentResource.CACHE_EMBEDDED_NODE_NAME)
                && envVar.getValueFrom() != null
                && envVar.getValueFrom().getFieldRef() != null
                && "metadata.name".equals(envVar.getValueFrom().getFieldRef().getFieldPath()));

        var readiness = container.getReadinessProbe().getHttpGet();
        assertNotNull(readiness);
        assertThat(readiness.getPath()).isEqualTo("/health/ready");
        assertThat(readiness.getPort().getIntVal()).isEqualTo(Constants.KEYCLOAK_MANAGEMENT_PORT);

        var liveness = container.getLivenessProbe().getHttpGet();
        assertNotNull(liveness);
        assertThat(liveness.getPath()).isEqualTo("/health/live");
        assertThat(liveness.getPort().getIntVal()).isEqualTo(Constants.KEYCLOAK_MANAGEMENT_PORT);

        var startup = container.getStartupProbe().getHttpGet();
        assertNotNull(startup);
        assertThat(startup.getPath()).isEqualTo("/health/started");
        assertThat(startup.getPort().getIntVal()).isEqualTo(Constants.KEYCLOAK_MANAGEMENT_PORT);

        var topologySpreadConstraints = podTemplate.getSpec().getTopologySpreadConstraints();
        assertNotNull(topologySpreadConstraints);
        assertThat(topologySpreadConstraints).hasSize(2);
        assertThat(Serialization.asYaml(topologySpreadConstraints)).isEqualTo("""
                ---
                - labelSelector:
                    matchLabels:
                      app: "keycloak"
                      app.kubernetes.io/managed-by: "keycloak-operator"
                      app.kubernetes.io/instance: "instance"
                      app.kubernetes.io/component: "server"
                  maxSkew: 1
                  topologyKey: "topology.kubernetes.io/zone"
                  whenUnsatisfiable: "ScheduleAnyway"
                - labelSelector:
                    matchLabels:
                      app: "keycloak"
                      app.kubernetes.io/managed-by: "keycloak-operator"
                      app.kubernetes.io/instance: "instance"
                      app.kubernetes.io/component: "server"
                  maxSkew: 1
                  topologyKey: "kubernetes.io/hostname"
                  whenUnsatisfiable: "ScheduleAnyway"
                """);
    }

    @Test
    public void testImageNotOptimized() {
        // Arrange
        PodTemplateSpec additionalPodTemplate = null;

        // Act
        var podTemplate = getDeployment(additionalPodTemplate, null,
                s -> s.withImage("some-image").withStartOptimized(false))
                .getSpec().getTemplate();

        // Assert
        assertThat(podTemplate.getSpec().getContainers().get(0).getArgs()).doesNotContain(KeycloakDeploymentDependentResource.OPTIMIZED_ARG);
    }

    @Test
    public void testAdditionalOptionTruststorePath() {
        // Arrange
        PodTemplateSpec additionalPodTemplate = null;

        // Act
        var podTemplate = getDeployment(additionalPodTemplate, null,
                s -> s.addToAdditionalOptions(new ValueOrSecret("truststore-paths", "/something")))
                .getSpec().getTemplate();

        // Assert
        assertThat(podTemplate.getSpec().getContainers().get(0).getEnv().stream())
                .anyMatch(envVar -> envVar.getName().equals(KeycloakDeploymentDependentResource.KC_TRUSTSTORE_PATHS)
                        && envVar.getValue().equals("/something"));
    }

    @Test
    public void testAdditionalOptionEnvKey() {
        // Arrange
        PodTemplateSpec additionalPodTemplate = null;

        var additionalOptions = List.of(
                new ValueOrSecret("log-level-org.package.some_class", "debug"),
                new ValueOrSecret("tracing-header-Authorization", "Bearer aldskfjqweoiruzxcv"),
                new ValueOrSecret("tracing-header-My-BEST_$header", "api-asdflkqjwer-key"),
                new ValueOrSecret("telemetry-header-Authorization", "Bearer aldskfjqweoiruzxcv-telemetry"),
                new ValueOrSecret("telemetry-header-My-BEST_$header", "api-asdflkqjwer-key-telemetry"),
                new ValueOrSecret("telemetry-logs-header-Authorization", "Bearer aldskfjqweoiruzxcv-logs"),
                new ValueOrSecret("telemetry-logs-header-My-BEST_$header", "api-asdflkqjwer-key-logs"),
                new ValueOrSecret("telemetry-metrics-header-Authorization", "Bearer aldskfjqweoiruzxcv-metrics"),
                new ValueOrSecret("telemetry-metrics-header-My-BEST_$header", "api-asdflkqjwer-key-metrics")
        );

        // Act
        var podTemplate = getDeployment(additionalPodTemplate, null,
                s -> s.addAllToAdditionalOptions(additionalOptions))
                .getSpec().getTemplate();

        // Assert
        var assertEnvVarKeys = Map.of(
                "KCKEY_LOG_LEVEL_ORG_PACKAGE_SOME_CLASS", "log-level-org.package.some_class",
                "KC_LOG_LEVEL_ORG_PACKAGE_SOME_CLASS", "debug",
                "KCKEY_TRACING_HEADER_AUTHORIZATION", "tracing-header-Authorization",
                "KC_TRACING_HEADER_AUTHORIZATION", "Bearer aldskfjqweoiruzxcv",
                "KCKEY_TRACING_HEADER_MY_BEST__HEADER", "tracing-header-My-BEST_$header",
                "KC_TRACING_HEADER_MY_BEST__HEADER", "api-asdflkqjwer-key"
        );
        var assertEnvVarKeysTelemetry = Map.of(
                "KCKEY_TELEMETRY_HEADER_MY_BEST__HEADER", "telemetry-header-My-BEST_$header",
                "KC_TELEMETRY_HEADER_MY_BEST__HEADER", "api-asdflkqjwer-key-telemetry",
                "KCKEY_TELEMETRY_HEADER_AUTHORIZATION", "telemetry-header-Authorization",
                "KC_TELEMETRY_HEADER_AUTHORIZATION", "Bearer aldskfjqweoiruzxcv-telemetry"
        );
        var assertEnvVarKeysTelemetryLogs = Map.of(
                "KCKEY_TELEMETRY_LOGS_HEADER_MY_BEST__HEADER", "telemetry-logs-header-My-BEST_$header",
                "KC_TELEMETRY_LOGS_HEADER_MY_BEST__HEADER", "api-asdflkqjwer-key-logs",
                "KCKEY_TELEMETRY_LOGS_HEADER_AUTHORIZATION", "telemetry-logs-header-Authorization",
                "KC_TELEMETRY_LOGS_HEADER_AUTHORIZATION", "Bearer aldskfjqweoiruzxcv-logs"
        );
        var assertEnvVarKeysTelemetryMetrics = Map.of(
                "KCKEY_TELEMETRY_METRICS_HEADER_MY_BEST__HEADER", "telemetry-metrics-header-My-BEST_$header",
                "KC_TELEMETRY_METRICS_HEADER_MY_BEST__HEADER", "api-asdflkqjwer-key-metrics",
                "KCKEY_TELEMETRY_METRICS_HEADER_AUTHORIZATION", "telemetry-metrics-header-Authorization",
                "KC_TELEMETRY_METRICS_HEADER_AUTHORIZATION", "Bearer aldskfjqweoiruzxcv-metrics"
        );

        var envVars = podTemplate.getSpec().getContainers().get(0).getEnv().stream()
                .filter(e -> e.getValue() != null)
                .collect(Collectors.toMap(EnvVar::getName, EnvVar::getValue));

        assertThat(envVars).containsAllEntriesOf(assertEnvVarKeys);
        assertThat(envVars).containsAllEntriesOf(assertEnvVarKeysTelemetry);
        assertThat(envVars).containsAllEntriesOf(assertEnvVarKeysTelemetryLogs);
        assertThat(envVars).containsAllEntriesOf(assertEnvVarKeysTelemetryMetrics);
    }

    @Test
    public void testImageForceOptimized() {
        // Arrange
        PodTemplateSpec additionalPodTemplate = null;

        // Act
        var podTemplate = getDeployment(additionalPodTemplate, null,
                s -> s.withStartOptimized(true))
                .getSpec().getTemplate();

        // Assert
        assertThat(podTemplate.getSpec().getContainers().get(0).getArgs()).contains(KeycloakDeploymentDependentResource.OPTIMIZED_ARG);
    }

    @Test
    public void testCacheConfigFileMount() {
        // Arrange
        PodTemplateSpec additionalPodTemplate = null;

        // Act
        var podTemplate = getDeployment(additionalPodTemplate, null,
                s -> s.withNewCacheSpec().withNewConfigMapFile("file.xml", "cm", null).endCacheSpec())
                .getSpec().getTemplate();

        // Assert
        VolumeMount volumeMount = podTemplate.getSpec().getContainers().get(0).getVolumeMounts().stream()
                .filter(vm -> vm.getName().equals(KeycloakDeploymentDependentResource.CACHE_CONFIG_FILE_MOUNT_NAME))
                .findFirst().orElseThrow();
        assertThat(volumeMount.getMountPath()).isEqualTo(Constants.CACHE_CONFIG_FOLDER);

        Volume volume = podTemplate.getSpec().getVolumes().stream()
                .filter(v -> v.getName().equals(KeycloakDeploymentDependentResource.CACHE_CONFIG_FILE_MOUNT_NAME))
                .findFirst().orElseThrow();
        assertThat(volume.getConfigMap().getName()).isEqualTo("cm");

        Mockito.verify(this.watchedResources).annotateDeployment(Mockito.eq(Watched.of("cm")), Mockito.eq(ConfigMap.class), Mockito.any(), Mockito.any());
    }


    @Test
    public void testPriorityClass() {
        // Arrange
        PodTemplateSpec additionalPodTemplate = null;

        // Act
        var podTemplate = getDeployment(additionalPodTemplate, null,
                s -> s.withNewSchedulingSpec().withPriorityClassName("important").endSchedulingSpec())
                .getSpec().getTemplate();

        // Assert
        assertThat(podTemplate.getSpec().getPriorityClassName()).isEqualTo("important");

        podTemplate = getDeployment(new PodTemplateSpecBuilder().withNewSpec().withPriorityClassName("existing").endSpec().build(), null,
                s -> s.withNewSchedulingSpec().withPriorityClassName("important").endSchedulingSpec())
                .getSpec().getTemplate();

        assertThat(podTemplate.getSpec().getPriorityClassName()).isEqualTo("existing");
    }

    @Test
    public void testTolerations() {
        // Arrange
        PodTemplateSpec additionalPodTemplate = null;

        Toleration toleration = new Toleration("NoSchedule", "key", "=", null, "value");

        // Act
        var podTemplate = getDeployment(additionalPodTemplate, null,
                s -> s.withNewSchedulingSpec().addToTolerations(toleration).endSchedulingSpec())
                .getSpec().getTemplate();

        // Assert
        assertThat(podTemplate.getSpec().getTolerations()).isEqualTo(List.of(toleration));

        podTemplate = getDeployment(new PodTemplateSpecBuilder().withNewSpec().withTolerations(new Toleration()).endSpec().build(), null,
                s -> s.withNewSchedulingSpec().addToTolerations(toleration).endSchedulingSpec())
                .getSpec().getTemplate();

        // Assert
        assertThat(podTemplate.getSpec().getTolerations()).isNotEqualTo(List.of(toleration));

    }

    @Test
    public void testTopologySpreadConstraints() {
        // Arrange
        PodTemplateSpec additionalPodTemplate = null;

        TopologySpreadConstraint tsc = new TopologySpreadConstraintBuilder().withTopologyKey("key").build();

        // Act
        var podTemplate = getDeployment(additionalPodTemplate, null,
                s -> s.withNewSchedulingSpec().addToTopologySpreadConstraints(tsc).endSchedulingSpec())
                .getSpec().getTemplate();

        // Assert
        assertThat(podTemplate.getSpec().getTopologySpreadConstraints()).isEqualTo(List.of(tsc));

        podTemplate = getDeployment(new PodTemplateSpecBuilder().withNewSpec().withTopologySpreadConstraints(new TopologySpreadConstraint()).endSpec().build(), null,
                s -> s.withNewSchedulingSpec().addToTopologySpreadConstraints(tsc).endSchedulingSpec())
                .getSpec().getTemplate();

        // Assert
        assertThat(podTemplate.getSpec().getTopologySpreadConstraints()).isNotEqualTo(List.of(tsc));
    }

    @Test
    public void testAffinity() {
        // Arrange
        PodTemplateSpec additionalPodTemplate = null;

        var affinity = new AffinityBuilder().withNewPodAffinity()
                .addNewPreferredDuringSchedulingIgnoredDuringExecution().withNewPodAffinityTerm().withNamespaces("x")
                .endPodAffinityTerm().endPreferredDuringSchedulingIgnoredDuringExecution().endPodAffinity().build();

        // Act
        var podTemplate = getDeployment(additionalPodTemplate, null,
                s -> s.withNewSchedulingSpec().withAffinity(affinity).endSchedulingSpec())
                .getSpec().getTemplate();

        // Assert
        assertThat(podTemplate.getSpec().getAffinity()).isEqualTo(affinity);

        podTemplate = getDeployment(new PodTemplateSpecBuilder().withNewSpec().withAffinity(new Affinity()).endSpec().build(), null,
                s -> s.withNewSchedulingSpec().withAffinity(affinity).endSchedulingSpec())
                .getSpec().getTemplate();

        // Assert
        assertThat(podTemplate.getSpec().getAffinity()).isNotEqualTo(affinity);
    }

    @Test
    public void testProbe(){
        PodTemplateSpec additionalPodTemplate = null;
        var readinessProbe = new ProbeBuilder().withFailureThreshold(1).withPeriodSeconds(2).build();
        var livenessProbe = new ProbeBuilder().withFailureThreshold(3).withPeriodSeconds(4).build();
        var startupProbe = new ProbeBuilder().withFailureThreshold(5).withPeriodSeconds(6).build();
        var readinessPodTemplate = getDeployment(additionalPodTemplate, null,
                s-> s.withNewReadinessProbeSpec()
                        .withProbeFailureThreshold(1)
                        .withProbePeriodSeconds(2)
                        .endReadinessProbeSpec()).getSpec().getTemplate();
        assertThat(readinessPodTemplate.getSpec().getContainers().get(0).getReadinessProbe().getPeriodSeconds()).isEqualTo(readinessProbe.getPeriodSeconds());
        assertThat(readinessPodTemplate.getSpec().getContainers().get(0).getReadinessProbe().getFailureThreshold()).isEqualTo(readinessProbe.getFailureThreshold());

        var livenessPodTemplate = getDeployment(additionalPodTemplate, null,
                s-> s.withNewLivenessProbeSpec()
                        .withProbeFailureThreshold(3)
                        .withProbePeriodSeconds(4)
                        .endLivenessProbeSpec()).getSpec().getTemplate();
        assertThat(livenessPodTemplate.getSpec().getContainers().get(0).getLivenessProbe().getPeriodSeconds()).isEqualTo(livenessProbe.getPeriodSeconds());
        assertThat(livenessPodTemplate.getSpec().getContainers().get(0).getLivenessProbe().getFailureThreshold()).isEqualTo(livenessProbe.getFailureThreshold());

        var startupPodTemplate = getDeployment(additionalPodTemplate, null,
                s-> s.withNewStartupProbeSpec()
                        .withProbeFailureThreshold(5)
                        .withProbePeriodSeconds(6)
                        .endStartupProbeSpec()).getSpec().getTemplate();
        assertThat(startupPodTemplate.getSpec().getContainers().get(0).getStartupProbe().getPeriodSeconds()).isEqualTo(startupProbe.getPeriodSeconds());
        assertThat(startupPodTemplate.getSpec().getContainers().get(0).getStartupProbe().getFailureThreshold()).isEqualTo(startupProbe.getFailureThreshold());
    }

    private Job getUpdateJob(Consumer<KeycloakSpecBuilder> newSpec, Consumer<KeycloakSpecBuilder> oldSpec, Consumer<StatefulSetBuilder> existingModifier) {
        // create an existing from the old spec and modifier
        StatefulSetBuilder existingBuilder = getDeployment(null, null, oldSpec).toBuilder();
        existingModifier.accept(existingBuilder);
        StatefulSet existingStatefulSet = existingBuilder.build();

        // determine the desired statefulset state
        StatefulSetBuilder desired = getDeployment(null, existingStatefulSet, newSpec).toBuilder();

        // setup the mock context
        mockContext(null);
        var managedWorkflowAndDependentResourceContext = context.managedWorkflowAndDependentResourceContext();
        Mockito.when(managedWorkflowAndDependentResourceContext.get(OLD_DEPLOYMENT_KEY, StatefulSet.class)).thenReturn(Optional.of(existingStatefulSet));
        Mockito.when(managedWorkflowAndDependentResourceContext.getMandatory(NEW_DEPLOYMENT_KEY, StatefulSet.class)).thenReturn(desired.build());

        return jobResource.desired(createKeycloak(null, newSpec), context);
    }

    private Job getImportJob(Consumer<KeycloakSpecBuilder> keycloakSpec, Consumer<KeycloakRealmImportSpecBuilder> realmImportSpec, Consumer<StatefulSetBuilder> existingModifier) {
        StatefulSetBuilder existingBuilder = getDeployment(null, null, keycloakSpec).toBuilder();
        existingModifier.accept(existingBuilder);
        StatefulSet existingStatefulSet = existingBuilder.build();

        mockContext(existingStatefulSet);
        var kc = createKeycloak(null, keycloakSpec);
        Mockito.when(context.managedWorkflowAndDependentResourceContext().getMandatory(ContextUtils.KEYCLOAK, Keycloak.class)).thenReturn(kc);

        var builder = new KeycloakRealmImportBuilder();
        RealmRepresentation rep = new RealmRepresentation();
        rep.setRealm("realm");
        var realmImport = builder.withNewSpec().withKeycloakCRName(existingStatefulSet.getMetadata().getName())
                .withRealm(rep).endSpec().build();
        KeycloakRealmImportSpecBuilder specBuilder = new KeycloakRealmImportSpecBuilder(realmImport.getSpec());
        realmImportSpec.accept(specBuilder);
        realmImport.setSpec(specBuilder.build());

        return importJobResource.desired(realmImport, context);
    }

    @Test
    public void testUpdateJobSchedulingDefault() {
        Consumer<KeycloakSpecBuilder> addJobScheduling = builder -> {};

        Job job = getUpdateJob(addJobScheduling, addJobScheduling, builder -> {});

        // nothing should be set
        assertNull(job.getSpec().getTemplate().getSpec().getTopologySpreadConstraints());
        assertNull(job.getSpec().getTemplate().getSpec().getAffinity());
    }

    @Test
    public void testUpdateJobSchedulingInherited() {
        Consumer<KeycloakSpecBuilder> addJobScheduling = builder -> {
            builder.editOrNewSchedulingSpec().withPriorityClassName("priority").endSchedulingSpec();
        };

        Job job = getUpdateJob(addJobScheduling, addJobScheduling, builder -> {});

        assertEquals("priority", job.getSpec().getTemplate().getSpec().getPriorityClassName());
    }

    @Test
    public void testUpdateJobSchedulingOverride() {
        Consumer<KeycloakSpecBuilder> addJobScheduling = builder -> {
            builder.editOrNewSchedulingSpec().withPriorityClassName("priority").endSchedulingSpec();
            builder.editOrNewUpdateSpec().editOrNewSchedulingSpec().endSchedulingSpec().endUpdateSpec();
        };

        Job job = getUpdateJob(addJobScheduling, addJobScheduling, builder -> {});
        assertNull(job.getSpec().getTemplate().getSpec().getPriorityClassName());
    }

    @Test
    public void testRealmImportJobSchedulingOverride() {
        Job job = getImportJob(
                builder -> builder.editOrNewSchedulingSpec().addNewToleration("NoSchedule", "key", "value", 10L, "in")
                        .endSchedulingSpec().withNewImportSpec().withNewSchedulingSpec()
                        .addNewToleration("NoSchedule", "key1", "value1", 10L, "in").endSchedulingSpec()
                        .endImportSpec(),
                builder -> {},
                builder -> {});
        assertEquals("---\n"
                + "effect: \"NoSchedule\"\n"
                + "key: \"key1\"\n"
                + "operator: \"value1\"\n"
                + "tolerationSeconds: 10\n"
                + "value: \"in\"\n", Serialization.asYaml(job.getSpec().getTemplate().getSpec().getTolerations().get(0)));
    }

    @Test
    public void testUpdateJobSecretHandling() {
        Job job = getUpdateJob(builder -> {}, builder -> {}, builder -> {});
        assertEquals(List.of(), job.getSpec().getTemplate().getSpec().getImagePullSecrets());

        LocalObjectReference secret = new LocalObjectReference("secret");
        Consumer<StatefulSetBuilder> addSecret = builder -> builder.editSpec().editTemplate().editSpec().addToImagePullSecrets(secret).endSpec().endTemplate().endSpec();
        job = getUpdateJob(builder -> {}, builder -> {}, addSecret);
        assertEquals(List.of(new LocalObjectReference("secret")), job.getSpec().getTemplate().getSpec().getImagePullSecrets());

        job = getUpdateJob(builder -> builder.addToImagePullSecrets(new LocalObjectReference("new-secret")), builder -> {}, addSecret);
        assertEquals(List.of(new LocalObjectReference("new-secret"), new LocalObjectReference("secret")), job.getSpec().getTemplate().getSpec().getImagePullSecrets());
    }

    @Test
    public void testFieldRemovalForInitContainer() {
        Job job = getUpdateJob(builder -> {
        }, builder -> builder.withNewUnsupported().withNewPodTemplate().withNewSpec().addNewContainer()
                .withRestartPolicy("OnFailure")
                .withNewLifecycle().withNewPostStart().withNewExec().withCommand("hello").endExec().endPostStart()
                .endLifecycle().endContainer().endSpec().endPodTemplate().endUnsupported(), builder -> {
                });
        assertNull(job.getSpec().getTemplate().getSpec().getInitContainers().get(0).getLifecycle());
        assertNull(job.getSpec().getTemplate().getSpec().getInitContainers().get(0).getRestartPolicy());
    }
    
    @Test
    public void testEnvVars() {
        var statefulSet = getDeployment(null, null, builder -> builder.addNewEnv("JAVA_OPTS", "my opts")
                .addToEnv(new ValueOrSecret("SECRET", new SecretKeySelector("key", "my-secret", null))));

        var env = statefulSet.getSpec().getTemplate().getSpec().getContainers().get(0).getEnv().stream()
                .collect(Collectors.toMap(EnvVar::getName, Function.identity()));

        // make sure the raw value is present
        var envVar = env.get("JAVA_OPTS");
        assertEquals("my opts", envVar.getValue());

        // make sure the secret is there, and is watched
        envVar = env.get("SECRET");
        assertEquals("key", envVar.getValueFrom().getSecretKeyRef().getKey());

        Mockito.verify(this.watchedResources).annotateDeployment(Mockito.eq(Watched.of("example-tls-secret", "my-secret")), Mockito.eq(Secret.class), Mockito.any(), Mockito.any());
    }

    @Test
    public void testCustomBootstrapAdminSecretsAreNotWatched() {
        var bootstrap = new org.keycloak.operator.crds.v2beta1.deployment.spec.BootstrapAdminSpec();
        var user = new org.keycloak.operator.crds.v2beta1.deployment.spec.BootstrapAdminSpec.User();
        user.setSecret("custom-admin-user-secret");
        bootstrap.setUser(user);
        var service = new org.keycloak.operator.crds.v2beta1.deployment.spec.BootstrapAdminSpec.Service();
        service.setSecret("custom-admin-service-secret");
        bootstrap.setService(service);

        getDeployment(null, null, builder -> builder.withBootstrapAdminSpec(bootstrap)
                .addToEnv(new ValueOrSecret("SECRET", new SecretKeySelector("key", "my-secret", null))));

        Mockito.verify(this.watchedResources).annotateDeployment(Mockito.eq(Watched.of("example-tls-secret", "my-secret")), Mockito.eq(Secret.class), Mockito.any(), Mockito.any());
    }

    @Test
    public void testSharedBootstrapAdminSecretIsStillWatchedForOtherSettings() {
        var bootstrap = new org.keycloak.operator.crds.v2beta1.deployment.spec.BootstrapAdminSpec();
        var user = new org.keycloak.operator.crds.v2beta1.deployment.spec.BootstrapAdminSpec.User();
        user.setSecret("shared-secret");
        bootstrap.setUser(user);

        getDeployment(null, null, builder -> builder.withBootstrapAdminSpec(bootstrap)
                .editOrNewDatabaseSpec().withPasswordSecret(new SecretKeySelector("password", "shared-secret", null)).endDatabaseSpec());

        Mockito.verify(this.watchedResources).annotateDeployment(Mockito.eq(Watched.of("example-tls-secret", "shared-secret")), Mockito.eq(Secret.class), Mockito.any(), Mockito.any());
    }

    @Test
    public void testUserSuppliedBootstrapAdminVariablesAreStillWatched() {
        // the service account options are only first-class when bootstrapAdmin.service is set,
        // so a secret referenced by the same variable from elsewhere is not an admin secret
        getDeployment(null, null, builder -> builder
                .addToEnv(new ValueOrSecret("KC_BOOTSTRAP_ADMIN_CLIENT_ID", new SecretKeySelector("key", "my-secret", null))));

        Mockito.verify(this.watchedResources).annotateDeployment(Mockito.eq(Watched.of("example-tls-secret", "my-secret")), Mockito.eq(Secret.class), Mockito.any(), Mockito.any());
    }

    @Test
    public void testImportJobDoesNotCopyWatchedHashAnnotations() {
        Consumer<StatefulSetBuilder> legacyHash = builder -> builder.editSpec().editTemplate().editMetadata()
                .addToAnnotations(WatchedResources.KEYCLOAK_WATCHED_HASH_ANNOTATION_PREFIX + "secret-hash", "legacy-digest")
                .addToAnnotations("other", "kept").endMetadata().endTemplate().endSpec();

        Job importJob = getImportJob(builder -> {
        }, builder -> {
        }, legacyHash);

        var annotations = importJob.getSpec().getTemplate().getMetadata().getAnnotations();
        assertFalse(annotations.containsKey(WatchedResources.KEYCLOAK_WATCHED_HASH_ANNOTATION_PREFIX + "secret-hash"));
        assertEquals("kept", annotations.get("other"));
    }

    private StatefulSet getDeploymentWithOperatorEnv(Map<String, String> operatorEnv) {
        this.deployment = new KeycloakDeploymentDependentResource() {
            @Override
            protected String getEnv(String name) {
                return operatorEnv.get(name);
            }
        };
        return getDeployment(null);
    }

    private static Map<String, EnvVar> envOf(StatefulSet statefulSet) {
        return statefulSet.getSpec().getTemplate().getSpec().getContainers().get(0).getEnv().stream()
                .collect(Collectors.toMap(EnvVar::getName, Function.identity()));
    }

    @Test
    public void testProxyUrlWithCredentialsIsReferencedFromTrackingSecret() {
        var statefulSet = getDeploymentWithOperatorEnv(Map.of("HTTP_PROXY", "http://user:pass@proxy", "HTTPS_PROXY", "http://other:secret@proxy", "NO_PROXY", "localhost"));

        var env = envOf(statefulSet);

        for (String name : List.of("HTTP_PROXY", "HTTPS_PROXY")) {
            var envVar = env.get(name);
            assertNull(envVar.getValue());
            // the update job copies the references of the current StatefulSet, whose key may already be removed
            assertEquals(Boolean.TRUE, envVar.getValueFrom().getSecretKeyRef().getOptional());
            assertEquals(SecretTracker.keycloakTrackingSecretName(createKeycloak(null, s -> {
            })), envVar.getValueFrom().getSecretKeyRef().getName());
            assertEquals(name, envVar.getValueFrom().getSecretKeyRef().getKey());
        }
        // NO_PROXY is only a list of hosts
        assertEquals("localhost", env.get("NO_PROXY").getValue());
        var yaml = Serialization.asYaml(statefulSet);
        assertFalse(yaml.contains("user:pass"));
        assertFalse(yaml.contains("other:secret"));

        // the tracking secret is not itself watched
        Mockito.verify(this.watchedResources).annotateDeployment(Mockito.eq(Watched.of("example-tls-secret")), Mockito.eq(Secret.class), Mockito.any(), Mockito.any());
    }

    @Test
    public void testProxyUrlWithoutCredentialsIsNotTracked() {
        var statefulSet = getDeploymentWithOperatorEnv(Map.of("HTTP_PROXY", "http://proxy:3128", "NO_PROXY", "localhost"));

        var env = envOf(statefulSet);

        assertEquals("http://proxy:3128", env.get("HTTP_PROXY").getValue());
        assertEquals("localhost", env.get("NO_PROXY").getValue());
        assertNull(env.get("HTTPS_PROXY"));
        Mockito.verify(this.watchedResources).annotateDeployment(Mockito.eq(Watched.of("example-tls-secret")), Mockito.eq(Secret.class), Mockito.any(), Mockito.any());
    }

    @Test
    public void testProxyCredentialsOverriddenByPodTemplateAreNotStored() throws Exception {
        this.deployment = new KeycloakDeploymentDependentResource() {
            @Override
            protected String getEnv(String name) {
                return Map.of("HTTP_PROXY", "http://user:pass@proxy", "HTTPS_PROXY", "http://other:secret@proxy").get(name);
            }
        };
        var podTemplate = new PodTemplateSpecBuilder().withNewSpec().addNewContainer()
                .addNewEnv().withName("HTTP_PROXY").withValue("http://proxy:3128").endEnv()
                .endContainer().endSpec().build();

        var statefulSet = getDeployment(podTemplate);

        var env = envOf(statefulSet);
        assertEquals("http://proxy:3128", env.get("HTTP_PROXY").getValue());
        assertEquals("HTTPS_PROXY", env.get("HTTPS_PROXY").getValueFrom().getSecretKeyRef().getKey());

        var captor = ArgumentCaptor.forClass(Watched.class);
        Mockito.verify(this.watchedResources).annotateDeployment(captor.capture(), Mockito.eq(Secret.class), Mockito.any(), Mockito.any());
        var secretData = Watched.class.getDeclaredField("secretData");
        secretData.setAccessible(true);
        // only the value that is still referenced is stored
        assertEquals(Set.of("HTTPS_PROXY"), ((Map<?, ?>) secretData.get(captor.getValue())).keySet());
    }

    @Test
    public void testJobsDoNotCopyProxyCredentialsFromExistingStatefulSet() {
        // a StatefulSet created by an earlier version of the operator
        Consumer<StatefulSetBuilder> literals = builder -> builder.editSpec().editTemplate().editSpec().editFirstContainer()
                .addNewEnv().withName("HTTP_PROXY").withValue("http://user:pass@proxy").endEnv()
                .addNewEnv().withName("HTTPS_PROXY").withValue("http://proxy:3128").endEnv()
                .addNewEnv().withName("NO_PROXY").withValue("localhost").endEnv()
                .endContainer().endSpec().endTemplate().endSpec();

        Job updateJob = getUpdateJob(builder -> {
        }, builder -> {
        }, literals);
        Job importJob = getImportJob(builder -> {
        }, builder -> {
        }, literals);

        var initEnv = updateJob.getSpec().getTemplate().getSpec().getInitContainers().get(0).getEnv().stream()
                .collect(Collectors.toMap(EnvVar::getName, Function.identity()));
        var importEnv = importJob.getSpec().getTemplate().getSpec().getContainers().get(0).getEnv().stream()
                .collect(Collectors.toMap(EnvVar::getName, Function.identity()));
        for (var job : List.of(updateJob, importJob)) {
            assertFalse(Serialization.asYaml(job).contains("user:pass"));
        }
        for (var env : List.of(initEnv, importEnv)) {
            assertNull(env.get("HTTP_PROXY").getValue());
            assertEquals(SecretTracker.keycloakTrackingSecretName(createKeycloak(null, s -> {
            })), env.get("HTTP_PROXY").getValueFrom().getSecretKeyRef().getName());
            assertEquals("HTTP_PROXY", env.get("HTTP_PROXY").getValueFrom().getSecretKeyRef().getKey());
            assertEquals(Boolean.TRUE, env.get("HTTP_PROXY").getValueFrom().getSecretKeyRef().getOptional());
            // no credentials
            assertEquals("http://proxy:3128", env.get("HTTPS_PROXY").getValue());
            assertEquals("localhost", env.get("NO_PROXY").getValue());
        }
    }

    @Test
    public void testJobsKeepProxyCredentialsDefinedInTheCR() {
        // not from the operator, so there is no tracking secret entry to refer to, and the CR is as readable as the StatefulSet
        Consumer<KeycloakSpecBuilder> userProxy = builder -> builder.addToEnv(new ValueOrSecret("HTTP_PROXY", "http://user:pass@proxy"));

        Job updateJob = getUpdateJob(userProxy, userProxy, builder -> {
        });
        Job importJob = getImportJob(userProxy, builder -> {
        }, builder -> {
        });

        var initEnv = updateJob.getSpec().getTemplate().getSpec().getInitContainers().get(0).getEnv().stream()
                .collect(Collectors.toMap(EnvVar::getName, Function.identity()));
        var importEnv = importJob.getSpec().getTemplate().getSpec().getContainers().get(0).getEnv().stream()
                .collect(Collectors.toMap(EnvVar::getName, Function.identity()));
        for (var env : List.of(initEnv, importEnv)) {
            assertEquals("http://user:pass@proxy", env.get("HTTP_PROXY").getValue());
        }
    }

    @Test
    public void testJobsKeepProxyDefinedInCRWhenValueChanged() {
        Consumer<KeycloakSpecBuilder> userProxy = builder -> builder.addToEnv(new ValueOrSecret("HTTP_PROXY", "http://user:new@proxy"));
        // the existing StatefulSet was generated from the CR, so replace the value rather than adding a duplicate entry
        Consumer<StatefulSetBuilder> oldStatefulSetProxy = builder -> builder.editSpec().editTemplate().editSpec().editFirstContainer()
                .editMatchingEnv(e -> "HTTP_PROXY".equals(e.getName())).withValue("http://user:old@proxy").endEnv().endContainer().endSpec().endTemplate().endSpec();

        Job updateJob = getUpdateJob(userProxy, userProxy, oldStatefulSetProxy);
        Job importJob = getImportJob(userProxy, builder -> {
        }, oldStatefulSetProxy);

        var initEnv = updateJob.getSpec().getTemplate().getSpec().getInitContainers().get(0).getEnv().stream()
                .collect(Collectors.toMap(EnvVar::getName, Function.identity()));
        var importEnv = importJob.getSpec().getTemplate().getSpec().getContainers().get(0).getEnv().stream()
                .collect(Collectors.toMap(EnvVar::getName, Function.identity()));
        for (var env : List.of(initEnv, importEnv)) {
            assertEquals("http://user:old@proxy", env.get("HTTP_PROXY").getValue());
            assertNull(env.get("HTTP_PROXY").getValueFrom());
        }
    }

    @Test
    public void testHideProxyValuesRespectsPrecedence() {
        Keycloak keycloak = createKeycloak(null, builder -> builder
                .addToEnv(new ValueOrSecret("HTTP_PROXY", "http://user:env@proxy"))
                .editOrNewUnsupported().editOrNewPodTemplate().editOrNewSpec().addNewContainer()
                .addNewEnv().withName("HTTPS_PROXY").withValue("http://user:podtemplate@proxy").endEnv()
                .endContainer().endSpec().endPodTemplate().endUnsupported());

        List<EnvVar> statefulSetEnv = List.of(
                new EnvVarBuilder().withName("HTTP_PROXY").withValue("http://user:operator@proxy").build(),
                new EnvVarBuilder().withName("HTTPS_PROXY").withValue("http://user:podtemplate@proxy").build());

        // When operator has HTTP_PROXY and HTTPS_PROXY configured:
        // - HTTP_PROXY on StatefulSet was from operator (since operator overrides spec.env), so it should be hidden
        // - HTTPS_PROXY on StatefulSet was from podTemplate (which overrides operator), so it should remain literal
        Map<String, String> operatorEnv = Map.of(
                "HTTP_PROXY", "http://user:operator@proxy",
                "HTTPS_PROXY", "http://user:operator@proxy");

        List<EnvVar> result = KeycloakDeploymentDependentResource.hideProxyValues(statefulSetEnv, keycloak, operatorEnv::get);

        var resultMap = result.stream().collect(Collectors.toMap(EnvVar::getName, Function.identity()));
        assertNotNull(resultMap.get("HTTP_PROXY").getValueFrom().getSecretKeyRef());
        assertNull(resultMap.get("HTTP_PROXY").getValue());
        assertEquals("http://user:podtemplate@proxy", resultMap.get("HTTPS_PROXY").getValue());
        assertNull(resultMap.get("HTTPS_PROXY").getValueFrom());
    }

}
