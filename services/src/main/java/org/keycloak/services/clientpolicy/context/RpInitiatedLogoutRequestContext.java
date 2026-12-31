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
import org.keycloak.representations.IDToken;
import org.keycloak.services.clientpolicy.ClientPolicyContext;
import org.keycloak.services.clientpolicy.ClientPolicyEvent;

/**
 * Context of an OpenID Connect RP-Initiated Logout request received by the logout endpoint.
 */
public class RpInitiatedLogoutRequestContext implements ClientPolicyContext, ClientModelContext {

    private final ClientModel client;
    private final IDToken idTokenHint;
    private final String postLogoutRedirectUri;

    /**
     * @param client the client identified by the <code>client_id</code> or <code>id_token_hint</code> parameter
     * @param idTokenHint the verified ID token passed in the <code>id_token_hint</code> parameter, or <code>null</code>
     * @param postLogoutRedirectUri the value of the <code>post_logout_redirect_uri</code> parameter, or <code>null</code>
     */
    public RpInitiatedLogoutRequestContext(ClientModel client, IDToken idTokenHint, String postLogoutRedirectUri) {
        this.client = client;
        this.idTokenHint = idTokenHint;
        this.postLogoutRedirectUri = postLogoutRedirectUri;
    }

    @Override
    public ClientPolicyEvent getEvent() {
        return ClientPolicyEvent.RP_INITIATED_LOGOUT_REQUEST;
    }

    @Override
    public ClientModel getClient() {
        return client;
    }

    public IDToken getIdTokenHint() {
        return idTokenHint;
    }

    public String getPostLogoutRedirectUri() {
        return postLogoutRedirectUri;
    }
}
