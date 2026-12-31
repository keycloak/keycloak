/*
 * Copyright 2025 Red Hat, Inc. and/or its affiliates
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

package org.keycloak.testframework.server;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;

import org.keycloak.common.Profile;
import org.keycloak.connections.infinispan.InfinispanConnectionProvider;
import org.keycloak.it.utils.DockerKeycloakDistribution;
import org.keycloak.testframework.clustering.LoadBalancer;
import org.keycloak.testframework.infinispan.CacheType;
import org.keycloak.testframework.logging.JBossContainerLogConsumer;

import com.google.common.base.CaseFormat;
import org.jboss.logging.Logger;
import org.testcontainers.Testcontainers;
import org.testcontainers.images.RemoteDockerImage;
import org.testcontainers.utility.DockerImageName;
import org.testcontainers.utility.LazyFuture;

public class ClusteredKeycloakServer implements KeycloakServer {

    private static final String CLUSTER_VIEW_REGEX = ".*ISPN000093.*(?<=\\()(%1$d)(?=\\)).*|.*ISPN000094.*(?<=\\()(%1$d)(?=\\)).*";
    private static final int REQUEST_PORT = 8080;
    private static final int MANAGEMENT_PORT = 9000;
    public static final String SNAPSHOT_IMAGE = "-";
    private static final int TEST_CLASS_SERVER_PORT = 8500;
    private static final String TEST_CLASS_URL = "http://host.testcontainers.internal:%d/test-classes/".formatted(TEST_CLASS_SERVER_PORT);

    private final DockerKeycloakDistribution[] containers;
    private final String images;
    private final long startTimeout;
    private final boolean stateless;
    private LoadBalancer loadBalancer;

    private static LazyFuture<String> defaultImage() {
        return DockerKeycloakDistribution.createImage(true);
    }

    public ClusteredKeycloakServer(int numServers, String images, long startTimeout, boolean stateless) {
        containers = new DockerKeycloakDistribution[numServers];
        this.images = images;
        this.startTimeout = startTimeout;
        this.stateless = stateless;
    }

    @Override
    public void start(KeycloakServerConfigBuilder configBuilder, boolean tlsEnabled) {
        int numServers = containers.length;
        configureCacheOwners(configBuilder);

        String[] imagePeServer = null;
        Supplier<CountdownLatchLoggingConsumer> latchSupplier;
        List<CountdownLatchLoggingConsumer> consumers = new ArrayList<>(numServers);

        // Let the containers load the classes of run-on-server tests from the test class server running on the host.
        Testcontainers.exposeHostPorts(TEST_CLASS_SERVER_PORT);
        configBuilder.option("spi-realm-restapi-extension--testing-run-on-server--test-class-url", TEST_CLASS_URL);

        // Infinispan clustered cache
        configBuilder.cache(CacheType.ISPN);
        if (stateless) {
            configBuilder.features(Profile.Feature.STATELESS);
            latchSupplier = () -> {
                var clusterLatch = new CountdownLatchLoggingConsumer(1, String.format(CLUSTER_VIEW_REGEX, 1));
                consumers.add(clusterLatch);
                return clusterLatch;
            };
        } else {
            var clusterLatch = new CountdownLatchLoggingConsumer(numServers, String.format(CLUSTER_VIEW_REGEX, numServers));
            latchSupplier = () -> clusterLatch;
            consumers.add(clusterLatch);
        }

        if (images == null || images.isEmpty() || (imagePeServer = images.split(",")).length == 1) {
            startContainersWithSameImage(configBuilder, imagePeServer == null ? SNAPSHOT_IMAGE : imagePeServer[0], latchSupplier);
        } else {
            startContainersWithMixedImage(configBuilder, imagePeServer, latchSupplier);
        }

        try {
            long perLatchTimeout = stateless ? DockerKeycloakDistribution.STARTUP_TIMEOUT_SECONDS : (long) numServers * DockerKeycloakDistribution.STARTUP_TIMEOUT_SECONDS;
            for (var clusterLatch : consumers) {
                clusterLatch.await(perLatchTimeout, TimeUnit.SECONDS);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RuntimeException(e);
        } catch (TimeoutException e) {
            if (stateless) {
                throw new RuntimeException("One or more nodes failed to start with 'stateless' feature.", e);
            } else {
                throw new RuntimeException("Expected %d cluster members".formatted(numServers), e);
            }
        }
        ReadinessProbe.waitUntilReady(this::getBaseUrl, numServers, startTimeout);
        // none of the Inject* annotations can make the LoadBalancer as a dependency, to ensure it is started before any http request is performed.
        // it is better to start/manage it here.
        loadBalancer = new LoadBalancer(this);
    }

    private void startContainersWithMixedImage(KeycloakServerConfigBuilder configBuilder, String[] imagePeServer, Supplier<CountdownLatchLoggingConsumer> clusterLatch) {
        assert imagePeServer != null;
        if (containers.length != imagePeServer.length) {
            throw new IllegalArgumentException("The number of containers and the number of images must match");
        }

        int[] exposedPorts = new int[]{REQUEST_PORT, MANAGEMENT_PORT};
        LazyFuture<String> snapshotImage = null;
        for (int i = 0; i < containers.length; ++i) {
            LazyFuture<String> resolvedImage;
            if (SNAPSHOT_IMAGE.equals(imagePeServer[i])) {
                if (snapshotImage == null) {
                    // Required otherwise we will receive an "Incorrect state of migration" error preventing startup
                    configBuilder.option("spi-datastore--legacy--allow-migrate-existing-database-to-snapshot", "true");
                    snapshotImage = defaultImage();
                }
                resolvedImage = snapshotImage;
            } else {
                resolvedImage = new RemoteDockerImage(DockerImageName.parse(imagePeServer[i]));
            }
            var container = new DockerKeycloakDistribution(exposedPorts, resolvedImage);
            containers[i] = container;

            copyProvidersAndConfigs(container, configBuilder);

            configureLogConsumers(container, i, clusterLatch.get());
            configureNode(configBuilder, i);
            container.runKc(configBuilder.toArgs());
        }
    }

    private void startContainersWithSameImage(KeycloakServerConfigBuilder configBuilder, String image, Supplier<CountdownLatchLoggingConsumer> clusterLatch) {
        int[] exposedPorts = new int[]{REQUEST_PORT, MANAGEMENT_PORT};
        LazyFuture<String> imageFuture = image == null || SNAPSHOT_IMAGE.equals(image) ?
                defaultImage() :
                new RemoteDockerImage(DockerImageName.parse(image));
        for (int i = 0; i < containers.length; ++i) {
            var container = new DockerKeycloakDistribution(exposedPorts, imageFuture);
            containers[i] = container;

            copyProvidersAndConfigs(container, configBuilder);
            configureLogConsumers(container, i, clusterLatch.get());
            configureNode(configBuilder, i);
            container.runKc(configBuilder.toArgs());
        }
    }

    private static void configureLogConsumers(DockerKeycloakDistribution container, int index, CountdownLatchLoggingConsumer clusterLatch) {
        var logger = new JBossContainerLogConsumer(Logger.getLogger("managed.keycloak." + index));
        container.setCustomLogConsumer(logger.andThen(clusterLatch));
    }

    private void copyProvidersAndConfigs(DockerKeycloakDistribution container, KeycloakServerConfigBuilder configBuilder) {
        for (var dependency : configBuilder.toDependencies()) {
            container.copyProvider(dependency.getGroupId(), dependency.getArtifactId());
        }
    }

    @Override
    public void stop() {
        Optional.ofNullable(loadBalancer).ifPresent(LoadBalancer::close);
        loadBalancer = null;
        Arrays.stream(containers)
                .filter(Objects::nonNull)
                .forEach(DockerKeycloakDistribution::stop);
    }

    @Override
    public String getBaseUrl() {
        return LoadBalancer.HOSTNAME;
    }

    @Override
    public String getManagementBaseUrl() {
        return getManagementBaseUrl(0);
    }

    public int getBasePort(int index) {
        return containers[index].getMappedPort(REQUEST_PORT);
    }

    public String getBaseUrl(int index) {
        return "http://localhost:%d".formatted(getBasePort(index));
    }

    public String getManagementBaseUrl(int index) {
        return "http://localhost:%d".formatted(containers[index].getMappedPort(MANAGEMENT_PORT));
    }

    /**
     * @return {@code true} if each node forms its own cluster.
     */
    public boolean isStateless() {
        return stateless;
    }

    public int clusterSize() {
        return containers.length;
    }

    public boolean isNodeRunning(int index) {
        return containers[index] != null && containers[index].isRunning();
    }

    public void stopNode(int index) {
        containers[index].stopNode();
    }

    public void startNode(int index) {
        if (!containers[index].isRunning()) {
            int expectedMembers = expectedClusterMembersAfterStart(index);
            var reunionLatch = new CountdownLatchLoggingConsumer(1, String.format(CLUSTER_VIEW_REGEX, expectedMembers));
            configureLogConsumers(containers[index], index, reunionLatch);
            containers[index].recreateContainer();
            try {
                long perLatchTimeout = (long) Math.max(1, expectedMembers) * DockerKeycloakDistribution.STARTUP_TIMEOUT_SECONDS;
                reunionLatch.await(perLatchTimeout, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new RuntimeException(e);
            } catch (TimeoutException e) {
                throw new RuntimeException("Node %d failed to rejoin the cluster".formatted(index), e);
            }
            ReadinessProbe.waitUntilNodeReady(this::getBaseUrl, index, startTimeout);
            if (loadBalancer != null) {
                loadBalancer.refreshNode(index);
            }
        }
    }

    /**
     * When several nodes are down, restart them one-by-one: wait only for currently running members
     * plus the node being started, not the full configured cluster size.
     */
    private int expectedClusterMembersAfterStart(int index) {
        if (stateless) {
            return 1;
        }
        int runningOthers = 0;
        for (int i = 0; i < containers.length; i++) {
            if (i != index && isNodeRunning(i)) {
                runningOthers++;
            }
        }
        return runningOthers + 1;
    }

    public LoadBalancer getLoadBalancer() {
        return loadBalancer;
    }

    private void configureNode(KeycloakServerConfigBuilder configBuilder, int id) {
        // SPI option works for mixed-version (pre-26.8) images; first-class option is required for
        // validation when feature 'stateless' is enabled on current builds.
        configBuilder.spiOption("cache-embedded", "default", "node-name", "node" + (id + 1));
        if (stateless) {
            configBuilder.option("cache-embedded-cluster-name", "cluster-" + id);
        }
    }

    private static void configureCacheOwners(KeycloakServerConfigBuilder configBuilder) {
        int sessionOwners = Integer.getInteger("session.cache.owners", 1);
        int offlineSessionOwners = Integer.getInteger("offline.session.cache.owners", sessionOwners);
        int loginFailureOwners = Integer.getInteger("login.failure.cache.owners", sessionOwners);

        setCacheOwners(configBuilder, InfinispanConnectionProvider.USER_SESSION_CACHE_NAME, sessionOwners);
        setCacheOwners(configBuilder, InfinispanConnectionProvider.CLIENT_SESSION_CACHE_NAME, sessionOwners);
        setCacheOwners(configBuilder, InfinispanConnectionProvider.AUTHENTICATION_SESSIONS_CACHE_NAME, sessionOwners);
        setCacheOwners(configBuilder, InfinispanConnectionProvider.OFFLINE_USER_SESSION_CACHE_NAME, offlineSessionOwners);
        setCacheOwners(configBuilder, InfinispanConnectionProvider.OFFLINE_CLIENT_SESSION_CACHE_NAME, offlineSessionOwners);
        setCacheOwners(configBuilder, InfinispanConnectionProvider.LOGIN_FAILURE_CACHE_NAME, loginFailureOwners);
    }

    private static void setCacheOwners(KeycloakServerConfigBuilder configBuilder, String cacheName, int owners) {
        String option = "spi-cache-embedded--default--"
                + CaseFormat.LOWER_CAMEL.to(CaseFormat.LOWER_HYPHEN, cacheName)
                + "-owners";
        configBuilder.option(option, Integer.toString(owners));
    }
}
