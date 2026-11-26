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
package org.keycloak.storage.adapter;

import org.keycloak.models.KeycloakSession;
import org.keycloak.models.RealmModel;
import org.keycloak.models.SubjectCredentialManager;
import org.keycloak.storage.federated.UserFederatedStorageProvider;

/**
 * @author <a href="mailto:bill@burkecentral.com">Bill Burke</a>
 * @version $Revision: 1 $
 */
public class InMemoryUserAdapter extends AbstractInMemoryUserAdapter {

    public InMemoryUserAdapter(KeycloakSession session, RealmModel realm, String id) {
        super(session, realm, id);
    }

    @Override
    public SubjectCredentialManager credentialManager() {
        return session.users().getUserCredentialManager(this);
    }

    // This adapter is recreated fresh on every lookup (e.g. by LDAPStorageProvider when import is
    // disabled), so unlike the superclass' plain in-memory field, this needs to survive across requests.
    // UserFederatedStorageProvider is the SPI meant for attaching durable data to exactly this kind of
    // non-imported user, without requiring a local USER_ENTITY row.
    @Override
    public Long getLastSuccessfulAuthentication() {
        String val = session.getProvider(UserFederatedStorageProvider.class)
                .getAttributes(realm, getId())
                .getFirst(AbstractUserAdapterFederatedStorage.LAST_SUCCESSFUL_AUTHENTICATION_ATTRIBUTE);
        return val == null ? null : Long.valueOf(val);
    }

    @Override
    public void setLastSuccessfulAuthentication(Long timestamp) {
        UserFederatedStorageProvider federatedStorage = session.getProvider(UserFederatedStorageProvider.class);
        if (timestamp == null) {
            federatedStorage.removeAttribute(realm, getId(), AbstractUserAdapterFederatedStorage.LAST_SUCCESSFUL_AUTHENTICATION_ATTRIBUTE);
        } else {
            federatedStorage.setSingleAttribute(realm, getId(), AbstractUserAdapterFederatedStorage.LAST_SUCCESSFUL_AUTHENTICATION_ATTRIBUTE, Long.toString(timestamp));
        }
    }
}
