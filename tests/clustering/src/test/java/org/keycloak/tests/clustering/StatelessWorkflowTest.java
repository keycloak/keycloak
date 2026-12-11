package org.keycloak.tests.clustering;

import java.time.Duration;

import org.keycloak.common.Profile;
import org.keycloak.representations.workflows.WorkflowRepresentation;
import org.keycloak.representations.workflows.WorkflowStepRepresentation;
import org.keycloak.testframework.annotations.InjectLoadBalancer;
import org.keycloak.testframework.annotations.InjectRealm;
import org.keycloak.testframework.annotations.InjectTestDatabase;
import org.keycloak.testframework.annotations.InjectUser;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.clustering.LoadBalancer;
import org.keycloak.testframework.config.Config;
import org.keycloak.testframework.database.TestDatabase;
import org.keycloak.testframework.injection.LifeCycle;
import org.keycloak.testframework.oauth.OAuthClient;
import org.keycloak.testframework.oauth.annotations.InjectOAuthClient;
import org.keycloak.testframework.realm.ManagedRealm;
import org.keycloak.testframework.realm.ManagedUser;
import org.keycloak.testframework.realm.UserBuilder;
import org.keycloak.testframework.realm.UserConfig;
import org.keycloak.testframework.server.ClusteredKeycloakServer;
import org.keycloak.testframework.server.KeycloakServerConfig;
import org.keycloak.testframework.server.KeycloakServerConfigBuilder;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.condition.EnabledIf;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@KeycloakIntegrationTest(config = StatelessWorkflowTest.WorkflowServerConfig.class)
@EnabledIf("isStatelessSnapshotCluster")
public class StatelessWorkflowTest {

    @InjectRealm(lifecycle = LifeCycle.METHOD)
    ManagedRealm realm;

    @InjectUser(config = WorkflowUserConfig.class, lifecycle = LifeCycle.METHOD)
    ManagedUser user;

    @InjectLoadBalancer
    LoadBalancer loadBalancer;

    @InjectOAuthClient(lifecycle = LifeCycle.METHOD)
    OAuthClient oauth;

    @InjectTestDatabase(lifecycle = LifeCycle.CLASS)
    TestDatabase database;

    static boolean isStatelessSnapshotCluster() {
        return Config.get("kc.test.server.stateless", false, Boolean.class)
                && ClusteredKeycloakServer.SNAPSHOT_IMAGE.equals(
                        Config.get("kc.test.server.images", ClusteredKeycloakServer.SNAPSHOT_IMAGE, String.class));
    }

    @AfterEach
    void resetLoadBalancer() {
        loadBalancer.node(0);
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 1})
    void workflowActivatesAndRestartsAcrossClusters(int activationNode) {
        try (var response = realm.admin().workflows().create(WorkflowRepresentation.withName("Activity tracking")
                .onEvent("user-authenticated")
                .concurrency().restartInProgress("true")
                .withSteps(WorkflowStepRepresentation.create().of("set-user-attribute")
                        .withConfig("activity", "tracked").after(Duration.ofDays(1)).build())
                .build())) {
            assertEquals(201, response.getStatus());
        }

        loadBalancer.node(activationNode);
        assertTrue(oauth.doPasswordGrantRequest(user.getUsername(), user.getPassword()).isSuccess());
        long activatedAt = scheduledAt();

        loadBalancer.node(1);
        assertTrue(oauth.doPasswordGrantRequest(user.getUsername(), user.getPassword()).isSuccess());
        assertTrue(scheduledAt() > activatedAt, "The workflow should be rescheduled by the secondary cluster");
    }

    private long scheduledAt() {
        var workflows = realm.admin().workflows().getScheduledWorkflows(user.getId());
        assertEquals(1, workflows.size(), "The user should have one scheduled workflow");
        return workflows.getFirst().getSteps().getFirst().getScheduledAt();
    }

    public static class WorkflowUserConfig implements UserConfig {
        @Override
        public UserBuilder configure(UserBuilder user) {
            return user.username("workflow-user").name("Workflow", "User")
                    .email("workflow-user@example.com").password("password");
        }
    }

    public static class WorkflowServerConfig implements KeycloakServerConfig {
        @Override
        public KeycloakServerConfigBuilder configure(KeycloakServerConfigBuilder config) {
            return config.features(Profile.Feature.WORKFLOWS).option("spi-workflow--default--executor-blocking", "true");
        }
    }
}
