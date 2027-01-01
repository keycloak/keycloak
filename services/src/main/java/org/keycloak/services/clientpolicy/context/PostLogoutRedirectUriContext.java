/*
 * Copyright 2026 Red Hat, Inc. and/or its affiliates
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

package org.keycloak.services.clientpolicy.context;

import org.keycloak.models.ClientModel;
import org.keycloak.services.clientpolicy.ClientPolicyContext;
import org.keycloak.services.clientpolicy.ClientPolicyEvent;

/**
 * The resolved post-logout redirect URI of an RP-initiated logout request, validated against the
 * client's registered post-logout redirect URIs but not yet against client policies.
 */
public class PostLogoutRedirectUriContext implements ClientPolicyContext, ClientModelContext {

    private final ClientModel client;
    private final String postLogoutRedirectUri;

    public PostLogoutRedirectUriContext(ClientModel client, String postLogoutRedirectUri) {
        this.client = client;
        this.postLogoutRedirectUri = postLogoutRedirectUri;
    }

    @Override
    public ClientPolicyEvent getEvent() {
        return ClientPolicyEvent.POST_LOGOUT_REDIRECT_URI;
    }

    @Override
    public ClientModel getClient() {
        return client;
    }

    public String getPostLogoutRedirectUri() {
        return postLogoutRedirectUri;
    }
}
