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

package org.keycloak.tests.workflow;

import java.io.IOException;
import java.io.Serializable;
import java.time.Duration;
import java.util.List;

import jakarta.ws.rs.ForbiddenException;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.client.Client;
import jakarta.ws.rs.client.Entity;
import jakarta.ws.rs.client.WebTarget;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.Response.Status;

import org.keycloak.admin.client.Keycloak;
import org.keycloak.admin.client.resource.BearerAuthFilter;
import org.keycloak.admin.client.resource.RealmResource;
import org.keycloak.admin.client.resource.WorkflowResource;
import org.keycloak.admin.client.resource.WorkflowsResource;
import org.keycloak.events.admin.OperationType;
import org.keycloak.models.Constants;
import org.keycloak.models.workflow.DeleteUserStepProviderFactory;
import org.keycloak.models.workflow.DisableUserStepProviderFactory;
import org.keycloak.models.workflow.NotifyUserStepProviderFactory;
import org.keycloak.models.workflow.ResourceType;
import org.keycloak.models.workflow.RestartWorkflowStepProviderFactory;
import org.keycloak.models.workflow.SetUserAttributeStepProviderFactory;
import org.keycloak.models.workflow.WorkflowProvider;
import org.keycloak.models.workflow.WorkflowStateProvider;
import org.keycloak.models.workflow.WorkflowStateProvider.ScheduledStep;
import org.keycloak.models.workflow.client.DisableClientStepProviderFactory;
import org.keycloak.models.workflow.conditions.IdentityProviderWorkflowConditionFactory;
import org.keycloak.models.workflow.conditions.RoleWorkflowConditionFactory;
import org.keycloak.models.workflow.events.UserAuthenticatedWorkflowEventFactory;
import org.keycloak.models.workflow.events.UserCreatedWorkflowEventFactory;
import org.keycloak.representations.idm.AdminEventRepresentation;
import org.keycloak.representations.idm.ClientRepresentation;
import org.keycloak.representations.idm.ComponentRepresentation;
import org.keycloak.representations.idm.ErrorRepresentation;
import org.keycloak.representations.idm.RealmRepresentation;
import org.keycloak.representations.workflows.StepExecutionStatus;
import org.keycloak.representations.workflows.WorkflowRepresentation;
import org.keycloak.representations.workflows.WorkflowStepRepresentation;
import org.keycloak.testframework.admin.AdminClientFactory;
import org.keycloak.testframework.annotations.InjectAdminClient;
import org.keycloak.testframework.annotations.InjectAdminClientFactory;
import org.keycloak.testframework.annotations.InjectAdminEvents;
import org.keycloak.testframework.annotations.InjectKeycloakUrls;
import org.keycloak.testframework.annotations.InjectUser;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.events.AdminEventAssertion;
import org.keycloak.testframework.events.AdminEvents;
import org.keycloak.testframework.injection.LifeCycle;
import org.keycloak.testframework.mail.MailServer;
import org.keycloak.testframework.mail.annotations.InjectMailServer;
import org.keycloak.testframework.realm.ManagedUser;
import org.keycloak.testframework.realm.UserBuilder;
import org.keycloak.testframework.realm.UserConfig;
import org.keycloak.testframework.remote.providers.runonserver.RunOnServer;
import org.keycloak.testframework.server.KeycloakUrls;
import org.keycloak.testframework.util.ApiUtil;
import org.keycloak.tests.suites.DatabaseTest;
import org.keycloak.tests.workflow.config.WorkflowsBlockingServerConfig;

import com.fasterxml.jackson.annotation.JsonInclude.Include;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.dataformat.yaml.YAMLMapper;
import com.fasterxml.jackson.jakarta.rs.yaml.JacksonYAMLProvider;
import com.fasterxml.jackson.jakarta.rs.yaml.YAMLMediaTypes;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.greaterThan;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tests CRUD operations on workflows through the API.
 */
@KeycloakIntegrationTest(config = WorkflowsBlockingServerConfig.class)
public class WorkflowManagementTest extends AbstractWorkflowTest {

    @InjectUser(ref = "alice", config = DefaultUserConfig.class, lifecycle = LifeCycle.METHOD, realmRef = DEFAULT_REALM_NAME)
    private ManagedUser userAlice;

    @InjectAdminEvents(realmRef = DEFAULT_REALM_NAME)
    private AdminEvents adminEvents;

    @InjectMailServer
    private MailServer mailServer;

    @InjectKeycloakUrls
    KeycloakUrls keycloakUrls;

    @InjectAdminClient(ref = "managed", realmRef = "managedRealm")
    Keycloak adminClient;

    @InjectAdminClient(mode = InjectAdminClient.Mode.BOOTSTRAP, realmRef = DEFAULT_REALM_NAME)
    Keycloak bootstrapAdmin;

    @InjectAdminClientFactory
    AdminClientFactory adminClientFactory;

    @ParameterizedTest
    @CsvSource({
            "master, view-realm, true",
            "default, view-realm, true",
            "master, view-users, false",
            "default, view-users, false"
    })
    public void testWorkflowReadPermissions(String realmName, String role, boolean canRead) {
        RealmResource realm = bootstrapAdmin.realm(realmName.equals("default") ? managedRealm.getName() : realmName);
        String username = "workflow-reader";
        String userId;
        try (Response response = realm.users().create(UserBuilder.create().username(username).password("password")
                .name("Workflow", "Reader").email("workflow-reader@example.org").emailVerified(true).build())) {
            userId = ApiUtil.getCreatedId(response);
        }
        try {
            String managementClient = realmName.equals("master") ? "master-realm" : Constants.REALM_MANAGEMENT_CLIENT_ID;
            String clientId = realm.clients().findByClientId(managementClient).get(0).getId();
            realm.users().get(userId).roles().clientLevel(clientId)
                    .add(List.of(realm.clients().get(clientId).roles().get(role).toRepresentation()));
            ApiUtil.addAdminApiClientScope(realm, Constants.ADMIN_CLI_CLIENT_ID);
            Keycloak reader = adminClientFactory.create()
                    .realm(realm.toRepresentation().getRealm())
                    .clientId(Constants.ADMIN_CLI_CLIENT_ID)
                    .username(username)
                    .password("password")
                    .autoClose()
                    .build();
            WorkflowRepresentation definition = WorkflowRepresentation.withName("read-permissions")
                    .withSteps(WorkflowStepRepresentation.create().of(DisableUserStepProviderFactory.ID)
                            .after(Duration.ofDays(10)).build())
                    .build();
            String workflowId;
            try (Response response = realm.workflows().create(definition)) {
                workflowId = ApiUtil.getCreatedId(response);
            }
            try {
                realm.workflows().workflow(workflowId).activate(ResourceType.USERS.name(), userId);
                WorkflowsResource workflows = reader.realm(realm.toRepresentation().getRealm()).workflows();
                WorkflowResource workflow = workflows.workflow(workflowId);
                if (canRead) {
                    assertTrue(workflows.list().stream().anyMatch(w -> workflowId.equals(w.getId())));
                    WorkflowRepresentation actual = workflow.toRepresentation();
                    assertEquals("read-permissions", actual.getName());
                    assertEquals(DisableUserStepProviderFactory.ID, actual.getSteps().get(0).getUses());
                    assertTrue(workflows.getScheduledWorkflows(userId).stream().anyMatch(w -> workflowId.equals(w.getId())));
                } else {
                    assertThrows(ForbiddenException.class, workflows::list);
                    assertThrows(ForbiddenException.class, workflow::toRepresentation);
                    assertThrows(ForbiddenException.class, () -> workflows.getScheduledWorkflows(userId));
                }
                try (Response response = workflows.create(definition)) {
                    assertEquals(Status.FORBIDDEN.getStatusCode(), response.getStatus());
                }
                try (Response response = workflow.update(definition)) {
                    assertEquals(Status.FORBIDDEN.getStatusCode(), response.getStatus());
                }
                try (Response response = workflow.delete()) {
                    assertEquals(Status.FORBIDDEN.getStatusCode(), response.getStatus());
                }
                assertThrows(ForbiddenException.class, () -> workflow.activate(ResourceType.USERS.name(), userId));
                assertThrows(ForbiddenException.class, () -> workflow.deactivate(ResourceType.USERS.name(), userId));
                String stepId = realm.workflows().workflow(workflowId).toRepresentation().getSteps().get(0).getId();
                try (Response response = workflows.migrate(stepId, stepId)) {
                    assertEquals(Status.FORBIDDEN.getStatusCode(), response.getStatus());
                }
            } finally {
                realm.workflows().workflow(workflowId).delete().close();
            }
        } finally {
            realm.users().delete(userId).close();
        }
    }

    @Test
    public void testCreate() {
        WorkflowRepresentation expectedWorkflow = WorkflowRepresentation.withName("myworkflow")
                .onEvent(UserCreatedWorkflowEventFactory.ID)
                .withSteps(
                        WorkflowStepRepresentation.create().of(NotifyUserStepProviderFactory.ID)
                                .after(Duration.ofDays(5))
                                .build(),
                        WorkflowStepRepresentation.create().of(DisableUserStepProviderFactory.ID)
                                .after(Duration.ofDays(5))
                                .build()
                ).build();

        WorkflowsResource workflows = managedRealm.admin().workflows();

        try (Response response = workflows.create(expectedWorkflow)) {
            assertThat(response.getStatus(), is(Response.Status.CREATED.getStatusCode()));
        }

        List<WorkflowRepresentation> actualWorkflows = workflows.list();
        assertThat(actualWorkflows, hasSize(1));

        assertThat(actualWorkflows.get(0).getSteps(), hasSize(2));
        assertThat(actualWorkflows.get(0).getSteps().get(0).getUses(), is(NotifyUserStepProviderFactory.ID));
        assertThat(actualWorkflows.get(0).getSteps().get(1).getUses(), is(DisableUserStepProviderFactory.ID));
        assertThat(actualWorkflows.get(0).getState(), is(nullValue()));
    }

    @Test
    public void testCreateUsingYaml() throws IOException {
        YAMLMapper yamlMapper = YAMLMapper.builder().serializationInclusion(Include.NON_NULL).build();
        WorkflowRepresentation expected = WorkflowRepresentation.withName("test")
                .withSteps(
                        WorkflowStepRepresentation.create().of(NotifyUserStepProviderFactory.ID)
                                .after(Duration.ofDays(5))
                                .build(),
                        WorkflowStepRepresentation.create().of(DisableUserStepProviderFactory.ID)
                                .after(Duration.ofDays(5))
                                .build()
                ).build();

        try (Client httpClient = Keycloak.getClientProvider().newRestEasyClient(null, null, true)) {
            httpClient.register(JacksonYAMLProvider.class);
            WebTarget workflowsApi = httpClient.target(keycloakUrls.getBaseUrl().toString())
                    .path("admin")
                    .path("realms")
                    .path(managedRealm.getName())
                    .path("workflows")
                    .register(new BearerAuthFilter(adminClient.tokenManager()));

            String workflowId;
            try (Response response = workflowsApi.request().post(Entity.entity(yamlMapper.writeValueAsString(expected),
                    YAMLMediaTypes.APPLICATION_JACKSON_YAML))) {
                assertEquals(Status.CREATED.getStatusCode(), response.getStatus());
                workflowId = ApiUtil.getCreatedId(response);
            }

            try (Response response = workflowsApi.request().accept(YAMLMediaTypes.APPLICATION_JACKSON_YAML).get()) {
                assertEquals(Status.OK.getStatusCode(), response.getStatus());
                List<WorkflowRepresentation> workflows = yamlMapper.readValue(response.readEntity(String.class),
                        new TypeReference<>() {
                        });
                assertFalse(workflows.isEmpty());
                expected = workflows.get(0);
            }

            try (Response response = workflowsApi.path(workflowId).request()
                    .accept(YAMLMediaTypes.APPLICATION_JACKSON_YAML).get()) {
                assertEquals(Status.OK.getStatusCode(), response.getStatus());
                WorkflowRepresentation actual = yamlMapper.readValue(response.readEntity(String.class), WorkflowRepresentation.class);
                assertEquals(expected.getName(), actual.getName());
            }

            try (Response response = workflowsApi.path(workflowId).request()
                    .put(Entity.entity(yamlMapper.writeValueAsString(expected), YAMLMediaTypes.APPLICATION_JACKSON_YAML))) {
                assertEquals(Status.NO_CONTENT.getStatusCode(), response.getStatus());
            }
        }
    }

    @Test
    public void testCreateWithNoConditions() {
        WorkflowRepresentation expectedWorkflow = WorkflowRepresentation.withName("myworkflow")
                .withSteps(
                        WorkflowStepRepresentation.create().of(NotifyUserStepProviderFactory.ID)
                                .after(Duration.ofDays(5))
                                .build(),
                        WorkflowStepRepresentation.create().of(DisableUserStepProviderFactory.ID)
                                .after(Duration.ofDays(5))
                                .build()
                ).build();

        expectedWorkflow.setConditions(null);

        try (Response response = managedRealm.admin().workflows().create(expectedWorkflow)) {
            assertThat(response.getStatus(), is(Response.Status.CREATED.getStatusCode()));
        }

        List<WorkflowRepresentation> workflows = managedRealm.admin().workflows().list();
        assertThat(workflows, hasSize(1));
        WorkflowRepresentation workflow = workflows.get(0);
        assertThat(workflow.getSteps(), hasSize(2));
        assertThat(workflow.getSteps().get(0).getUses(), is(NotifyUserStepProviderFactory.ID));
        assertThat(workflow.getSteps().get(1).getUses(), is(DisableUserStepProviderFactory.ID));
    }

    @Test
    public void testCreateWithNoWorkflowSetDefaultWorkflow() {
        WorkflowRepresentation expectedWorkflow = WorkflowRepresentation.withName("default-workflow")
                .withSteps(
                        WorkflowStepRepresentation.create().of(NotifyUserStepProviderFactory.ID)
                                .after(Duration.ofDays(5))
                                .build(),
                        WorkflowStepRepresentation.create().of(DisableUserStepProviderFactory.ID)
                                .after(Duration.ofDays(5))
                                .build()
                ).build();

        expectedWorkflow.setConditions(null);

        try (Response response = managedRealm.admin().workflows().create(expectedWorkflow)) {
            assertThat(response.getStatus(), is(Response.Status.CREATED.getStatusCode()));
        }

        assertEquals(1, managedRealm.admin().workflows().list().size());
    }

    @Test
    public void testFailCreateWorkflowWithNegativeTime() {
        WorkflowRepresentation workflow = WorkflowRepresentation.withName("myworkflow")
                .onEvent(UserCreatedWorkflowEventFactory.ID)
                .withSteps(
                        WorkflowStepRepresentation.create().of(SetUserAttributeStepProviderFactory.ID)
                                .after(Duration.ofDays(-5))
                                .withConfig("key", "value")
                                .build())
                .build();
        try (Response response = managedRealm.admin().workflows().create(workflow)) {
            assertThat(response.getStatus(), is(Response.Status.BAD_REQUEST.getStatusCode()));
            ErrorRepresentation error = response.readEntity(ErrorRepresentation.class);
            assertThat(error.getErrorMessage(), equalTo("Step 'after' configuration cannot be negative."));
        }
    }

    @Test
    public void testFailCreateWorkflowWithDuplicateName() {
        // create first workflow
        managedRealm.admin().workflows().create(WorkflowRepresentation.withName("myworkflow")
                .onEvent(UserCreatedWorkflowEventFactory.ID)
                .withSteps(
                        WorkflowStepRepresentation.create().of(SetUserAttributeStepProviderFactory.ID)
                                .after(Duration.ofDays(5))
                                .withConfig("key", "value")
                                .build())
                .build()).close();

        // try to create second workflow with same name
        try (Response response = managedRealm.admin().workflows().create(WorkflowRepresentation.withName("myworkflow")
                .onEvent(UserAuthenticatedWorkflowEventFactory.ID)
                .withSteps(
                        WorkflowStepRepresentation.create().of(DisableUserStepProviderFactory.ID)
                                .after(Duration.ofDays(10))
                                .build())
                .build())) {
            assertThat(response.getStatus(), is(Response.Status.BAD_REQUEST.getStatusCode()));
            ErrorRepresentation error = response.readEntity(ErrorRepresentation.class);
            assertThat(error.getErrorMessage(), equalTo("Workflow name must be unique. A workflow with name 'myworkflow' already exists."));
        }

    }

    @Test
    public void testDelete() {
        WorkflowsResource workflows = managedRealm.admin().workflows();

        String workflowId;
        try (Response response = workflows.create(WorkflowRepresentation.withName("myworkflow")
                .onEvent(UserCreatedWorkflowEventFactory.ID)
                .withSteps(
                        WorkflowStepRepresentation.create().of(NotifyUserStepProviderFactory.ID)
                                .after(Duration.ofDays(5))
                                .build(),
                        WorkflowStepRepresentation.create().of(RestartWorkflowStepProviderFactory.ID)
                                .build())
                .build())) {
            workflowId = ApiUtil.getCreatedId(response);
        }

        workflows.create(WorkflowRepresentation.withName("another-workflow")
                .onEvent(UserAuthenticatedWorkflowEventFactory.ID)
                .withSteps(
                        WorkflowStepRepresentation.create().of(NotifyUserStepProviderFactory.ID)
                                .after(Duration.ofDays(5))
                                .build(),
                        WorkflowStepRepresentation.create().of(RestartWorkflowStepProviderFactory.ID)
                                .build()
                ).build()).close();

        // create a new user - should bind the user to the first workflow.
        String userId;
        try(Response response = managedRealm.admin().users().create(UserBuilder.create().username("testuser")
                .email("testuser@example.com").build())) {
            userId = ApiUtil.getCreatedId(response);
        }

        runOnServer.run((RunOnServer) session -> {
            // the workflow state table should have a scheduled step for the user in the first workflow
            WorkflowStateProvider stateProvider = session.getKeycloakSessionFactory().getProviderFactory(WorkflowStateProvider.class).create(session);
            List<ScheduledStep> steps = stateProvider.getScheduledStepsByWorkflow(workflowId).toList();
            assertThat(steps, hasSize(1));
            assertThat(steps.get(0).resourceId(), is(userId));
        });

        // delete the first workflow - should also delete all scheduled steps
        workflows.workflow(workflowId).delete().close();
        List<WorkflowRepresentation> availableWorkflows = workflows.list();
        assertThat(availableWorkflows, hasSize(1));
        assertThat(availableWorkflows.get(0).getName(), equalTo("another-workflow"));

        runOnServer.run((RunOnServer) session -> {
            // the workflow state table should have no scheduled steps for the deleted workflow
            WorkflowStateProvider stateProvider = session.getKeycloakSessionFactory().getProviderFactory(WorkflowStateProvider.class).create(session);
            List<ScheduledStep> steps = stateProvider.getScheduledStepsByWorkflow(workflowId).toList();
            assertTrue(steps.isEmpty());
        });
    }

    @Test
    public void testUpdateWorkflowWithNoScheduledSteps() {
        WorkflowRepresentation workflowRep = WorkflowRepresentation.withName("test-workflow")
                .withSteps(
                        WorkflowStepRepresentation.create().of(NotifyUserStepProviderFactory.ID)
                                .after(Duration.ofDays(5))
                                .build(),
                        WorkflowStepRepresentation.create().of(DisableUserStepProviderFactory.ID)
                                .after(Duration.ofDays(10))
                                .build()
                ).build();

        WorkflowsResource workflows = managedRealm.admin().workflows();

        try (Response response = workflows.create(workflowRep)) {
            assertThat(response.getStatus(), is(Response.Status.CREATED.getStatusCode()));
        }

        List<WorkflowRepresentation> actualWorkflows = workflows.list();
        assertThat(actualWorkflows, hasSize(1));
        WorkflowRepresentation workflow = actualWorkflows.get(0);
        assertThat(workflow.getName(), is("test-workflow"));

        // while the workflow has no scheduled steps - i.e. no resource is currently going through the workflow - we can update any property
        workflow.setName("changed");
        workflow.setConditions(IdentityProviderWorkflowConditionFactory.ID + "(someidp)");
        workflow.setOn("user-authenticated");

        managedRealm.admin().workflows().workflow(workflow.getId()).update(workflow).close();
        workflow = workflows.workflow(workflow.getId()).toRepresentation();
        assertThat(workflow.getName(), is("changed"));
        assertThat(workflow.getOn(), is("user-authenticated"));
        assertThat(workflow.getConditions(), is(IdentityProviderWorkflowConditionFactory.ID + "(someidp)"));

        // even adding or removing steps should be allowed
        WorkflowStepRepresentation newStep = WorkflowStepRepresentation.create().of(DeleteUserStepProviderFactory.ID)
                .after(Duration.ofDays(10))
                .build();
        workflow.getSteps().remove(1); // remove the disable step
        workflow.getSteps().get(0).getConfig().putSingle("custom_message", "Your account will be disabled"); // change the notify step config
        workflow.getSteps().add(newStep);  // add a new delete step

        managedRealm.admin().workflows().workflow(workflow.getId()).update(workflow).close();
        workflow = workflows.workflow(workflow.getId()).toRepresentation();
        assertThat(workflow.getSteps(), hasSize(2));
        assertThat(workflow.getSteps().get(0).getUses(), is(NotifyUserStepProviderFactory.ID));
        assertThat(workflow.getSteps().get(0).getConfig().getFirst("custom_message"), is("Your account will be disabled"));
        assertThat(workflow.getSteps().get(1).getUses(), is(DeleteUserStepProviderFactory.ID));
    }

    @Test
    public void testUpdateWorkflowWithScheduledSteps() {
        WorkflowRepresentation expectedWorkflows = WorkflowRepresentation.withName("test-workflow")
                .withSteps(
                        WorkflowStepRepresentation.create().of(NotifyUserStepProviderFactory.ID)
                                .after(Duration.ofDays(5))
                                .build(),
                        WorkflowStepRepresentation.create().of(DisableUserStepProviderFactory.ID)
                                .after(Duration.ofDays(10))
                                .build()
                ).build();

        WorkflowsResource workflows = managedRealm.admin().workflows();

        String workflowId;
        try (Response response = workflows.create(expectedWorkflows)) {
            assertThat(response.getStatus(), is(Response.Status.CREATED.getStatusCode()));
            workflowId = ApiUtil.getCreatedId(response);
        }

        // bind the workflow to a resource, so it schedules the first step
        managedRealm.admin().workflows().workflow(workflowId).activate(ResourceType.USERS.name(), userAlice.getId());

        // when a scheduled step exists, we cannot change the 'on' event, nor the number or order of steps. Individual step config can still be updated, except for the 'uses'.
        WorkflowRepresentation workflow = managedRealm.admin().workflows().workflow(workflowId).toRepresentation();
        workflow.setName("changed");
        workflow.setConditions(IdentityProviderWorkflowConditionFactory.ID + "(someidp)");
        workflow.getSteps().get(0).getConfig().putSingle("custom_message", "Your account will be disabled"); // modify one of the steps config

        managedRealm.admin().workflows().workflow(workflow.getId()).update(workflow).close();
        workflow = workflows.workflow(workflow.getId()).toRepresentation();
        assertThat(workflow.getName(), is("changed"));
        assertThat(workflow.getConditions(), is(IdentityProviderWorkflowConditionFactory.ID + "(someidp)"));
        assertThat(workflow.getSteps().get(0).getConfig().getFirst("custom_message"), is("Your account will be disabled"));

        // now let's try to update the 'on' event - should fail
        workflow.setOn("user-logged-in");
        try (Response response = workflows.workflow(workflow.getId()).update(workflow)) {
            assertThat(response.getStatus(), is(Response.Status.BAD_REQUEST.getStatusCode()));
        }

        // restore the 'on' value, but try removing a step
        workflow.setOn(null);
        WorkflowStepRepresentation removedStep = workflow.getSteps().remove(1); // remove disable step
        try (Response response = workflows.workflow(workflow.getId()).update(workflow)) {
            assertThat(response.getStatus(), is(Response.Status.BAD_REQUEST.getStatusCode()));
        }

        // restore the step, but invert the order of the steps
        workflow.getSteps().add(0, removedStep);
        try (Response response = workflows.workflow(workflow.getId()).update(workflow)) {
            assertThat(response.getStatus(), is(Response.Status.BAD_REQUEST.getStatusCode()));
        }

        // restore the original order, but try changing the 'uses' of one step (i.e. replace it with something else)
        workflow.getSteps().remove(0); // this will put notify back as the first step.
        WorkflowStepRepresentation newStep = WorkflowStepRepresentation.create().of(DeleteUserStepProviderFactory.ID)
                .after(Duration.ofDays(10))
                .build();
        workflow.getSteps().add(newStep); // we've added a delete step in the place of the disable step, with same config
        try (Response response = workflows.workflow(workflow.getId()).update(workflow)) {
            assertThat(response.getStatus(), is(Response.Status.BAD_REQUEST.getStatusCode()));
        }
    }

    @Test
    public void testUpdateWorkflowConditionsCancelsExecutionForAffectedResources() {
        WorkflowRepresentation expectedWorkflows = WorkflowRepresentation.withName("test-workflow")
                .withSteps(
                        WorkflowStepRepresentation.create().of(DisableUserStepProviderFactory.ID)
                                .after(Duration.ofDays(5))
                                .build()
                ).build();

        WorkflowsResource workflows = managedRealm.admin().workflows();

        String workflowId;
        try (Response response = workflows.create(expectedWorkflows)) {
            assertThat(response.getStatus(), is(Response.Status.CREATED.getStatusCode()));
            workflowId = ApiUtil.getCreatedId(response);
        }

        // bind the workflow to a resource, so it schedules the first step
        managedRealm.admin().workflows().workflow(workflowId).activate(ResourceType.USERS.name(), userAlice.getId());

        // check step has been scheduled for the user
        List<WorkflowRepresentation> scheduledSteps = managedRealm.admin().workflows().getScheduledWorkflows(userAlice.getId());
        assertThat("A step should have been scheduled for the user " + userAlice.getUsername(), scheduledSteps, hasSize(1));

        // now update the workflow to add a condition that will make the user no longer eligible
        WorkflowRepresentation workflow = managedRealm.admin().workflows().workflow(workflowId).toRepresentation();
        workflow.setConditions(RoleWorkflowConditionFactory.ID + "(realm-management/realm-admin)");
        managedRealm.admin().workflows().workflow(workflowId).update(workflow).close();

        // simulate running the step - user should no longer be eligible, so the step should be cancelled
        runScheduledSteps(Duration.ofDays(6));

        // check the user is still enabled and no scheduled steps exist
        scheduledSteps = managedRealm.admin().workflows().getScheduledWorkflows(userAlice.getId());
        assertThat(scheduledSteps, empty());

    }

    @Test
    public void testUpdateWorkflowNoIdInRepresentation() {
        WorkflowRepresentation expectedWorkflows = WorkflowRepresentation.withName("test-workflow")
                .withSteps(
                        WorkflowStepRepresentation.create().of(DisableUserStepProviderFactory.ID)
                                .after(Duration.ofDays(5))
                                .build()
                ).build();

        WorkflowsResource workflows = managedRealm.admin().workflows();

        String workflowId;
        try (Response response = workflows.create(expectedWorkflows)) {
            assertThat(response.getStatus(), is(Response.Status.CREATED.getStatusCode()));
            workflowId = ApiUtil.getCreatedId(response);
        }

        WorkflowResource workflow = managedRealm.admin().workflows().workflow(workflowId);
        WorkflowRepresentation rep = workflow.toRepresentation();
        rep.setId(null);
        rep.setConditions(RoleWorkflowConditionFactory.ID + "(realm-management/realm-admin)");
        try (Response response = workflow.update(rep)) {
            assertThat(response.getStatus(), is(Status.NO_CONTENT.getStatusCode()));
        }
    }

    @Test
    public void testSearch() {
        // create a few workflows with different names
        String[] workflowNames = {"alpha-workflow", "beta-workflow", "gamma-workflow", "delta-workflow"};
        for (String name : workflowNames) {
            managedRealm.admin().workflows().create(WorkflowRepresentation.withName(name)
                    .onEvent(UserCreatedWorkflowEventFactory.ID)
                    .withSteps(
                            WorkflowStepRepresentation.create().of(NotifyUserStepProviderFactory.ID)
                                    .after(Duration.ofDays(5))
                                    .build()
                    ).build()).close();
        }

        // use the API to search for workflows by name, both partial and exact matches
        WorkflowsResource workflows = managedRealm.admin().workflows();
        List<WorkflowRepresentation> representations = workflows.list("alpha", false, null, null);
        assertThat(representations, hasSize(1));
        assertThat(representations.get(0).getName(), is("alpha-workflow"));

        representations = workflows.list("workflow", false, null, null);
        assertThat(representations, hasSize(4));
        representations = workflows.list("beta-workflow", true, null, null);
        assertThat(representations, hasSize(1));
        assertThat(representations.get(0).getName(), is("beta-workflow"));
        representations = workflows.list("nonexistent", false, null, null);
        assertThat(representations, hasSize(0));

        // test pagination parameters
        representations = workflows.list(null, null, 1, 2);
        assertThat(representations, hasSize(2));
        // returned workflows should be ordered by name
        assertThat(representations.get(0).getName(), is("beta-workflow"));
        assertThat(representations.get(1).getName(), is("delta-workflow"));

        representations = workflows.list("gamma", false, 0, 10);
        assertThat(representations, hasSize(1));
        assertThat(representations.get(0).getName(), is("gamma-workflow"));
    }

    @Test
    public void testGetActiveWorkflowsForResource() {
        // create a few of simple workflows
        String[] workflowNames = {"workflow-one", "workflow-two", "workflow-three", "workflow-four"};
        for (String name : workflowNames) {

            String workflowId;
            try (Response response =
                         managedRealm.admin().workflows().create(WorkflowRepresentation.withName(name)
                                 .withSteps(
                                         WorkflowStepRepresentation.create().of(SetUserAttributeStepProviderFactory.ID)
                                                 .withConfig("key", "value")
                                                 .after(Duration.ofDays(5))
                                                 .build(),
                                         WorkflowStepRepresentation.create().of(SetUserAttributeStepProviderFactory.ID)
                                                 .withConfig("another-key", "another-value")
                                                 .build(),
                                         WorkflowStepRepresentation.create().of(DisableUserStepProviderFactory.ID)
                                                 .after(Duration.ofDays(15))
                                                 .build()
                                 ).build())) {
                workflowId = ApiUtil.getCreatedId(response);
            }

            // bind all workflows, except the second one, to user alice
            if (!name.equals("workflow-two")) {
                managedRealm.admin().workflows().workflow(workflowId).activate(ResourceType.USERS.name(), userAlice.getId());
            }
        }

        // use the API to fetch the active workflows for the user
        List<WorkflowRepresentation> scheduledWorkflows = managedRealm.admin().workflows().getScheduledWorkflows(userAlice.getId());
        assertThat(scheduledWorkflows, hasSize(3));
        // assert that "workflow-two" is not among them
        assertTrue(scheduledWorkflows.stream().noneMatch(step -> step.getName().equals("workflow-two")));

        // assert that all workflows have the scheduledAt set to a positive value, and that the first and second steps are scheduled for the same time
        for (WorkflowRepresentation workflow : scheduledWorkflows) {
            assertThat(workflow.getSteps(), hasSize(3));
            assertThat(workflow.getSteps().get(0).getScheduledAt(), greaterThan(0L));
            assertThat(workflow.getSteps().get(1).getScheduledAt(), greaterThan(0L));
            assertThat(workflow.getSteps().get(0).getScheduledAt(), equalTo(workflow.getSteps().get(1).getScheduledAt()));
            // the third step have a scheduledAt higher than the previous two
            assertThat(workflow.getSteps().get(2).getScheduledAt(), greaterThan(workflow.getSteps().get(1).getScheduledAt()));
            // it should be precisely 15 days after the second step
            long expectedThirdStepScheduledAt = workflow.getSteps().get(1).getScheduledAt() + Duration.ofDays(15).toMillis();
            assertThat(workflow.getSteps().get(2).getScheduledAt(), is(expectedThirdStepScheduledAt));
            // all steps should be pending execution
            assertTrue(workflow.getSteps().stream().map(WorkflowStepRepresentation::getExecutionStatus)
                    .allMatch(status -> status == StepExecutionStatus.PENDING));
        }

        // advance time so that the first and second steps in each workflow run
        runScheduledSteps(Duration.ofDays(6));

        // fetch the active workflows again
        scheduledWorkflows = managedRealm.admin().workflows().getScheduledWorkflows(userAlice.getId());
        assertThat(scheduledWorkflows, hasSize(3));
        // now all first and second steps should be executed, while the third should be pending
        for (WorkflowRepresentation workflow : scheduledWorkflows) {
            assertThat(workflow.getSteps(), hasSize(3));
            assertThat(workflow.getSteps().get(0).getExecutionStatus(), is(StepExecutionStatus.COMPLETED));
            assertThat(workflow.getSteps().get(1).getExecutionStatus(), is(StepExecutionStatus.COMPLETED));
            assertThat(workflow.getSteps().get(2).getExecutionStatus(), is(StepExecutionStatus.PENDING));
        }
    }


    @Test
    public void testWorkflowManagementForbiddenThroughComponentAPI() {
        // create a workflow through the proper API
        WorkflowsResource workflows = managedRealm.admin().workflows();
        String workflowId;
        try (Response response = workflows.create(WorkflowRepresentation.withName("test-workflow")
                .onEvent(UserCreatedWorkflowEventFactory.ID)
                .withSteps(
                        WorkflowStepRepresentation.create().of(NotifyUserStepProviderFactory.ID)
                                .after(Duration.ofDays(5))
                                .build()
                ).build())) {
            assertThat(response.getStatus(), is(Status.CREATED.getStatusCode()));
            workflowId = ApiUtil.getCreatedId(response);
        }

        // workflow components should not be visible through the component API
        String wfId = workflowId;
        List<ComponentRepresentation> components = managedRealm.admin().components().query();
        assertThat(components.stream().anyMatch(c -> c.getId().equals(wfId)), is(false));

        // attempting to get a workflow component by ID should return 404
        assertThrows(NotFoundException.class,
                () -> managedRealm.admin().components().component(wfId).toRepresentation());

        // attempt to create a workflow component directly through the component API — should be forbidden
        ComponentRepresentation component = new ComponentRepresentation();
        component.setName("malicious-workflow");
        component.setProviderType(WorkflowProvider.class.getName());
        component.setProviderId("default");
        try (Response response = managedRealm.admin().components().add(component)) {
            assertThat(response.getStatus(), is(Status.FORBIDDEN.getStatusCode()));
        }

        // attempt to update an existing workflow through the component API — should be forbidden
        assertThrows(ForbiddenException.class,
                () -> managedRealm.admin().components().component(wfId).update(component));

        // attempt to delete an existing workflow through the component API — should be forbidden
        assertThrows(ForbiddenException.class,
                () -> managedRealm.admin().components().component(wfId).remove());

        // verify the workflow is still intact through the proper API
        WorkflowRepresentation workflow = workflows.workflow(workflowId).toRepresentation();
        assertThat(workflow.getName(), is("test-workflow"));
    }

    @Test
    public void testRealmRemovalOnlyDeletesOwnWorkflowState() {
        // create a workflow in the managed realm and activate it for a user
        WorkflowsResource workflowsRealmA = managedRealm.admin().workflows();
        String workflowIdA;
        try (Response response = workflowsRealmA.create(WorkflowRepresentation.withName("realm-a-workflow")
                .withSteps(
                        WorkflowStepRepresentation.create().of(DisableUserStepProviderFactory.ID)
                                .after(Duration.ofDays(5))
                                .build())
                .build())) {
            workflowIdA = ApiUtil.getCreatedId(response);
        }
        workflowsRealmA.workflow(workflowIdA).activate(ResourceType.USERS.name(), userAlice.getId());

        // verify state exists in managed realm
        final String wfIdA = workflowIdA;
        runOnServer.run((RunOnServer) session -> {
            WorkflowStateProvider stateProvider = session.getKeycloakSessionFactory()
                    .getProviderFactory(WorkflowStateProvider.class).create(session);
            List<ScheduledStep> steps = stateProvider.getScheduledStepsByWorkflow(wfIdA).toList();
            assertThat(steps, hasSize(1));
        });

        // create a second realm with its own workflow and workflow state
        RealmRepresentation realmBRep = new RealmRepresentation();
        realmBRep.setRealm("realm-b-test");
        realmBRep.setEnabled(true);
        bootstrapAdmin.realms().create(realmBRep);

        try {
            RealmResource realmB = bootstrapAdmin.realm("realm-b-test");

            String userIdB;
            try (Response response = realmB.users().create(UserBuilder.create()
                    .username("bob").email("bob@example.com").build())) {
                userIdB = ApiUtil.getCreatedId(response);
            }

            String workflowIdB;
            try (Response response = realmB.workflows().create(WorkflowRepresentation.withName("realm-b-workflow")
                    .withSteps(
                            WorkflowStepRepresentation.create().of(DisableUserStepProviderFactory.ID)
                                    .after(Duration.ofDays(5))
                                    .build())
                    .build())) {
                workflowIdB = ApiUtil.getCreatedId(response);
            }
            realmB.workflows().workflow(workflowIdB).activate(ResourceType.USERS.name(), userIdB);

            // verify state exists in both realms
            final String wfIdB = workflowIdB;
            runOnServer.run((RunOnServer) session -> {
                WorkflowStateProvider stateProvider = session.getKeycloakSessionFactory()
                        .getProviderFactory(WorkflowStateProvider.class).create(session);
                assertThat(stateProvider.getScheduledStepsByWorkflow(wfIdA).toList(), hasSize(1));
                assertThat(stateProvider.getScheduledStepsByWorkflow(wfIdB).toList(), hasSize(1));
            });

            // delete realm B — this should only remove realm B's workflow state
            bootstrapAdmin.realm("realm-b-test").remove();
        } catch (Exception e) {
            try { bootstrapAdmin.realm("realm-b-test").remove(); } catch (Exception ignored) {}
            throw e;
        }

        // verify realm A's workflow state is still intact
        runOnServer.run((RunOnServer) session -> {
            WorkflowStateProvider stateProvider = session.getKeycloakSessionFactory()
                    .getProviderFactory(WorkflowStateProvider.class).create(session);
            List<ScheduledStep> steps = stateProvider.getScheduledStepsByWorkflow(wfIdA).toList();
            assertThat("Workflow state for the surviving realm should not be affected by the removal of another realm",
                    steps, hasSize(1));
        });
    }

    /**
     * Sets up a workflow for alice in the managed realm, plus a second realm with a client whose id is
     * forced to collide with alice's user id and an unrelated control client, both with a pending
     * workflow step. Used to exercise realm-isolation of workflow state across a resource id collision.
     */
    private record CrossRealmCollisionFixture(String realmBName, String realmBId, String workflowIdA, String workflowIdB, String controlClientId) implements Serializable {}

    private CrossRealmCollisionFixture createCrossRealmCollisionFixture(String realmBName) {
        WorkflowsResource workflowsRealmA = managedRealm.admin().workflows();
        String workflowIdA;
        try (Response response = workflowsRealmA.create(WorkflowRepresentation.withName("realm-a-user-workflow")
                .withSteps(
                        WorkflowStepRepresentation.create().of(DisableUserStepProviderFactory.ID)
                                .after(Duration.ofDays(5))
                                .build())
                .build())) {
            workflowIdA = ApiUtil.getCreatedId(response);
        }
        workflowsRealmA.workflow(workflowIdA).activate(ResourceType.USERS.name(), userAlice.getId());

        RealmRepresentation realmBRep = new RealmRepresentation();
        realmBRep.setRealm(realmBName);
        realmBRep.setEnabled(true);
        bootstrapAdmin.realms().create(realmBRep);

        RealmResource realmB = bootstrapAdmin.realm(realmBName);
        String realmBId = realmB.toRepresentation().getId();

        ClientRepresentation collidingClient = new ClientRepresentation();
        collidingClient.setId(userAlice.getId());
        collidingClient.setClientId("colliding-client");
        collidingClient.setEnabled(true);
        realmB.clients().create(collidingClient).close();

        String controlClientId;
        ClientRepresentation controlClient = new ClientRepresentation();
        controlClient.setClientId("control-client");
        controlClient.setEnabled(true);
        try (Response response = realmB.clients().create(controlClient)) {
            controlClientId = ApiUtil.getCreatedId(response);
        }

        String workflowIdB;
        try (Response response = realmB.workflows().create(WorkflowRepresentation.withName("realm-b-client-workflow")
                .withSteps(
                        WorkflowStepRepresentation.create().of(DisableClientStepProviderFactory.ID)
                                .after(Duration.ofDays(5))
                                .build())
                .build())) {
            workflowIdB = ApiUtil.getCreatedId(response);
        }
        realmB.workflows().workflow(workflowIdB).activate(ResourceType.CLIENTS.name(), userAlice.getId());
        realmB.workflows().workflow(workflowIdB).activate(ResourceType.CLIENTS.name(), controlClientId);

        return new CrossRealmCollisionFixture(realmBName, realmBId, workflowIdA, workflowIdB, controlClientId);
    }

    @Test
    @DatabaseTest
    public void testUserRemovalOnlyDeletesOwnRealmWorkflowState() {
        CrossRealmCollisionFixture fixture = createCrossRealmCollisionFixture("realm-b-cross-realm-state-test");

        try {
            // verify state exists in both realms before the removal
            runOnServer.run((RunOnServer) session -> {
                WorkflowStateProvider stateProvider = session.getKeycloakSessionFactory()
                        .getProviderFactory(WorkflowStateProvider.class).create(session);
                assertThat(stateProvider.getScheduledStepsByWorkflow(fixture.workflowIdA()).toList(), hasSize(1));
                assertThat(stateProvider.getScheduledStepsByWorkflow(fixture.workflowIdB()).toList(), hasSize(2));
            });

            // delete alice from the managed realm; her id collides with the realm B client id
            managedRealm.admin().users().delete(userAlice.getId()).close();

            // legitimate same-realm cleanup must still happen
            runOnServer.run((RunOnServer) session -> {
                WorkflowStateProvider stateProvider = session.getKeycloakSessionFactory()
                        .getProviderFactory(WorkflowStateProvider.class).create(session);
                assertThat("alice's own workflow state should be removed",
                        stateProvider.getScheduledStepsByWorkflow(fixture.workflowIdA()).toList(), hasSize(0));
            });

            // realm B's state for both the colliding client and the control client must remain intact
            runOnServer.run((RunOnServer) session -> {
                WorkflowStateProvider stateProvider = session.getKeycloakSessionFactory()
                        .getProviderFactory(WorkflowStateProvider.class).create(session);
                assertThat("realm A user deletion must not remove colliding realm B client state",
                        stateProvider.getScheduledStepsByWorkflow(fixture.workflowIdB()).toList(), hasSize(2));
            });
        } finally {
            try { bootstrapAdmin.realm(fixture.realmBName()).remove(); } catch (Exception ignored) {}
        }
    }

    @Test
    @DatabaseTest
    public void testGetScheduledStepsByResourceIsScopedToRealm() {
        CrossRealmCollisionFixture fixture = createCrossRealmCollisionFixture("realm-b-read-scope-test");

        try {
            String realmAId = managedRealm.getId();
            String collidingId = userAlice.getId();

            runOnServer.run((RunOnServer) session -> {
                WorkflowStateProvider stateProvider = session.getKeycloakSessionFactory()
                        .getProviderFactory(WorkflowStateProvider.class).create(session);

                List<ScheduledStep> stepsInRealmA = stateProvider.getScheduledStepsByResource(collidingId, realmAId).toList();
                assertThat("only realm A's own workflow state for the colliding id should be returned",
                        stepsInRealmA, hasSize(1));
                assertThat(stepsInRealmA.get(0).workflowId(), is(fixture.workflowIdA()));

                List<ScheduledStep> stepsInRealmB = stateProvider.getScheduledStepsByResource(collidingId, fixture.realmBId()).toList();
                assertThat("only realm B's own workflow state for the colliding id should be returned",
                        stepsInRealmB, hasSize(1));
                assertThat(stepsInRealmB.get(0).workflowId(), is(fixture.workflowIdB()));
            });
        } finally {
            try { bootstrapAdmin.realm(fixture.realmBName()).remove(); } catch (Exception ignored) {}
        }
    }

    /**
     * Sets up a user workflow for alice and a client workflow for a client whose id is forced to collide
     * with alice's user id, both in the managed realm. Used to exercise resource-type isolation of
     * workflow state cleanup when a user and a client share the same id within the same realm.
     */
    private record SameRealmCollisionFixture(String workflowIdUsers, String workflowIdClients, String collidingClientId) implements Serializable {}

    private SameRealmCollisionFixture createSameRealmCollisionFixture() {
        WorkflowsResource workflows = managedRealm.admin().workflows();

        String workflowIdUsers;
        try (Response response = workflows.create(WorkflowRepresentation.withName("same-realm-user-workflow")
                .withSteps(
                        WorkflowStepRepresentation.create().of(DisableUserStepProviderFactory.ID)
                                .after(Duration.ofDays(5))
                                .build())
                .build())) {
            workflowIdUsers = ApiUtil.getCreatedId(response);
        }
        workflows.workflow(workflowIdUsers).activate(ResourceType.USERS.name(), userAlice.getId());

        ClientRepresentation collidingClient = new ClientRepresentation();
        collidingClient.setId(userAlice.getId());
        collidingClient.setClientId("same-realm-colliding-client");
        collidingClient.setEnabled(true);
        managedRealm.admin().clients().create(collidingClient).close();

        String workflowIdClients;
        try (Response response = workflows.create(WorkflowRepresentation.withName("same-realm-client-workflow")
                .withSteps(
                        WorkflowStepRepresentation.create().of(DisableClientStepProviderFactory.ID)
                                .after(Duration.ofDays(5))
                                .build())
                .build())) {
            workflowIdClients = ApiUtil.getCreatedId(response);
        }
        workflows.workflow(workflowIdClients).activate(ResourceType.CLIENTS.name(), userAlice.getId());

        return new SameRealmCollisionFixture(workflowIdUsers, workflowIdClients, userAlice.getId());
    }

    @Test
    @DatabaseTest
    public void testClientRemovalOnlyDeletesOwnResourceTypeWorkflowState() {
        SameRealmCollisionFixture fixture = createSameRealmCollisionFixture();

        // verify state exists for both the user and the colliding client before the removal
        runOnServer.run((RunOnServer) session -> {
            WorkflowStateProvider stateProvider = session.getKeycloakSessionFactory()
                    .getProviderFactory(WorkflowStateProvider.class).create(session);
            assertThat(stateProvider.getScheduledStepsByWorkflow(fixture.workflowIdUsers()).toList(), hasSize(1));
            assertThat(stateProvider.getScheduledStepsByWorkflow(fixture.workflowIdClients()).toList(), hasSize(1));
        });

        // delete the client; its id collides with alice's user id in the same realm
        managedRealm.admin().clients().delete(fixture.collidingClientId()).close();

        // the client's own workflow state must be removed
        runOnServer.run((RunOnServer) session -> {
            WorkflowStateProvider stateProvider = session.getKeycloakSessionFactory()
                    .getProviderFactory(WorkflowStateProvider.class).create(session);
            assertThat("the removed client's workflow state should be removed",
                    stateProvider.getScheduledStepsByWorkflow(fixture.workflowIdClients()).toList(), hasSize(0));
        });

        // alice's own workflow state, of a different resource type, must remain intact
        runOnServer.run((RunOnServer) session -> {
            WorkflowStateProvider stateProvider = session.getKeycloakSessionFactory()
                    .getProviderFactory(WorkflowStateProvider.class).create(session);
            assertThat("client removal must not remove the colliding user's workflow state",
                    stateProvider.getScheduledStepsByWorkflow(fixture.workflowIdUsers()).toList(), hasSize(1));
        });
    }

    @Test
    public void testAdminEventsForWorkflowOperations() {
        WorkflowsResource workflows = managedRealm.admin().workflows();

        // CREATE
        WorkflowRepresentation rep = WorkflowRepresentation.withName("admin-events-workflow")
                .onEvent(UserCreatedWorkflowEventFactory.ID)
                .withSteps(
                        WorkflowStepRepresentation.create().of(DisableUserStepProviderFactory.ID)
                                .after(Duration.ofDays(5))
                                .build())
                .build();

        String workflowId;
        try (Response response = workflows.create(rep)) {
            assertThat(response.getStatus(), is(Response.Status.CREATED.getStatusCode()));
            workflowId = ApiUtil.getCreatedId(response);
        }

        AdminEventRepresentation event = adminEvents.poll();
        AdminEventAssertion.assertSuccess(event)
                .operationType(OperationType.CREATE)
                .resourceType(org.keycloak.events.admin.ResourceType.WORKFLOW);

        // UPDATE
        WorkflowRepresentation updateRep = workflows.workflow(workflowId).toRepresentation();
        updateRep.setName("updated-workflow");
        workflows.workflow(workflowId).update(updateRep).close();

        event = adminEvents.poll();
        AdminEventAssertion.assertSuccess(event)
                .operationType(OperationType.UPDATE)
                .resourceType(org.keycloak.events.admin.ResourceType.WORKFLOW);

        // ACTIVATE
        workflows.workflow(workflowId).activate(ResourceType.USERS.name(), userAlice.getId(), "30");

        event = adminEvents.poll();
        AdminEventAssertion.assertSuccess(event)
                .operationType(OperationType.ACTION)
                .resourceType(org.keycloak.events.admin.ResourceType.WORKFLOW);
        assertThat(event.getRepresentation(), containsString("\"notBefore\""));
        assertThat(event.getRepresentation(), containsString("30"));

        // MIGRATE - create a second workflow to migrate to
        WorkflowRepresentation rep2 = WorkflowRepresentation.withName("migrate-target-workflow")
                .onEvent(UserCreatedWorkflowEventFactory.ID)
                .withSteps(
                        WorkflowStepRepresentation.create().of(DisableUserStepProviderFactory.ID)
                                .after(Duration.ofDays(10))
                                .build())
                .build();

        String targetWorkflowId;
        try (Response response = workflows.create(rep2)) {
            assertThat(response.getStatus(), is(Response.Status.CREATED.getStatusCode()));
            targetWorkflowId = ApiUtil.getCreatedId(response);
        }
        adminEvents.poll(); // consume CREATE event for second workflow

        WorkflowRepresentation sourceWorkflow = workflows.workflow(workflowId).toRepresentation();
        WorkflowRepresentation targetWorkflow = workflows.workflow(targetWorkflowId).toRepresentation();
        String fromStepId = sourceWorkflow.getSteps().get(0).getId();
        String toStepId = targetWorkflow.getSteps().get(0).getId();

        workflows.migrate(fromStepId, toStepId).close();

        event = adminEvents.poll();
        AdminEventAssertion.assertSuccess(event)
                .operationType(OperationType.ACTION)
                .resourceType(org.keycloak.events.admin.ResourceType.WORKFLOW);
        assertThat(event.getRepresentation(), containsString(fromStepId));
        assertThat(event.getRepresentation(), containsString(toStepId));

        // DEACTIVATE
        workflows.workflow(workflowId).deactivate(ResourceType.USERS.name(), userAlice.getId());

        event = adminEvents.poll();
        AdminEventAssertion.assertSuccess(event)
                .operationType(OperationType.ACTION)
                .resourceType(org.keycloak.events.admin.ResourceType.WORKFLOW);

        // DELETE
        workflows.workflow(workflowId).delete().close();

        event = adminEvents.poll();
        AdminEventAssertion.assertSuccess(event)
                .operationType(OperationType.DELETE)
                .resourceType(org.keycloak.events.admin.ResourceType.WORKFLOW);

        workflows.workflow(targetWorkflowId).delete().close();
        adminEvents.poll(); // consume DELETE event for second workflow
    }

    private static class DefaultUserConfig implements UserConfig {

        @Override
        public UserBuilder configure(UserBuilder user) {
            user.username("alice");
            user.password("alice");
            user.name("alice", "alice");
            user.email("master-admin@email.org");
            return user;
        }
    }
}
