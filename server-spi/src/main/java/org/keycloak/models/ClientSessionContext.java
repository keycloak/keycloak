/*
 * Copyright 2017 Red Hat, Inc. and/or its affiliates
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

package org.keycloak.models;

import java.util.Set;
import java.util.stream.Stream;

import org.keycloak.rar.AuthorizationRequestContext;

/**
 * Request-scoped context object
 *
 * @author <a href="mailto:mposolda@redhat.com">Marek Posolda</a>
 */
public interface ClientSessionContext {

    AuthenticatedClientSessionModel getClientSession();

    Set<String> getClientScopeIds();

    /**
     * Returns client scopes as a stream.
     * @return Stream of client scopes. Never returns {@code null}.
     */
    Stream<ClientScopeModel> getClientScopesStream();

    /**
     * @return true if offline token is requested
     */
    boolean isOfflineTokenRequested();

    /**
     * Returns all roles including composite ones as a stream.
     * @return Stream of {@link RoleModel}. Never returns {@code null}.
     */
    Stream<RoleModel> getRolesStream();

    /**
     * Returns protocol mappers as a stream.
     * @return Stream of protocol mappers. Never returns {@code null}.
     */
    Stream<ProtocolMapperModel> getProtocolMappersStream();

    String getScopeString();

    String getScopeString(boolean ignoreIncludeInTokenScope);

    /**
     * Returns the scope parameter used to create this context, before granted scopes are filtered, if available.
     * The default implementation returns the effective scopes instead.
     */
    default String getRequestedScopeString() {
        return getScopeString(true);
    }

    void setAttribute(String name, Object value);

    <T> T getAttribute(String attribute, Class<T> clazz);

    AuthorizationRequestContext getAuthorizationRequestContext();

}
