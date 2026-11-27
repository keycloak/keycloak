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

package org.keycloak.models.workflow;

import java.time.Duration;
import java.time.Instant;
import java.util.stream.Stream;

import jakarta.persistence.EntityManager;
import jakarta.persistence.TypedQuery;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.CriteriaDelete;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import jakarta.persistence.criteria.Subquery;

import org.keycloak.common.util.DurationConverter;
import org.keycloak.common.util.Time;
import org.keycloak.connections.jpa.JpaConnectionProvider;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.RealmModel;
import org.keycloak.models.jpa.entities.ComponentEntity;
import org.keycloak.utils.StringUtil;

import org.jboss.logging.Logger;

public class JpaWorkflowStateProvider implements WorkflowStateProvider {

    private final EntityManager em;
    private static final Logger LOGGER = Logger.getLogger(JpaWorkflowStateProvider.class);
    private final KeycloakSession session;

    public JpaWorkflowStateProvider(KeycloakSession session) {
        this.session = session;
        this.em = session.getProvider(JpaConnectionProvider.class).getEntityManager();
    }

    @Override
    public ScheduledStep getScheduledStep(String workflowId, String resourceId) {
        CriteriaBuilder cb = em.getCriteriaBuilder();
        CriteriaQuery<WorkflowStateEntity> query = cb.createQuery(WorkflowStateEntity.class);
        Root<WorkflowStateEntity> stateRoot = query.from(WorkflowStateEntity.class);

        query.where(cb.and(cb.equal(stateRoot.get("workflowId"), workflowId), cb.equal(stateRoot.get("resourceId"), resourceId)));
        WorkflowStateEntity entity = em.createQuery(query).getSingleResultOrNull();
        return entity != null ? toScheduledStep(entity) : null;
    }

    private static final Duration DEFAULT_STEP_DURATION = Duration.ofMinutes(1);

    @Override
    public ScheduleResult scheduleStep(Workflow workflow, WorkflowStep step, String resourceId, String executionId) {
        WorkflowStateEntity entity = em.find(WorkflowStateEntity.class, executionId);
        Duration duration = DurationConverter.parseDuration(step.getAfter());
        if (duration == null) {
            duration = DEFAULT_STEP_DURATION;
        }

        if (entity == null) {
            ResourceType resourceType = workflow.getSupportedType();
            entity = new WorkflowStateEntity();
            entity.setResourceId(resourceId);
            entity.setWorkflowId(workflow.getId());
            entity.setExecutionId(executionId);
            entity.setScheduledStepId(step.getId());
            entity.setScheduledStepTimestamp(Instant.now().plus(duration).toEpochMilli());
            entity.setResourceType(resourceType != null ? resourceType.name() : null);
            em.persist(entity);
            return ScheduleResult.CREATED;
        } else {
            entity.setScheduledStepId(step.getId());
            entity.setScheduledStepTimestamp(Instant.now().plus(duration).toEpochMilli());
            return ScheduleResult.UPDATED;
        }
    }

    @Override
    public Stream<ScheduledStep> getDueScheduledSteps(Workflow workflow) {
        CriteriaBuilder cb = em.getCriteriaBuilder();
        CriteriaQuery<WorkflowStateEntity> query = cb.createQuery(WorkflowStateEntity.class);
        Root<WorkflowStateEntity> stateRoot = query.from(WorkflowStateEntity.class);

        Predicate byWorkflow = cb.equal(stateRoot.get("workflowId"), workflow.getId());
        Predicate isExpired = cb.lessThan(stateRoot.get("scheduledStepTimestamp"), Time.currentTimeMillis());

        query.where(cb.and(byWorkflow, isExpired));

        return em.createQuery(query).getResultStream()
                .map(this::toScheduledStep);
    }

    @Override
    public Stream<ScheduledStep> getScheduledStepsByWorkflow(String workflowId) {
        if (StringUtil.isBlank(workflowId)) {
            return Stream.empty();
        }

        CriteriaBuilder cb = em.getCriteriaBuilder();
        CriteriaQuery<WorkflowStateEntity> query = cb.createQuery(WorkflowStateEntity.class);
        Root<WorkflowStateEntity> stateRoot = query.from(WorkflowStateEntity.class);

        Predicate byWorkflow = cb.equal(stateRoot.get("workflowId"), workflowId);
        query.where(byWorkflow);

        return em.createQuery(query).getResultStream()
                .map(this::toScheduledStep);
    }

    @Override
    public Stream<ScheduledStep> getScheduledStepsByStep(String workflowId, String stepId) {
        if (StringUtil.isBlank(workflowId) || StringUtil.isBlank(stepId)) {
            return Stream.empty();
        }

        CriteriaBuilder cb = em.getCriteriaBuilder();
        CriteriaQuery<WorkflowStateEntity> query = cb.createQuery(WorkflowStateEntity.class);
        Root<WorkflowStateEntity> stateRoot = query.from(WorkflowStateEntity.class);

        Predicate byWorkflowAndStep = cb.and(cb.equal(stateRoot.get("workflowId"), workflowId),
                                    cb.equal(stateRoot.get("scheduledStepId"), stepId));
        query.where(byWorkflowAndStep);

        return em.createQuery(query).getResultStream()
                .map(this::toScheduledStep);
    }

    @Override
    public Stream<ScheduledStep> getScheduledStepsByResource(String resourceId, String realmId) {
        CriteriaBuilder cb = em.getCriteriaBuilder();
        CriteriaQuery<WorkflowStateEntity> query = cb.createQuery(WorkflowStateEntity.class);
        Root<WorkflowStateEntity> stateRoot = query.from(WorkflowStateEntity.class);

        // WORKFLOW_STATE has no realm column, so scope the lookup to workflows (COMPONENT records)
        // that belong to the given realm, to avoid returning state for a resource with the same id
        // in a different realm.
        Subquery<String> workflowIdsInRealm = query.subquery(String.class);
        Root<ComponentEntity> component = workflowIdsInRealm.from(ComponentEntity.class);
        workflowIdsInRealm.select(component.get("id"))
                .where(cb.and(
                        cb.equal(component.get("providerType"), WorkflowProvider.class.getName()),
                        cb.equal(component.get("realm").get("id"), realmId)));

        query.where(cb.and(
                cb.equal(stateRoot.get("resourceId"), resourceId),
                stateRoot.get("workflowId").in(workflowIdsInRealm)));

        return em.createQuery(query).getResultStream()
                .map(this::toScheduledStep);
    }

    @Override
    public void removeByResource(String resourceId, String realmId, ResourceType resourceType) {
        CriteriaBuilder cb = em.getCriteriaBuilder();
        CriteriaDelete<WorkflowStateEntity> delete = cb.createCriteriaDelete(WorkflowStateEntity.class);
        Root<WorkflowStateEntity> root = delete.from(WorkflowStateEntity.class);

        // WORKFLOW_STATE has no realm column, so scope the delete to workflows (COMPONENT records)
        // that belong to the given realm, to avoid deleting state for a resource with the same id
        // in a different realm.
        Subquery<String> workflowIdsInRealm = delete.subquery(String.class);
        Root<ComponentEntity> component = workflowIdsInRealm.from(ComponentEntity.class);
        workflowIdsInRealm.select(component.get("id"))
                .where(cb.and(
                        cb.equal(component.get("providerType"), WorkflowProvider.class.getName()),
                        cb.equal(component.get("realm").get("id"), realmId)));

        // also scope by resource type, so a resource of a different type with a colliding id
        // (e.g. a user and a client sharing the same id) is not affected
        delete.where(cb.and(
                cb.equal(root.get("resourceId"), resourceId),
                cb.equal(root.get("resourceType"), resourceType.name()),
                root.get("workflowId").in(workflowIdsInRealm)));
        int deletedCount = em.createQuery(delete).executeUpdate();

        if (LOGGER.isTraceEnabled()) {
            if (deletedCount > 0) {
                LOGGER.tracev("Deleted {0} orphaned state records for resource {1}", deletedCount, resourceId);
            }
        }
    }

    @Override
    public void removeByWorkflowAndResource(String workflowId, String resourceId) {
        CriteriaBuilder cb = em.getCriteriaBuilder();
        CriteriaDelete<WorkflowStateEntity> delete = cb.createCriteriaDelete(WorkflowStateEntity.class);
        Root<WorkflowStateEntity> root = delete.from(WorkflowStateEntity.class);
        delete.where(cb.and(cb.equal(root.get("workflowId"), workflowId),  cb.equal(root.get("resourceId"), resourceId)));
        int deletedCount = em.createQuery(delete).executeUpdate();

        if (LOGGER.isTraceEnabled()) {
            if (deletedCount > 0) {
                LOGGER.tracev("Deleted {0} state records for resource {1} of workflow {2}", deletedCount, resourceId, workflowId);
            }
        }
    }

    @Override
    public void removeByWorkflow(String workflowId) {
        CriteriaBuilder cb = em.getCriteriaBuilder();
        CriteriaDelete<WorkflowStateEntity> delete = cb.createCriteriaDelete(WorkflowStateEntity.class);
        Root<WorkflowStateEntity> root = delete.from(WorkflowStateEntity.class);
        delete.where(cb.equal(root.get("workflowId"), workflowId));
        int deletedCount = em.createQuery(delete).executeUpdate();

        if (LOGGER.isTraceEnabled()) {
            if (deletedCount > 0) {
                RealmModel realm = session.getContext().getRealm();
                LOGGER.tracev("Deleted {0} state records for realm {1}", deletedCount, realm.getId());
            }
        }
    }

    @Override
    public void remove(String executionId) {
        WorkflowStateEntity entity = em.find(WorkflowStateEntity.class, executionId);
        if (entity != null) {
            em.remove(entity);
        }
    }

    @Override
    public void removeAll() {
        CriteriaBuilder cb = em.getCriteriaBuilder();
        CriteriaDelete<WorkflowStateEntity> delete = cb.createCriteriaDelete(WorkflowStateEntity.class);
        Root<WorkflowStateEntity> root = delete.from(WorkflowStateEntity.class);

        // this method is called after the realm entity has been removed and its component records
        // (including workflows) have been cascade-deleted. Use a NOT IN subquery to delete workflow
        // state entries whose workflow no longer exists.
        Subquery<String> existingWorkflowIds = delete.subquery(String.class);
        Root<ComponentEntity> component = existingWorkflowIds.from(ComponentEntity.class);
        existingWorkflowIds.select(component.get("id"))
                .where(cb.equal(component.get("providerType"), WorkflowProvider.class.getName()));

        delete.where(cb.not(root.get("workflowId").in(existingWorkflowIds)));
        int deletedCount = em.createQuery(delete).executeUpdate();

        if (LOGGER.isTraceEnabled()) {
            if (deletedCount > 0) {
                LOGGER.tracev("Deleted {0} orphaned workflow state records", deletedCount);
            }
        }
    }

    @Override
    public boolean hasScheduledSteps(String workflowId) {
        CriteriaBuilder cb = em.getCriteriaBuilder();
        CriteriaQuery<WorkflowStateEntity> criteriaQuery = cb.createQuery(WorkflowStateEntity.class);
        Root<WorkflowStateEntity> stateRoot = criteriaQuery.from(WorkflowStateEntity.class);

        criteriaQuery.where(cb.equal(stateRoot.get("workflowId"), workflowId));

        TypedQuery<WorkflowStateEntity> query = em.createQuery(criteriaQuery);
        query.setMaxResults(1);

        return query.getSingleResultOrNull() != null;
    }

    @Override
    public void close() {
    }

    private ScheduledStep toScheduledStep(WorkflowStateEntity entity) {
        return new ScheduledStep(entity.getWorkflowId(), entity.getScheduledStepId(), entity.getResourceId(),
                entity.getExecutionId(), entity.getScheduledStepTimestamp());
    }
}
