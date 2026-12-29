/*
 * Copyright 2020 Red Hat, Inc. and/or its affiliates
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

package org.keycloak.services.clientpolicy;

/**
 * Events on which client policies mechanism detects and do its operation
 * 
 * @author <a href="mailto:takashi.norimatsu.ws@hitachi.com">Takashi Norimatsu</a>
 */
public enum ClientPolicyEvent {

    REGISTER,
    REGISTERED,
    UPDATE,
    UPDATED,
    VIEW,
    UNREGISTER,
    PRE_AUTHORIZATION_REQUEST,
    AUTHORIZATION_REQUEST,
    IMPLICIT_HYBRID_TOKEN_RESPONSE,
    PRE_TOKEN_REQUEST,
    TOKEN_REQUEST,
    TOKEN_RESPONSE,
    SERVICE_ACCOUNT_TOKEN_REQUEST,
    SERVICE_ACCOUNT_TOKEN_RESPONSE,
    TOKEN_REFRESH,
    TOKEN_REFRESH_RESPONSE,
    TOKEN_REVOKE,
    TOKEN_REVOKE_RESPONSE,
    TOKEN_INTROSPECT,
    USERINFO_REQUEST,
    LOGOUT_REQUEST,
    BACKCHANNEL_AUTHENTICATION_REQUEST,
    BACKCHANNEL_TOKEN_REQUEST,
    BACKCHANNEL_TOKEN_RESPONSE,
    PUSHED_AUTHORIZATION_REQUEST,
    DEVICE_AUTHORIZATION_REQUEST,
    DEVICE_TOKEN_REQUEST,
    DEVICE_TOKEN_RESPONSE,
    TOKEN_EXCHANGE_REQUEST,
    TOKEN_EXCHANGE_DELEGATION_REQUEST,
    TOKEN_EXCHANGE_RESPONSE,
    RESOURCE_OWNER_PASSWORD_CREDENTIALS_REQUEST,
    RESOURCE_OWNER_PASSWORD_CREDENTIALS_RESPONSE,
    JWT_AUTHORIZATION_GRANT,
    JWT_AUTHORIZATION_GRANT_RESPONSE,
    IDENTITY_BROKERING_API,

    SAML_AUTHN_REQUEST,
    SAML_LOGOUT_REQUEST,
    REGISTER_NODE,

    REGISTER_PROTOCOL_MAPPER,
    UPDATE_PROTOCOL_MAPPER,
    UNREGISTER_PROTOCOL_MAPPER,

    /**
     * Validate the effective authorization redirect URI before any response can redirect to it.
     * Conditions and executors receive this event normally. Executors unrelated to redirect URI
     * validation should ignore it and perform their checks during the regular authorization event.
     */
    AUTHORIZATION_REQUEST_REDIRECT_URI,

    /**
     * An OpenID Connect RP-Initiated Logout request (<code>id_token_hint</code>, <code>client_id</code>
     * and <code>post_logout_redirect_uri</code> parameters) was received by the logout endpoint and the client
     * was identified. It is triggered before any logout session is created and before the user is logged out.
     * It is distinct from {@link #LOGOUT_REQUEST}, which is the event of the proprietary logout request with a
     * refresh token and of the front-channel logout requests sent to clients.
     */
    RP_INITIATED_LOGOUT_REQUEST,
}
