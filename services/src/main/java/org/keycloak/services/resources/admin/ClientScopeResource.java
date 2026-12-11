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
package org.keycloak.services.resources.admin;

import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

import org.keycloak.events.admin.OperationType;
import org.keycloak.events.admin.ResourceType;
import org.keycloak.models.ClientScopeModel;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.KeycloakSessionFactory;
import org.keycloak.models.ModelDuplicateException;
import org.keycloak.models.ModelException;
import org.keycloak.models.ModelIllegalStateException;
import org.keycloak.models.RealmModel;
import org.keycloak.models.utils.ModelToRepresentation;
import org.keycloak.models.utils.RepresentationToModel;
import org.keycloak.protocol.LoginProtocol;
import org.keycloak.protocol.LoginProtocolFactory;
import org.keycloak.protocol.ProtocolMapperUtils;
import org.keycloak.protocol.oidc.scope.CustomRegexScopeType;
import org.keycloak.protocol.oidc.scope.ParameterizedScopeTypeProvider;
import org.keycloak.representations.idm.ClientScopeRepresentation;
import org.keycloak.saml.common.util.StringUtil;
import org.keycloak.services.ErrorResponse;
import org.keycloak.services.ErrorResponseException;
import org.keycloak.services.resources.KeycloakOpenAPI;
import org.keycloak.services.resources.admin.fgap.AdminPermissionEvaluator;
import org.keycloak.utils.RegexUtils;

import org.eclipse.microprofile.openapi.annotations.Operation;
import org.eclipse.microprofile.openapi.annotations.extensions.Extension;
import org.eclipse.microprofile.openapi.annotations.media.Content;
import org.eclipse.microprofile.openapi.annotations.media.Schema;
import org.eclipse.microprofile.openapi.annotations.responses.APIResponse;
import org.eclipse.microprofile.openapi.annotations.responses.APIResponses;
import org.eclipse.microprofile.openapi.annotations.tags.Tag;
import org.jboss.logging.Logger;
import org.jboss.resteasy.reactive.NoCache;


/**
 * Base resource class for managing one particular client of a realm.
 *
 * @resource Client Scopes
 * @author <a href="mailto:bill@burkecentral.com">Bill Burke</a>
 * @version $Revision: 1 $
 */
@Extension(name = KeycloakOpenAPI.Profiles.ADMIN, value = "")
public class ClientScopeResource {
    protected static final Logger logger = Logger.getLogger(ClientScopeResource.class);
    protected RealmModel realm;
    private AdminPermissionEvaluator auth;
    private AdminEventBuilder adminEvent;
    protected ClientScopeModel clientScope;
    protected KeycloakSession session;
    protected final static Pattern scopeNamePattern = Pattern.compile("[\\x21\\x23-\\x5B\\x5D-\\x7E]+");

    public ClientScopeResource(RealmModel realm, AdminPermissionEvaluator auth, ClientScopeModel clientScope, KeycloakSession session, AdminEventBuilder adminEvent) {
        this.realm = realm;
        this.auth = auth;
        this.clientScope = clientScope;
        this.session = session;
        this.adminEvent = adminEvent.resource(ResourceType.CLIENT_SCOPE);
    }

    @Path("protocol-mappers")
    public ProtocolMappersResource getProtocolMappers() {
        AdminPermissionEvaluator.RequirePermissionCheck manageCheck = () -> auth.clients().requireManage(clientScope);
        AdminPermissionEvaluator.RequirePermissionCheck viewCheck = () -> auth.clients().requireView(clientScope);
        return new ProtocolMappersResource(session, clientScope, auth, adminEvent, manageCheck, viewCheck);
    }

    /**
     * Base path for managing the role scope mappings for the client scope
     *
     * @return
     */
    @Path("scope-mappings")
    public ScopeMappedResource getScopeMappedResource() {
        AdminPermissionEvaluator.RequirePermissionCheck manageCheck = () -> auth.clients().requireManage(clientScope);
        AdminPermissionEvaluator.RequirePermissionCheck viewCheck = () -> auth.clients().requireView(clientScope);
        return new ScopeMappedResource(realm, auth, clientScope, session, adminEvent, manageCheck, viewCheck);
    }

    /**
     * Update the client scope
     * @param rep
     * @return
     */
    @PUT
    @Consumes(MediaType.APPLICATION_JSON)
    @Tag(name = KeycloakOpenAPI.Admin.Tags.CLIENT_SCOPES)
    @Operation(summary = "Update the client scope")
    @APIResponses(value = {
        @APIResponse(responseCode = "204", description = "No Content"),
        @APIResponse(responseCode = "400", description = "Bad Request"),
        @APIResponse(responseCode = "403", description = "Forbidden"),
        @APIResponse(responseCode = "409", description = "Conflict")
    })
    public Response update(final ClientScopeRepresentation rep) {
        auth.clients().requireManageClientScopes();
        // Currently RepresentationToModel.updateClientScope does not update protocol mappers from representation,
        // but this check ensures the mapper-type allowlist is enforced in case updating protocol mappers is supported in the future.
        if (rep.getProtocolMappers() != null) {
            Set<String> changedMapperTypes = ProtocolMapperUtils.getChangedOrDeletedMapperTypes(
                    clientScope.getProtocolMappersStream(), rep.getProtocolMappers());
            if (!changedMapperTypes.isEmpty()) {
                ProtocolMappersResource.requireManageProtocolMappers(auth, realm, changedMapperTypes);
            }
        }
        rep.setId(clientScope.getId());
        if (rep.getProtocol() == null) {
            rep.setProtocol(clientScope.getProtocol());
        }
        if (rep.getName() == null) {
            // a partial update may omit the name; the protocol defaults and the name validation below need it
            rep.setName(clientScope.getName());
        }
        LoginProtocolFactory loginProtocolFactory = //
                (LoginProtocolFactory) session.getKeycloakSessionFactory().getProviderFactory(LoginProtocol.class,
                                                                                              rep.getProtocol());
        // Build the state the write below produces: stored attributes overlaid with the submission. The protocol
        // defaults are filled into that merged state, so a partial update keeps the stored values and only
        // attributes absent from both get a default (an explicit null clears the attribute).
        ClientScopeRepresentation effective = mergeEffectiveAttributes(rep, clientScope);
        Optional.ofNullable(loginProtocolFactory).ifPresent(lp -> lp.addClientScopeDefaults(effective));
        rep.setAttributes(effective.getAttributes());
        ClientScopeResource.validateClientScope(session, effective);
        ClientScopeResource.validateClientScopeGuiOrder(effective);
        validateParameterizedScopeUpdate(effective);
        try {
            RepresentationToModel.updateClientScope(rep, clientScope);
            adminEvent.operation(OperationType.UPDATE).resourcePath(session.getContext().getUri()).representation(rep).success();

            if (session.getTransactionManager().isActive()) {
                session.getTransactionManager().commit();
            }
            return Response.noContent().build();
        } catch (ModelDuplicateException e) {
            throw ErrorResponse.exists("Client Scope " + rep.getName() + " already exists");
        }
    }

    /**
     * Get representation of the client scope
     *
     * @return
     */
    @GET
    @NoCache
    @Produces(MediaType.APPLICATION_JSON)
    @Tag(name = KeycloakOpenAPI.Admin.Tags.CLIENT_SCOPES)
    @Operation(summary = "Get representation of the client scope")
    @APIResponses(value = {
        @APIResponse(responseCode = "200", description = "", content = @Content(schema = @Schema(implementation = ClientScopeRepresentation.class))),
        @APIResponse(responseCode = "403", description = "Forbidden")
    })
    public ClientScopeRepresentation getClientScope() {
        auth.clients().requireView(clientScope);

        return ModelToRepresentation.toRepresentation(clientScope);
    }

    /**
     * Delete the client scope
     */
    @DELETE
    @NoCache
    @Tag(name = KeycloakOpenAPI.Admin.Tags.CLIENT_SCOPES)
    @Operation(summary = "Delete the client scope")
    @APIResponses(value = {
        @APIResponse(responseCode = "204", description = "No Content"),
        @APIResponse(responseCode = "400", description = "Bad Request"),
        @APIResponse(responseCode = "403", description = "Forbidden"),
        @APIResponse(responseCode = "500", description = "Internal Server Error")
    })
    public Response deleteClientScope() {
        auth.clients().requireManage(clientScope);
        long clientScopesCount =  Arrays.stream(realm.getClientScopesStream().toArray()).count();
        if (clientScopesCount > 1) {
            try {
                realm.removeClientScope(clientScope.getId());
                adminEvent.operation(OperationType.DELETE).resourcePath(session.getContext().getUri()).success();
                return Response.noContent().build();
            } catch (ModelIllegalStateException e) {
                logger.error(e.getMessage(), e);
                throw ErrorResponse.error(e.getMessage(), Response.Status.INTERNAL_SERVER_ERROR);
            } catch (ModelException me) {
                throw ErrorResponse.error(me.getMessage(), Response.Status.BAD_REQUEST);
            }
        } else {
            throw ErrorResponse.error("You are not allowed to delete all the client scopes.", Response.Status.FORBIDDEN);
        }
    }

    /**
     * Performs some validation based on attributes combinations and format.
     * Validations differ based on whether the PARAMETERIZED_SCOPES feature is enabled or not
     * @param clientScope
     * @throws ErrorResponseException
     */
    public static void validateParameterizedClientScope(KeycloakSession session, ClientScopeRepresentation clientScope) throws ErrorResponseException {
        if (clientScope.getAttributes() == null) {
            return;
        }
        boolean isParameterized = Boolean.parseBoolean(clientScope.getAttributes().get(ClientScopeModel.IS_PARAMETERIZED_SCOPE));
        String regexp = clientScope.getAttributes().get(ClientScopeModel.PARAMETERIZED_SCOPE_REGEXP);
        String parameterType = clientScope.getAttributes().get(ClientScopeModel.PARAMETERIZED_SCOPE_TYPE);

        if (isParameterized) {
            if (StringUtil.isNullOrEmpty(parameterType)) {
                throw ErrorResponse.error("Parameterized scope must have a parameter type", Response.Status.BAD_REQUEST);
            }

            if (session.getProvider(ParameterizedScopeTypeProvider.class, parameterType) == null) {
                throw ErrorResponse.error(String.format("Invalid parameter type '%s'", parameterType), Response.Status.BAD_REQUEST);
            }

            if (CustomRegexScopeType.TYPE.equals(parameterType) && StringUtil.isNullOrEmpty(regexp)) {
                throw ErrorResponse.error("Custom parameterized scope type requires a regex pattern", Response.Status.BAD_REQUEST);
            }

            if (!StringUtil.isNullOrEmpty(regexp) && !RegexUtils.isValidRegex(regexp, RegexUtils.DEFAULT_MAX_LENGTH, false)) {
                throw ErrorResponse.error(String.format("Invalid regex for the Parameterized Scope regexp %1s", regexp), Response.Status.BAD_REQUEST);
            }
        }
    }

    public static void validateClientScopeName(String name) throws ErrorResponseException {
        if (!scopeNamePattern.matcher(name).matches()) {
            String message = String.format("Unexpected name \"%s\" for ClientScope", name);
            throw ErrorResponse.error(message, Response.Status.BAD_REQUEST);
        }
    }

    /**
     * Validates that the display order of the client scope, when set, is an integer.
     * A blank value is accepted because it means that the display order is not set.
     *
     * @param clientScope clientScope to validate
     * @throws ErrorResponseException if the display order is not an integer
     */
    public static void validateClientScopeGuiOrder(ClientScopeRepresentation clientScope) throws ErrorResponseException {
        if (clientScope.getAttributes() == null) {
            return;
        }
        String guiOrder = clientScope.getAttributes().get(ClientScopeModel.GUI_ORDER);
        if (guiOrder == null || guiOrder.trim().isEmpty()) {
            return;
        }
        try {
            Integer.parseInt(guiOrder);
        } catch (NumberFormatException e) {
            String message = String.format("Unexpected value \"%s\" for ClientScope attribute \"%s\", expected an integer", guiOrder, ClientScopeModel.GUI_ORDER);
            throw ErrorResponse.error(message, Response.Status.BAD_REQUEST);
        }
    }

    public static void validateClientScopeProtocol(KeycloakSession session, String protocol)
            throws ErrorResponseException {
        KeycloakSessionFactory sessionFactory = session.getKeycloakSessionFactory();
        Set<String> acceptedProtocols = sessionFactory.getProviderFactoriesStream(LoginProtocol.class)
                                                      .map(type -> (LoginProtocolFactory) type)
                                                      .map(LoginProtocolFactory::getId)
                                                      .collect(Collectors.toSet());

        if (protocol == null || !acceptedProtocols.contains(protocol)) {
            throw ErrorResponse.error("Unexpected protocol", Response.Status.BAD_REQUEST);
        }
    }

    /**
     * Validates client scope during creation or update
     *
     * @param session  the Keycloak session
     * @param clientScope clientScope to validate
     * @throws ErrorResponseException if error happens during client-scope validation
     */
    public static void validateClientScope(KeycloakSession session, ClientScopeRepresentation clientScope)
            throws ErrorResponseException {
        LoginProtocolFactory factory = (LoginProtocolFactory) session.getKeycloakSessionFactory().getProviderFactory(LoginProtocol.class, clientScope.getProtocol());
        if (factory != null) {
            factory.validateClientScope(session, clientScope);
        }
    }

    /**
     * Builds the representation of the client scope as the update will leave it: stored attributes overlaid with
     * the submission and the protocol defaults. An explicit {@code null} is kept as a null value; both validation
     * and {@code RepresentationToModel#updateClientScope} treat it as clearing the attribute.
     */
    private static ClientScopeRepresentation mergeEffectiveAttributes(ClientScopeRepresentation rep, ClientScopeModel clientScope) {
        ClientScopeRepresentation effective = new ClientScopeRepresentation();
        // validateCredentialConfigurationId excludes this scope from its uniqueness check by id, so carry it over
        effective.setId(rep.getId() != null ? rep.getId() : clientScope.getId());
        effective.setName(rep.getName() != null ? rep.getName() : clientScope.getName());
        effective.setDescription(rep.getDescription() != null ? rep.getDescription() : clientScope.getDescription());
        effective.setProtocol(rep.getProtocol());

        Map<String, String> attributes = new HashMap<>();
        if (clientScope.getAttributes() != null) {
            attributes.putAll(clientScope.getAttributes());
        }
        if (rep.getAttributes() != null) {
            attributes.putAll(rep.getAttributes());
        }
        effective.setAttributes(attributes);
        return effective;
    }

    /**
     * Makes sure that an update that makes a Client Scope Parameterized is rejected if the Client Scope is assigned
     * as a default scope — either to a client or as a realm-level default.
     * @param rep the effective {@link ClientScopeRepresentation} the update will persist.
     */
    public void validateParameterizedScopeUpdate(ClientScopeRepresentation rep) {
        validateClientScopeName(rep.getName());

        // Only check this if the representation has been sent to make it dynamic
        if (rep.getAttributes() != null
                && rep.getAttributes().getOrDefault(ClientScopeModel.IS_PARAMETERIZED_SCOPE, "false").equalsIgnoreCase("true")
                && !clientScope.isParameterizedScope()) {
            Optional<String> scopeModelOpt = realm.getClientsStream()
                    .flatMap(clientModel -> clientModel.getClientScopes(true).values().stream())
                    .map(ClientScopeModel::getId)
                    .filter(scopeId -> scopeId.equalsIgnoreCase(this.clientScope.getId()))
                    .findAny();
            // if it's present, it means that a client has this scope assigned as a default scope, so this scope can't be made parameterized
            if (scopeModelOpt.isPresent()) {
                throw ErrorResponse.error("This Client Scope can't be made parameterized as it's assigned to a Client as a Default Scope",
                        Response.Status.BAD_REQUEST);
            }

            // Also check realm-level default scopes — a scope that is a realm default would be automatically
            // assigned to new clients as a default scope, which is incompatible with parameterized scopes.
            boolean isRealmDefault = realm.getDefaultClientScopesStream(true)
                    .map(ClientScopeModel::getId)
                    .anyMatch(scopeId -> scopeId.equalsIgnoreCase(this.clientScope.getId()));
            if (isRealmDefault) {
                throw ErrorResponse.error("This Client Scope can't be made parameterized as it's assigned as a Realm Default Scope",
                        Response.Status.BAD_REQUEST);
            }
        }
        // after the previous validation, run the usual Parameterized Scope validations.
        validateParameterizedClientScope(session, rep);
    }
}
