/*
 * Copyright 2016 Red Hat, Inc. and/or its affiliates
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
package org.keycloak.models.jpa;

import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.function.ObjIntConsumer;
import java.util.function.ToIntFunction;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import jakarta.persistence.TypedQuery;

import org.keycloak.credential.CredentialModel;
import org.keycloak.credential.UserCredentialStore;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.ModelDuplicateException;
import org.keycloak.models.ModelIllegalStateException;
import org.keycloak.models.RealmModel;
import org.keycloak.models.UserModel;
import org.keycloak.models.credential.RecoveryAuthnCodesCredentialModel;
import org.keycloak.models.jpa.entities.CredentialEntity;
import org.keycloak.models.jpa.entities.UserEntity;
import org.keycloak.models.utils.KeycloakModelUtils;

import org.jboss.logging.Logger;

import static org.keycloak.utils.StreamsUtil.closing;

/**
 * @author <a href="mailto:bill@burkecentral.com">Bill Burke</a>
 * @version $Revision: 1 $
 */
public class JpaUserCredentialStore implements UserCredentialStore {

    // Typical priority difference between 2 credentials
    public static final int PRIORITY_DIFFERENCE = 10;

    protected static final Logger logger = Logger.getLogger(JpaUserCredentialStore.class);

    private final KeycloakSession session;
    protected final EntityManager em;

    public JpaUserCredentialStore(KeycloakSession session, EntityManager em) {
        this.session = session;
        this.em = em;
    }

    @Override
    public void updateCredential(RealmModel realm, UserModel user, CredentialModel cred) {
        lockUser(user);
        CredentialEntity entity = em.find(CredentialEntity.class, cred.getId());
        if (!checkCredentialEntity(entity, user)) return;
        em.flush();
        refreshForUpdate(entity);
        if (!Objects.equals(cred.getUserLabel(), entity.getUserLabel())) {
            // For legacy entries in the credentials, there might be a duplicate for historical reasons.
            // Ignore them when the credential is updated, which might happen when credentials are verified.
            validateDuplicateCredential(realm, user, cred.getType(), cred.getUserLabel(), cred.getId());
        }
        entity.setCreatedDate(cred.getCreatedDate());
        entity.setUserLabel(cred.getUserLabel());
        entity.setType(cred.getType());
        entity.setSecretData(cred.getSecretData());
        entity.setCredentialData(cred.getCredentialData());
    }

    @Override
    public boolean updateCredential(RealmModel realm, UserModel user, CredentialModel oldCred, CredentialModel newCred) {
        lockUser(user);
        CredentialEntity entity = em.find(CredentialEntity.class, oldCred.getId());
        if (!checkCredentialEntity(entity, user)) return false;
        // write pending changes first, as the refresh discards them
        em.flush();
        // Lock the row and read its current state from the database, to compare with the latest committed version.
        // If this transaction already holds the lock, the state is current. Skip the refresh in that case: Hibernate
        // reloads an already locked entity with a plain read, and on MySQL/MariaDB under REPEATABLE READ that read
        // is served from the transaction snapshot taken earlier, which can miss rows committed since then.
        if (em.getLockMode(entity) != LockModeType.PESSIMISTIC_WRITE) {
            try {
                em.refresh(entity, LockModeType.PESSIMISTIC_WRITE);
            } catch (ModelIllegalStateException e) {
                // MariaDB with snapshot isolation refuses to lock a row that was changed since the snapshot of this
                // transaction was taken ("Record has changed since last read"), which means the credential was changed.
                // Only report that if the transaction is still usable, otherwise the failure is a different problem.
                if (session.getTransactionManager().getRollbackOnly()) {
                    throw e;
                }
                return false;
            }
        }
        if (!toModel(entity).hasSameContent(oldCred)) return false;
        updateCredential(realm, user, newCred);
        return true;
    }

    @Override
    public CredentialModel createCredential(RealmModel realm, UserModel user, CredentialModel cred) {
        CredentialEntity entity = createCredentialEntity(realm, user, cred);
        return toModel(entity);
    }

    @Override
    public boolean removeStoredCredential(RealmModel realm, UserModel user, String id) {
        CredentialEntity entity = removeCredentialEntity(realm, user, id);
        return entity != null;
    }

    @Override
    public CredentialModel getStoredCredentialById(RealmModel realm, UserModel user, String id) {
        CredentialEntity entity = em.find(CredentialEntity.class, id);
        if (!checkCredentialEntity(entity, user)) return null;
        CredentialModel model = toModel(entity);
        return model;
    }

    CredentialModel toModel(CredentialEntity entity) {
        CredentialModel model = new CredentialModel();
        model.setId(entity.getId());
        model.setType(entity.getType());
        model.setCreatedDate(entity.getCreatedDate());
        model.setUserLabel(entity.getUserLabel());

        // Backwards compatibility - users from previous version still have "salt" in the DB filled.
        // We migrate it to new secretData format on-the-fly
        if (entity.getSalt() != null) {
            String newSecretData = entity.getSecretData().replace("__SALT__", Base64.getEncoder().encodeToString(entity.getSalt()));
            entity.setSecretData(newSecretData);
            entity.setSalt(null);
        }

        model.setSecretData(entity.getSecretData());
        model.setCredentialData(entity.getCredentialData());
        return model;
    }

    @Override
    public Stream<CredentialModel> getStoredCredentialsStream(RealmModel realm, UserModel user) {
        return this.getStoredCredentialEntities(realm, user).map(this::toModel);
    }

    private Stream<CredentialEntity> getStoredCredentialEntities(RealmModel realm, UserModel user) {
        UserEntity userEntity = em.getReference(UserEntity.class, user.getId());
        TypedQuery<CredentialEntity> query = em.createNamedQuery("credentialByUser", CredentialEntity.class)
                .setParameter("user", userEntity);
        return closing(query.getResultStream());
    }

    /**
     * Acquire a pessimistic lock on the user to serialize changes of the user's credentials. The lock is always taken
     * on the user before any credential row is locked or written, in every path that writes credentials (create,
     * update, remove, move), so that concurrent transactions acquire locks in the same order.
     * <p>
     * Note for MySQL and MariaDB: inserting a row which references the user (attributes, required actions, role
     * mappings, ...) takes a shared lock on the user row which conflicts with this lock. Two transactions which both
     * insert such rows for the same user and then write credentials can therefore deadlock, in which case the database
     * aborts one of them. Callers which do both in one transaction should write the credentials first.
     */
    private void lockUser(UserModel user) {
        em.find(UserEntity.class, user.getId(), LockModeType.PESSIMISTIC_WRITE);
    }

    /**
     * Load the credentials of the user for modification, ordered by priority. Must be called after
     * {@link #lockUser(UserModel)}. Pending changes are flushed first, as queries do not see them in batch mode
     * (realm import). The order of the result is current, but entities which were already managed from reads earlier
     * in the transaction, before the user lock was acquired, may have stale state: call
     * {@link #refreshForUpdate(CredentialEntity)} before reading or changing the priority of an entity.
     */
    private List<CredentialEntity> getStoredCredentialEntitiesForUpdate(RealmModel realm, UserModel user) {
        em.flush();
        return getStoredCredentialEntities(realm, user).collect(Collectors.toList());
    }

    /**
     * Refresh a credential entity which is about to be modified, unless this transaction holds a lock on it already,
     * in which case its state is current. As the whole entity is written back when it is changed, a stale entity
     * must not be modified. The user lock serializes all writers, so the refresh reads the latest committed state.
     * Pending changes must have been flushed before, as the refresh discards them.
     */
    private void refreshForUpdate(CredentialEntity entity) {
        if (em.getLockMode(entity) != LockModeType.PESSIMISTIC_WRITE) {
            em.refresh(entity);
        }
    }

    @Override
    public Stream<CredentialModel> getStoredCredentialsByTypeStream(RealmModel realm, UserModel user, String type) {
        return getStoredCredentialsStream(realm, user).filter(credential -> Objects.equals(type, credential.getType()));
    }

    @Override
    public CredentialModel getStoredCredentialByNameAndType(RealmModel realm, UserModel user, String name, String type) {
        return getStoredCredentialsStream(realm, user).filter(credential ->
                        Objects.equals(type, credential.getType()) && Objects.equals(name, credential.getUserLabel()))
                .findFirst().orElse(null);
    }

    @Override
    public void close() {

    }

    private void validateDuplicateCredential(RealmModel realm, UserModel user, String credType, String userLabel, String credentialId) {
        if (userLabel != null) {
            boolean exists = getStoredCredentialEntities(realm, user)
                    .anyMatch(existing -> existing.getUserLabel() != null
                            && existing.getUserLabel().equalsIgnoreCase(userLabel.trim())
                            && existing.getType().equals(credType)
                            && !existing.getId().equals(credentialId)); // Exclude self in update

            if (exists) {
                throw new ModelDuplicateException("Device already exists with the same name", CredentialModel.USER_LABEL);
            }
        }
    }

    CredentialEntity createCredentialEntity(RealmModel realm, UserModel user, CredentialModel cred) {
        lockUser(user); // priorities of existing credentials may be shifted, see lockUser()
        validateDuplicateCredential(realm, user, cred.getType(), cred.getUserLabel(), null);
        CredentialEntity entity = new CredentialEntity();
        String id = cred.getId() == null ? KeycloakModelUtils.generateId() : cred.getId();
        entity.setId(id);
        entity.setCreatedDate(cred.getCreatedDate());
        entity.setUserLabel(cred.getUserLabel());
        entity.setType(cred.getType());
        entity.setSecretData(cred.getSecretData());
        entity.setCredentialData(cred.getCredentialData());
        UserEntity userRef = em.getReference(UserEntity.class, user.getId());
        entity.setUser(userRef);

        //add in linkedlist to last position (but before recovery codes)
        List<CredentialEntity> credentials = getStoredCredentialEntitiesForUpdate(realm, user);
        credentialsToShift(credentials, cred.getType(), CredentialEntity::getType).forEach(this::refreshForUpdate);
        int priority = priorityForNewCredential(credentials, cred.getType(),
                CredentialEntity::getType, CredentialEntity::getPriority, CredentialEntity::setPriority);
        entity.setPriority(priority);

        em.persist(entity);
        return entity;
    }

    /**
     * The credentials whose priority is read or changed by {@link #priorityForNewCredential}: the last credential
     * if the new credential is appended, or the first recovery codes credential and everything behind it if the new
     * credential is inserted before the recovery codes.
     */
    public static <T> List<T> credentialsToShift(List<T> credentials, String newCredentialType, Function<T, String> typeGetter) {
        if (credentials.isEmpty()) {
            return credentials;
        }
        if (!RecoveryAuthnCodesCredentialModel.TYPE.equals(newCredentialType)) {
            for (int i = 0; i < credentials.size(); i++) {
                if (RecoveryAuthnCodesCredentialModel.TYPE.equals(typeGetter.apply(credentials.get(i)))) {
                    return credentials.subList(i, credentials.size());
                }
            }
        }
        return credentials.subList(credentials.size() - 1, credentials.size());
    }

    /**
     * Compute the priority of a credential which is about to be added to the given list of credentials (ordered by
     * priority) and shift the priorities of the existing credentials where needed.
     * <p>
     * New credentials are usually added to the last position. Recovery authentication codes are kept at the end of the
     * list though: Any other credential is inserted right before the first recovery codes credential. This way,
     * recovery codes are never preferred over other credentials during authentication unless the user (or the
     * administrator) explicitly moved them.
     *
     * @param credentials existing credentials of the user, ordered by priority
     * @param newCredentialType type of the credential to be added
     * @param typeGetter returns the type of an existing credential
     * @param priorityGetter returns the priority of an existing credential
     * @param prioritySetter updates the priority of an existing credential
     * @return the priority to use for the new credential
     */
    public static <T> int priorityForNewCredential(List<T> credentials, String newCredentialType,
            Function<T, String> typeGetter, ToIntFunction<T> priorityGetter, ObjIntConsumer<T> prioritySetter) {
        if (credentials.isEmpty()) {
            return PRIORITY_DIFFERENCE;
        }

        if (!RecoveryAuthnCodesCredentialModel.TYPE.equals(newCredentialType)) {
            for (int i = 0; i < credentials.size(); i++) {
                if (RecoveryAuthnCodesCredentialModel.TYPE.equals(typeGetter.apply(credentials.get(i)))) {
                    int priority = priorityGetter.applyAsInt(credentials.get(i));
                    // Shift recovery codes and everything behind them one position down
                    for (T credential : credentials.subList(i, credentials.size())) {
                        prioritySetter.accept(credential, priorityGetter.applyAsInt(credential) + PRIORITY_DIFFERENCE);
                    }
                    return priority;
                }
            }
        }

        return priorityGetter.applyAsInt(credentials.get(credentials.size() - 1)) + PRIORITY_DIFFERENCE;
    }

    CredentialEntity removeCredentialEntity(RealmModel realm, UserModel user, String id) {
        lockUser(user);
        List<CredentialEntity> credentials = getStoredCredentialEntitiesForUpdate(realm, user);
        CredentialEntity entity = credentials.stream().filter(cred -> cred.getId().equals(id)).findFirst().orElse(null);
        if (!checkCredentialEntity(entity, user)) return null;

        // the credentials behind the removed one move up by one position
        List<CredentialEntity> behind = credentials.subList(credentials.indexOf(entity) + 1, credentials.size());
        behind.forEach(this::refreshForUpdate);
        behind.forEach(cred -> cred.setPriority(cred.getPriority() - PRIORITY_DIFFERENCE));

        // the entity is versioned, so a stale instance must be refreshed before it is removed as well
        refreshForUpdate(entity);
        em.remove(entity);
        em.flush();
        return entity;
    }

    ////Operations to handle the linked list of credentials
    @Override
    public boolean moveCredentialTo(RealmModel realm, UserModel user, String id, String newPreviousCredentialId) {
        lockUser(user);
        em.flush(); // queries do not see pending changes in batch mode (realm import)

        // Determine the current and the requested order from a projection, without loading the entities. Often
        // there is nothing to change, for example when the order of imported credentials is restored.
        List<Object[]> current = em.createQuery("select c.id, c.priority from CredentialEntity c where c.user.id = :userId order by c.priority", Object[].class)
                .setParameter("userId", user.getId())
                .getResultList();
        List<String> currentIds = current.stream().map(row -> (String) row[0]).collect(Collectors.toList());
        List<String> requestedIds = moveInOrder(currentIds, id, newPreviousCredentialId);
        if (requestedIds == null) {
            if (newPreviousCredentialId == null) {
                logger.warnf("Can't move credential with id [%s] of user [%s] to the first position", id, user.getUsername());
            } else {
                logger.warnf("Can't move credential with id [%s] of user [%s] after credential with id [%s]", id, user.getUsername(), newPreviousCredentialId);
            }
            return false;
        }
        if (requestedIds.equals(currentIds) && hasConsecutivePriorities(current)) {
            return true;
        }

        // Change the priorities which differ from the requested order, using the current priorities of the projection
        Map<String, Integer> currentPriorities = current.stream().collect(Collectors.toMap(row -> (String) row[0], row -> ((Number) row[1]).intValue()));
        Map<String, CredentialEntity> entities = getStoredCredentialEntitiesForUpdate(realm, user).stream()
                .collect(Collectors.toMap(CredentialEntity::getId, Function.identity()));
        int expectedPriority = 0;
        for (String credentialId : requestedIds) {
            expectedPriority += PRIORITY_DIFFERENCE;
            CredentialEntity credential = entities.get(credentialId);
            if (credential != null && currentPriorities.get(credentialId) != expectedPriority) {
                refreshForUpdate(credential);
                credential.setPriority(expectedPriority);
                logger.tracef("Priority of credential [%s] of user [%s] changed to [%d]", credentialId, user.getUsername(), expectedPriority);
            }
        }
        return true;
    }

    /**
     * Compute the order of the given credential ids after moving one of them behind another one, or to the first
     * position if {@code newPreviousCredentialId} is {@code null}.
     *
     * @return the ids in the new order, or {@code null} if the credential to move or the new previous credential
     *         is not contained in the list, or if both are the same credential
     */
    public static List<String> moveInOrder(List<String> ids, String id, String newPreviousCredentialId) {
        if (!ids.contains(id) || (newPreviousCredentialId != null && (newPreviousCredentialId.equals(id) || !ids.contains(newPreviousCredentialId)))) {
            return null;
        }
        List<String> result = new ArrayList<>(ids);
        result.remove(id);
        result.add(newPreviousCredentialId == null ? 0 : result.indexOf(newPreviousCredentialId) + 1, id);
        return result;
    }

    /**
     * Whether the priorities of the given (id, priority) rows are consecutive multiples of
     * {@link #PRIORITY_DIFFERENCE}, in which case nothing needs to be renumbered.
     */
    public static boolean hasConsecutivePriorities(List<Object[]> rows) {
        for (int i = 0; i < rows.size(); i++) {
            if (((Number) rows.get(i)[1]).intValue() != (i + 1) * PRIORITY_DIFFERENCE) {
                return false;
            }
        }
        return true;
    }

    private boolean checkCredentialEntity(CredentialEntity entity, UserModel user) {
        return entity != null && entity.getUser() != null && entity.getUser().getId().equals(user.getId());
    }

}
