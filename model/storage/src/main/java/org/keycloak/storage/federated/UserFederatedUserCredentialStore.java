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
package org.keycloak.storage.federated;

import java.util.stream.Stream;

import org.keycloak.credential.CredentialModel;
import org.keycloak.models.RealmModel;
import org.keycloak.provider.Provider;

/**
 * @author <a href="mailto:bill@burkecentral.com">Bill Burke</a>
 * @version $Revision: 1 $
 */
public interface UserFederatedUserCredentialStore extends Provider {
    void updateCredential(RealmModel realm, String userId, CredentialModel cred);

    /**
     * Replaces a stored credential with a new version, but only if it still has the content of the old version.
     * <p>
     * Implementations must make the check and the replacement atomic, for example by locking the stored credential.
     *
     * @param realm the realm
     * @param userId the user id
     * @param oldCred the credential as it was read, identified by its id
     * @param newCred the credential to store instead
     * @return {@code true} if the credential was replaced, {@code false} if it was changed or removed in the meantime
     */
    boolean updateCredential(RealmModel realm, String userId, CredentialModel oldCred, CredentialModel newCred);

    CredentialModel createCredential(RealmModel realm, String userId, CredentialModel cred);
    boolean removeStoredCredential(RealmModel realm, String userId, String id);

    /**
     * Moves a credential of the federated user to the position right after another credential, or to the first
     * position.
     *
     * @param realm the realm
     * @param userId the user id
     * @param id the id of the credential to move
     * @param newPreviousCredentialId the id of the credential after which the moved credential is placed, or
     *        {@code null} to move it to the first position
     * @return {@code true} if the credential was moved, {@code false} if it or the new previous credential was not
     *         found, or if the implementation does not support ordering credentials
     */
    default boolean moveCredentialTo(RealmModel realm, String userId, String id, String newPreviousCredentialId) {
        return false;
    }

    CredentialModel getStoredCredentialById(RealmModel realm, String userId, String id);

    /**
     * Obtains the credentials associated with the federated user identified by {@code userId}.
     *
     * @param realm a reference to the realm.
     * @param userId the user identifier.
     * @return a non-null {@link Stream} of credentials.
     */
    Stream<CredentialModel> getStoredCredentialsStream(RealmModel realm, String userId);

    /**
     * Obtains the credentials of type {@code type} that are associated with the federated user identified by {@code userId}.
     *
     * @param realm a reference to the realm.
     * @param userId the user identifier.
     * @param type the credential type.
     * @return a non-null {@link Stream} of credentials.
     */
    Stream<CredentialModel> getStoredCredentialsByTypeStream(RealmModel realm, String userId, String type);

    CredentialModel getStoredCredentialByNameAndType(RealmModel realm, String userId, String name, String type);

    /**
     * @deprecated This interface is no longer necessary; collection-based methods were removed from the parent interface
     * and therefore the parent interface can be used directly
     */
    @Deprecated
    interface Streams extends UserFederatedUserCredentialStore {
    }
}
