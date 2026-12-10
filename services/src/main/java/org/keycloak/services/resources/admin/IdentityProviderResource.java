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

import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

import org.keycloak.broker.provider.ConfigConstants;
import org.keycloak.broker.provider.IdentityProvider;
import org.keycloak.broker.provider.IdentityProviderFactory;
import org.keycloak.broker.provider.IdentityProviderMapper;
import org.keycloak.broker.social.SocialIdentityProvider;
import org.keycloak.common.Profile;
import org.keycloak.events.admin.OperationType;
import org.keycloak.events.admin.ResourceType;
import org.keycloak.models.AdminRoles;
import org.keycloak.models.GroupModel;
import org.keycloak.models.IdentityProviderMapperModel;
import org.keycloak.models.IdentityProviderModel;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.KeycloakSessionFactory;
import org.keycloak.models.ModelDuplicateException;
import org.keycloak.models.RealmModel;
import org.keycloak.models.RoleModel;
import org.keycloak.models.utils.KeycloakModelUtils;
import org.keycloak.models.utils.ModelToRepresentation;
import org.keycloak.models.utils.RepresentationToModel;
import org.keycloak.models.utils.StripSecretsUtils;
import org.keycloak.organization.utils.Organizations;
import org.keycloak.representations.idm.ComponentRepresentation;
import org.keycloak.representations.idm.IdentityProviderMapperRepresentation;
import org.keycloak.representations.idm.IdentityProviderMapperTypeRepresentation;
import org.keycloak.representations.idm.IdentityProviderRepresentation;
import org.keycloak.representations.idm.ManagementPermissionReference;
import org.keycloak.services.ErrorResponse;
import org.keycloak.services.resources.IdentityBrokerService;
import org.keycloak.services.resources.KeycloakOpenAPI;
import org.keycloak.services.resources.admin.fgap.AdminPermissionEvaluator;
import org.keycloak.services.resources.admin.fgap.AdminPermissionManagement;
import org.keycloak.services.resources.admin.fgap.AdminPermissions;
import org.keycloak.utils.ProfileHelper;

import org.eclipse.microprofile.openapi.annotations.Operation;
import org.eclipse.microprofile.openapi.annotations.extensions.Extension;
import org.eclipse.microprofile.openapi.annotations.parameters.Parameter;
import org.eclipse.microprofile.openapi.annotations.responses.APIResponse;
import org.eclipse.microprofile.openapi.annotations.responses.APIResponses;
import org.eclipse.microprofile.openapi.annotations.tags.Tag;
import org.jboss.logging.Logger;
import org.jboss.resteasy.reactive.NoCache;

import static jakarta.ws.rs.core.Response.Status.BAD_REQUEST;

/**
 * @resource Identity Providers
 * @author Pedro Igor
 */
@Extension(name = KeycloakOpenAPI.Profiles.ADMIN, value = "")
public class IdentityProviderResource {

    protected static final Logger logger = Logger.getLogger(IdentityProviderResource.class);

    private static final Pattern VAULT_EXPRESSION = Pattern.compile("^\\$\\{vault\\.(.+?)}$");
    private final AdminPermissionEvaluator auth;
    private final RealmModel realm;
    private final KeycloakSession session;
    private final IdentityProviderModel identityProviderModel;
    private final AdminEventBuilder adminEvent;

    public IdentityProviderResource(AdminPermissionEvaluator auth, RealmModel realm, KeycloakSession session, IdentityProviderModel identityProviderModel, AdminEventBuilder adminEvent) {
        this.realm = realm;
        this.session = session;
        this.identityProviderModel = identityProviderModel;
        this.auth = auth;
        this.adminEvent = adminEvent.resource(ResourceType.IDENTITY_PROVIDER);
    }

    /**
     * Get the identity provider
     *
     * @return
     */
    @GET
    @NoCache
    @Produces(MediaType.APPLICATION_JSON)
    @Tag(name = KeycloakOpenAPI.Admin.Tags.IDENTITY_PROVIDERS)
    @Operation( summary = "Get the identity provider")
    public IdentityProviderRepresentation getIdentityProvider() {
        this.auth.realm().requireViewIdentityProviders();

        if (identityProviderModel == null) {
            throw new jakarta.ws.rs.NotFoundException();
        }

        IdentityProviderRepresentation rep = StripSecretsUtils.stripSecrets(session, ModelToRepresentation.toRepresentation(session, realm, this.identityProviderModel));
        Organizations.filterOrganizationLinks(rep, session, auth);
        return rep;
    }

    /**
     * Delete the identity provider
     *
     * @return
     */
    @DELETE
    @NoCache
    @Tag(name = KeycloakOpenAPI.Admin.Tags.IDENTITY_PROVIDERS)
    @Operation( summary = "Delete the identity provider")
    public Response delete() {
        this.auth.realm().requireManageIdentityProviders();

        if (identityProviderModel == null) {
            throw new jakarta.ws.rs.NotFoundException();
        }

        String alias = this.identityProviderModel.getAlias();
        session.users().preRemove(realm, identityProviderModel);
        session.identityProviders().remove(alias);

        realm.getIdentityProviderMappersByAliasStream(alias)
                .collect(Collectors.toList()).forEach(realm::removeIdentityProviderMapper);

        adminEvent.operation(OperationType.DELETE).resourcePath(session.getContext().getUri()).success();

        return Response.noContent().build();
    }

    /**
     * Update the identity provider
     *
     * @param providerRep
     * @return
     */
    @PUT
    @Consumes(MediaType.APPLICATION_JSON)
    @NoCache
    @Tag(name = KeycloakOpenAPI.Admin.Tags.IDENTITY_PROVIDERS)
    @Operation( summary = "Update the identity provider")
    @APIResponses(value = {
        @APIResponse(responseCode = "204", description = "No Content"),
        @APIResponse(responseCode = "400", description = "Bad Request"),
        @APIResponse(responseCode = "409", description = "Conflict")
    })
    public Response update(IdentityProviderRepresentation providerRep) {
        this.auth.realm().requireManageIdentityProviders();

        if (identityProviderModel == null) {
            throw new jakarta.ws.rs.NotFoundException();
        }

        try {
            updateIdpFromRep(providerRep, realm, session);

            adminEvent.operation(OperationType.UPDATE).resourcePath(session.getContext().getUri()).representation(providerRep).success();

            return Response.noContent().build();
        } catch (IllegalArgumentException e) {
            String message = e.getMessage();

            if (message == null) {
                message = "Invalid request";
            }

            if (logger.isDebugEnabled()) {
                logger.debug(message, e);
            }

            throw ErrorResponse.error(message, BAD_REQUEST);
        } catch (ModelDuplicateException e) {
            throw ErrorResponse.exists("Identity Provider " + providerRep.getAlias() + " already exists");
        }
    }

    private void updateIdpFromRep(IdentityProviderRepresentation providerRep, RealmModel realm, KeycloakSession session) {

        if (!identityProviderModel.getInternalId().equals(providerRep.getInternalId())) {
            providerRep.setInternalId(identityProviderModel.getInternalId());
        }

        String oldProviderAlias = identityProviderModel.getAlias();
        if (providerRep.getAlias() != null && !oldProviderAlias.equals(providerRep.getAlias())) {
            throw new IllegalArgumentException("Identity Provider alias cannot be changed");
        }

        // providerId selects the config subtype used for masked-secret reuse checks, but persistence
        // does not update providerId. Reject mismatches so a caller cannot bypass OIDC/OAuth2 guards
        // by submitting another provider type (for example saml) with a changed token destination.
        if (providerRep.getProviderId() != null
                && !Objects.equals(identityProviderModel.getProviderId(), providerRep.getProviderId())) {
            throw new IllegalArgumentException("Identity Provider providerId cannot be changed");
        }

        // organization-related information should not be processed by non-organization API
        Organizations.stripOrganizationId(providerRep);

        IdentityProviderModel updated = RepresentationToModel.toModel(realm, providerRep, session);

        if (updated.getConfig() != null && ComponentRepresentation.SECRET_VALUE.equals(updated.getConfig().get("clientSecret"))) {
            // Invoke on `updated`: it comes from RepresentationToModel / createConfig() and is the
            // provider-specific subclass that may reject reuse when destination fields change.
            // The stored identityProviderModel is often a plain IdentityProviderModel from cache.
            if (updated.canReuseMaskedClientSecret(identityProviderModel)) {
                updated.getConfig().put("clientSecret", identityProviderModel.getConfig() != null
                        ? identityProviderModel.getConfig().get("clientSecret") : null);
            } else {
                // Sensitive destination/auth fields changed — require re-entry (same pattern as LDAP)
                throw new IllegalArgumentException(
                        "Client secret must be re-entered when the token URL, client ID, authentication method, or related destination settings are changed");
            }
        }

        requireManageRealmForVaultExpressions(auth, providerRep.getConfig(), identityProviderModel.getConfig());

        String clientSecret = updated.getConfig() == null ? null : updated.getConfig().get("clientSecret");
        if (!auth.hasOneAdminRole(AdminRoles.MANAGE_REALM)
                && clientSecret != null && VAULT_EXPRESSION.matcher(clientSecret).matches()
                && !updated.canReuseMaskedClientSecret(identityProviderModel)) {
            throw ErrorResponse.error("Only users with '" + AdminRoles.MANAGE_REALM
                            + "' role can change the destination or authentication settings of a vault-backed client secret.",
                    Response.Status.FORBIDDEN);
        }

        if (!auth.hasOneAdminRole(AdminRoles.MANAGE_REALM)) {
            if (updated.isAllowAdminRoleMapping() != identityProviderModel.isAllowAdminRoleMapping()) {
                throw ErrorResponse.error("Only users with '" + AdminRoles.MANAGE_REALM
                        + "' role can change the '" + IdentityProviderModel.ALLOW_ADMIN_ROLE_MAPPING + "' setting.",
                        Response.Status.FORBIDDEN);
            }
        }

        session.identityProviders().update(updated);
        // update in case of legacy hide on login attr was used.
        providerRep.setHideOnLogin(updated.isHideOnLogin());
    }

    /**
     * Vault keys are shared by every component of a realm, so a vault expression in an identity provider configuration
     * can resolve a secret that belongs to another component (for example a client). Only administrators with
     * {@code manage-realm} may set a new or changed vault expression.
     *
     * @param newConfig      the submitted configuration
     * @param existingConfig the stored configuration, or {@code null} when the identity provider is being created
     */
    static void requireManageRealmForVaultExpressions(AdminPermissionEvaluator auth, Map<String, String> newConfig,
            Map<String, String> existingConfig) {
        if (newConfig == null || auth.hasOneAdminRole(AdminRoles.MANAGE_REALM)) {
            return;
        }

        for (Map.Entry<String, String> entry : newConfig.entrySet()) {
            String value = entry.getValue();
            if (value != null && VAULT_EXPRESSION.matcher(value).matches()
                    && (existingConfig == null || !Objects.equals(value, existingConfig.get(entry.getKey())))) {
                throw ErrorResponse.error("Only users with '" + AdminRoles.MANAGE_REALM
                        + "' role can set vault expressions in the identity provider configuration.",
                        Response.Status.FORBIDDEN);
            }
        }
    }

    private IdentityProviderFactory<?> getIdentityProviderFactory() {
        String providerId = identityProviderModel.getProviderId();
        return Stream.concat(session.getKeycloakSessionFactory().getProviderFactoriesStream(IdentityProvider.class),
                session.getKeycloakSessionFactory().getProviderFactoriesStream(SocialIdentityProvider.class))
                .filter(providerFactory -> Objects.equals(providerFactory.getId(), providerId))
                .map(IdentityProviderFactory.class::cast)
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("IDP not found by Provider ID: " + providerId));
    }

    /**
     * Export public broker configuration for identity provider
     *
     * @param format Format to use
     * @return
     */
    @GET
    @Path("export")
    @NoCache
    @Tag(name = KeycloakOpenAPI.Admin.Tags.IDENTITY_PROVIDERS)
    @Operation( summary = "Export public broker configuration for identity provider")
    public Response export(@Parameter(description = "Format to use") @QueryParam("format") String format) {
        this.auth.realm().requireViewIdentityProviders();

        if (identityProviderModel == null) {
            throw new jakarta.ws.rs.NotFoundException();
        }

        try {
            return createIdentityProviderInstance().export(session.getContext().getUri(), realm, format);
        } catch (Exception e) {
            throw ErrorResponse.error("Could not export public broker configuration for identity provider [" + identityProviderModel.getProviderId() + "].", Response.Status.NOT_FOUND);
        }
    }

    private IdentityProvider<?> createIdentityProviderInstance() {
        IdentityProviderFactory<?> factory = getIdentityProviderFactory();
        return factory.create(session, identityProviderModel);
    }

    /**
     * Get mapper types for identity provider
     */
    @GET
    @Path("mapper-types")
    @NoCache
    @Tag(name = KeycloakOpenAPI.Admin.Tags.IDENTITY_PROVIDERS)
    @Operation( summary = "Get mapper types for identity provider")
    public Map<String, IdentityProviderMapperTypeRepresentation> getMapperTypes() {
        this.auth.realm().requireViewIdentityProviders();

        if (identityProviderModel == null) {
            throw new jakarta.ws.rs.NotFoundException();
        }

        IdentityProvider<?> identityProviderInstance = createIdentityProviderInstance();
        KeycloakSessionFactory sessionFactory = session.getKeycloakSessionFactory();
        return sessionFactory.getProviderFactoriesStream(IdentityProviderMapper.class)
                .map(IdentityProviderMapper.class::cast)
                .filter(identityProviderInstance::isMapperSupported)
                .map(mapper -> {
                    IdentityProviderMapperTypeRepresentation rep = new IdentityProviderMapperTypeRepresentation();
                    rep.setId(mapper.getId());
                    rep.setCategory(mapper.getDisplayCategory());
                    rep.setName(mapper.getDisplayType());
                    rep.setHelpText(mapper.getHelpText());
                    rep.setProperties(mapper.getConfigProperties().stream()
                            .map(ModelToRepresentation::toRepresentation)
                            .collect(Collectors.toList()));
                    return rep;
                })
                .collect(Collectors.toMap(IdentityProviderMapperTypeRepresentation::getId, Function.identity()));
    }

    /**
     * Get mappers for identity provider
     */
    @GET
    @Path("mappers")
    @Produces(MediaType.APPLICATION_JSON)
    @NoCache
    @Tag(name = KeycloakOpenAPI.Admin.Tags.IDENTITY_PROVIDERS)
    @Operation( summary = "Get mappers for identity provider")
    public Stream<IdentityProviderMapperRepresentation> getMappers() {
        this.auth.realm().requireViewIdentityProviders();

        if (identityProviderModel == null) {
            throw new jakarta.ws.rs.NotFoundException();
        }

        return session.identityProviders().getMappersByAliasStream(identityProviderModel.getAlias())
                .map(ModelToRepresentation::toRepresentation);
    }

    /**
     * Add a mapper to identity provider
     *
     * @param mapper
     * @return
     */
    @POST
    @Path("mappers")
    @Consumes(MediaType.APPLICATION_JSON)
    @Tag(name = KeycloakOpenAPI.Admin.Tags.IDENTITY_PROVIDERS)
    @Operation( summary = "Add a mapper to identity provider")
    public Response addMapper(IdentityProviderMapperRepresentation mapper) {
        this.auth.realm().requireManageIdentityProviders();

        if (identityProviderModel == null) {
            throw new jakarta.ws.rs.NotFoundException();
        }

        // Reject attempts to bind the mapper to a different identity provider than the one from the request path.
        validateMapperRepresenationIdentityProviderAlias(mapper);
        IdentityProviderMapperModel model = RepresentationToModel.toModel(mapper);
        // the mapper belongs to the identity provider from the path, whatever alias the representation carries
        model.setIdentityProviderAlias(identityProviderModel.getAlias());

        // Reject attempts with mixed group types (e.g a realm group and an organization group) in one request.
        validateMapperGroupTypeConsistency(model);

        Organizations.validateGroupMapperOrganization(session, identityProviderModel, model);
        Organizations.checkGroupMapperOrgPermission(session, model, auth);
        validateMapperAdminRoleMapping(model);

        try {
//            model = realm.addIdentityProviderMapper(model);
            model = session.identityProviders().createMapper(model);
        } catch (Exception e) {
            throw ErrorResponse.error("Failed to add mapper '" + model.getName() + "' to identity provider [" + identityProviderModel.getProviderId() + "].", Response.Status.BAD_REQUEST);
        }

        adminEvent.operation(OperationType.CREATE).resource(ResourceType.IDENTITY_PROVIDER_MAPPER).resourcePath(session.getContext().getUri(), model.getId())
            .representation(mapper).success();

        return Response.created(session.getContext().getUri().getAbsolutePathBuilder().path(model.getId()).build()).build();

    }

    /**
     * Get mapper by id for the identity provider
     *
     * @param id
     * @return
     */
    @GET
    @NoCache
    @Path("mappers/{id}")
    @Produces(MediaType.APPLICATION_JSON)
    @Tag(name = KeycloakOpenAPI.Admin.Tags.IDENTITY_PROVIDERS)
    @Operation( summary = "Get mapper by id for the identity provider")
    public IdentityProviderMapperRepresentation getMapperById(@PathParam("id") String id) {
        this.auth.realm().requireViewIdentityProviders();

        if (identityProviderModel == null) {
            throw new jakarta.ws.rs.NotFoundException();
        }

        IdentityProviderMapperModel model = session.identityProviders().getMapperById(id);
        if (model == null) throw new NotFoundException("Model not found");
        return ModelToRepresentation.toRepresentation(model);
    }

    /**
     * Update a mapper for the identity provider
     *
     * @param id Mapper id
     * @param rep
     */
    @PUT
    @NoCache
    @Path("mappers/{id}")
    @Consumes(MediaType.APPLICATION_JSON)
    @Tag(name = KeycloakOpenAPI.Admin.Tags.IDENTITY_PROVIDERS)
    @Operation( summary = "Update a mapper for the identity provider")
    public void update(@Parameter(description = "Mapper id") @PathParam("id") String id, IdentityProviderMapperRepresentation rep) {
        this.auth.realm().requireManageIdentityProviders();

        if (identityProviderModel == null) {
            throw new jakarta.ws.rs.NotFoundException();
        }

        IdentityProviderMapperModel model = session.identityProviders().getMapperById(id);
        if (model == null || !identityProviderModel.getAlias().equals(model.getIdentityProviderAlias())) {
            throw new NotFoundException("Model not found");
        }
        // Reject attempts to retarget the update to a different identity provider or mapper via the representation.
        validateMapperRepresenationIdentityProviderAlias(rep);
        if (rep.getId() == null || !id.equals(rep.getId())) {
            throw ErrorResponse.error("The mapper id in the representation [" + rep.getId()
                    + "] does not match the mapper id from the request path [" + id + "].", Response.Status.BAD_REQUEST);
        }
        // check permission for existing model
        Organizations.checkGroupMapperOrgPermission(session, model, auth);

        model = RepresentationToModel.toModel(rep);
        model.setId(id);
        model.setIdentityProviderAlias(identityProviderModel.getAlias());

        // Reject attempts with mixed group types (e.g a realm group and an organization group) in one request.
        validateMapperGroupTypeConsistency(model);

        Organizations.validateGroupMapperOrganization(session, identityProviderModel, model);
        Organizations.checkGroupMapperOrgPermission(session, model, auth);
        validateMapperAdminRoleMapping(model);

        session.identityProviders().updateMapper(model);
        adminEvent.operation(OperationType.UPDATE).resource(ResourceType.IDENTITY_PROVIDER_MAPPER).resourcePath(session.getContext().getUri()).representation(rep).success();

    }

    /**
     * Delete a mapper for the identity provider
     *
     * @param id Mapper id
     */
    @DELETE
    @NoCache
    @Path("mappers/{id}")
    @Tag(name = KeycloakOpenAPI.Admin.Tags.IDENTITY_PROVIDERS)
    @Operation( summary = "Delete a mapper for the identity provider")
    public void delete(@Parameter(description = "Mapper id") @PathParam("id") String id) {
        this.auth.realm().requireManageIdentityProviders();

        if (identityProviderModel == null) {
            throw new jakarta.ws.rs.NotFoundException();
        }

        IdentityProviderMapperModel model = session.identityProviders().getMapperById(id);
        if (model == null) throw new NotFoundException("Model not found");
        Organizations.checkGroupMapperOrgPermission(session, model, auth);
        session.identityProviders().removeMapper(model);
        adminEvent.operation(OperationType.DELETE).resource(ResourceType.IDENTITY_PROVIDER_MAPPER).resourcePath(session.getContext().getUri()).success();

    }

    /**
     * Return object stating whether client Authorization permissions have been initialized or not and a reference
     *
     * @return
     */
    @Path("management/permissions")
    @GET
    @Produces(MediaType.APPLICATION_JSON)
    @NoCache
    @Tag(name = KeycloakOpenAPI.Admin.Tags.IDENTITY_PROVIDERS)
    @Operation( summary = "Return object stating whether client Authorization permissions have been initialized or not and a reference")
    public ManagementPermissionReference getManagementPermissions() {
        ProfileHelper.requireFeature(Profile.Feature.ADMIN_FINE_GRAINED_AUTHZ);
        this.auth.realm().requireViewIdentityProviders();

        if (identityProviderModel == null) {
            throw new jakarta.ws.rs.NotFoundException();
        }

        AdminPermissionManagement permissions = AdminPermissions.management(session, realm);
        if (!permissions.idps().isPermissionsEnabled(identityProviderModel)) {
            return new ManagementPermissionReference();
        }
        return toMgmtRef(identityProviderModel, permissions);
    }

    private ManagementPermissionReference toMgmtRef(IdentityProviderModel model, AdminPermissionManagement permissions) {
        ManagementPermissionReference ref = new ManagementPermissionReference();
        ref.setEnabled(true);
        ref.setResource(permissions.idps().resource(model).getId());
        ref.setScopePermissions(permissions.idps().getPermissions(model));
        return ref;
    }


    /**
     * Return object stating whether client Authorization permissions have been initialized or not and a reference
     *
     *
     * @return initialized manage permissions reference
     */
    @Path("management/permissions")
    @PUT
    @Produces(MediaType.APPLICATION_JSON)
    @Consumes(MediaType.APPLICATION_JSON)
    @NoCache
    @Tag(name = KeycloakOpenAPI.Admin.Tags.IDENTITY_PROVIDERS)
    @Operation( summary = "Return object stating whether client Authorization permissions have been initialized or not and a reference")
    public ManagementPermissionReference setManagementPermissionsEnabled(ManagementPermissionReference ref) {
        ProfileHelper.requireFeature(Profile.Feature.ADMIN_FINE_GRAINED_AUTHZ);
        this.auth.realm().requireManageIdentityProviders();
        AdminPermissionManagement permissions = AdminPermissions.management(session, realm);

        if (identityProviderModel == null) {
            throw new jakarta.ws.rs.NotFoundException();
        }

        permissions.idps().setPermissionsEnabled(identityProviderModel, ref.isEnabled());
        if (ref.isEnabled()) {
            return toMgmtRef(identityProviderModel, permissions);
        } else {
            return new ManagementPermissionReference();
        }
    }

    @GET
    @Path("reload-keys")
    @Produces(MediaType.APPLICATION_JSON)
    @NoCache
    @Tag(name = KeycloakOpenAPI.Admin.Tags.IDENTITY_PROVIDERS)
    @Operation(summary = "Reaload keys for the identity provider if the provider supports it, \"true\" is returned if reload was performed, \"false\" if not.")
    public boolean reloadKeys() {
        this.auth.realm().requireManageIdentityProviders();

        if (identityProviderModel == null) {
            throw new jakarta.ws.rs.NotFoundException();
        }

        IdentityProvider<?> provider = IdentityBrokerService.getIdentityProvider(session, identityProviderModel.getAlias());
        return provider.reloadKeys();
    }

    private void validateMapperRepresenationIdentityProviderAlias(IdentityProviderMapperRepresentation rep) {
        String mapperAlias = rep.getIdentityProviderAlias();
        if (mapperAlias == null || !identityProviderModel.getAlias().equals(mapperAlias)) {
            throw ErrorResponse.error("The identity provider alias in the mapper representation [" + mapperAlias
                    + "] does not match the identity provider from the request path [" + identityProviderModel.getAlias() + "].",
                    Response.Status.BAD_REQUEST);
        }
    }

    private void validateMapperAdminRoleMapping(IdentityProviderMapperModel mapperModel) {
        if (mapperModel.getConfig() == null) {
           throw ErrorResponse.error("Mapper config must not be null.", Response.Status.BAD_REQUEST);
        }

        if (mapperGrantsAdminRole(mapperModel) || mapperJoinsAdminGroup(mapperModel)) {
            if (!identityProviderModel.isAllowAdminRoleMapping()) {
                throw ErrorResponse.error("This identity provider is not configured to allow granting admin roles via mappers. "
                        + "A realm administrator must enable the '" + IdentityProviderModel.ALLOW_ADMIN_ROLE_MAPPING + "' setting on this identity provider.",
                        Response.Status.FORBIDDEN);
            }
        }
    }

    private boolean mapperGrantsAdminRole(IdentityProviderMapperModel mapperModel) {
        String roleName = mapperModel.getConfig().get(ConfigConstants.ROLE);
        if (roleName == null || roleName.trim().isEmpty()) {
            return false;
        }
        RoleModel role = KeycloakModelUtils.getRoleFromString(session, realm, roleName);
        return role != null && AdminRoles.isAdminRoleOrComposite(role);
    }

    private boolean mapperJoinsAdminGroup(IdentityProviderMapperModel mapperModel) {
        String groupPathList = mapperModel.getConfig().get(ConfigConstants.GROUP);
        if (groupPathList == null || groupPathList.trim().isEmpty()) {
            return false;
        }

        var shouldJoinGroup = false;
        final var groups = groupPathList.split(",");
        for (String groupPath : groups) {
            GroupModel group = GroupModel.Type.ORGANIZATION.name().equals(mapperModel.getConfig().get(ConfigConstants.GROUP_TYPE))
                    ? KeycloakModelUtils.findGroupByPath(session, realm,
                    KeycloakModelUtils.getOrganizationForIdpMapper(session, mapperModel, identityProviderModel), groupPath)
                    : KeycloakModelUtils.findGroupByPath(session, realm, groupPath);

            if (!shouldJoinGroup) {
                shouldJoinGroup =  group != null && AdminRoles.groupHasAdminRoles(group);
            }
        }

        return shouldJoinGroup;
    }

    private void validateMapperGroupTypeConsistency(IdentityProviderMapperModel mapperModel) {
        if (mapperModel.getConfig() == null) {
            throw ErrorResponse.error("Mapper config must not be null.", Response.Status.BAD_REQUEST);
        }

        final var groupPathList = mapperModel.getConfig().get(ConfigConstants.GROUP);
        if (groupPathList == null || groupPathList.isBlank()) {
            return;
        }

        final var groups = groupPathList.split(",");
        final var groupType = mapperModel.getConfig().get(ConfigConstants.GROUP_TYPE);
        if ("REALM".equals(groupType)) {
            for (String groupPath: groups) {
                final var group = KeycloakModelUtils.findGroupByPath(session, realm, groupPath);
                if (group == null) {
                    throw ErrorResponse.error("Group '" + groupPath + "' does not exist in the realm.", Response.Status.BAD_REQUEST);
                }
            }
        }

        if ("ORGANIZATION".equals(groupType)) {
            for (String groupPath: groups) {
                final var group = KeycloakModelUtils.findGroupByPath(session, realm,
                        KeycloakModelUtils.getOrganizationForIdpMapper(session, mapperModel, identityProviderModel), groupPath);
                if (group == null) {
                    throw ErrorResponse.error("Group '" + groupPath + "' does not exist in any organization.", Response.Status.BAD_REQUEST);
                }
            }
        }
    }
}
