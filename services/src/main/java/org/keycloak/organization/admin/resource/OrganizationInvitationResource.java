/*
 * Copyright 2024 Red Hat, Inc. and/or its affiliates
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
package org.keycloak.organization.admin.resource;

import java.net.URI;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.ForbiddenException;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.Response.Status;
import jakarta.ws.rs.core.UriBuilder;

import org.keycloak.OAuth2Constants;
import org.keycloak.authentication.actiontoken.inviteorg.InviteOrgActionToken;
import org.keycloak.common.util.MultivaluedHashMap;
import org.keycloak.common.util.UriUtils;
import org.keycloak.email.EmailException;
import org.keycloak.email.EmailTemplateProvider;
import org.keycloak.events.admin.OperationType;
import org.keycloak.events.admin.ResourceType;
import org.keycloak.jose.jws.JWSInput;
import org.keycloak.models.ClientModel;
import org.keycloak.models.Constants;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.OrganizationInvitationModel;
import org.keycloak.models.OrganizationInvitationModel.Filter;
import org.keycloak.models.OrganizationModel;
import org.keycloak.models.RealmModel;
import org.keycloak.models.UserModel;
import org.keycloak.organization.InvitationManager;
import org.keycloak.organization.OrganizationProvider;
import org.keycloak.protocol.oidc.OIDCLoginProtocol;
import org.keycloak.protocol.oidc.OIDCLoginProtocolService;
import org.keycloak.protocol.oidc.utils.OIDCResponseType;
import org.keycloak.protocol.oidc.utils.RedirectUtils;
import org.keycloak.representations.JsonWebToken;
import org.keycloak.representations.idm.OrganizationInvitationRepresentation;
import org.keycloak.services.ErrorResponse;
import org.keycloak.services.ServicesLogger;
import org.keycloak.services.Urls;
import org.keycloak.services.resources.KeycloakOpenAPI;
import org.keycloak.services.resources.LoginActionsService;
import org.keycloak.services.resources.admin.AdminRoot;
import org.keycloak.services.resources.admin.AdminEventBuilder;
import org.keycloak.services.resources.admin.fgap.AdminPermissionEvaluator;
import org.keycloak.services.util.ResolveRelative;
import org.keycloak.services.validation.Validation;
import org.keycloak.storage.adapter.InMemoryUserAdapter;
import org.keycloak.utils.StringUtil;

import org.eclipse.microprofile.openapi.annotations.Operation;
import org.eclipse.microprofile.openapi.annotations.extensions.Extension;
import org.eclipse.microprofile.openapi.annotations.responses.APIResponse;
import org.eclipse.microprofile.openapi.annotations.responses.APIResponses;
import org.eclipse.microprofile.openapi.annotations.tags.Tag;

import static org.keycloak.representations.idm.OrganizationInvitationRepresentation.Status.EXPIRED;
import static org.keycloak.representations.idm.OrganizationInvitationRepresentation.Status.PENDING;


/**
 * @author <a href="mailto:psilva@redhat.com">Pedro Igor</a>
 */
@Extension(name = KeycloakOpenAPI.Profiles.ADMIN, value = "")
@Tag(name = KeycloakOpenAPI.Admin.Tags.ORGANIZATIONS)
public class OrganizationInvitationResource {

    private final KeycloakSession session;
    private final RealmModel realm;
    private final OrganizationModel organization;
    private final AdminEventBuilder adminEvent;
    private final AdminPermissionEvaluator auth;

    public OrganizationInvitationResource(KeycloakSession session, OrganizationModel organization, AdminEventBuilder adminEvent, AdminPermissionEvaluator auth) {
        this.session = session;
        this.realm = session.getContext().getRealm();
        this.organization = organization;
        this.adminEvent = adminEvent.resource(ResourceType.ORGANIZATION_MEMBERSHIP);
        this.auth = auth;
    }

    public Response inviteUser(String email, String firstName, String lastName, String clientId) {
        auth.orgs().requireManage(organization);

        if (!organization.isEnabled()) {
            throw ErrorResponse.error("Organization is disabled", Status.BAD_REQUEST);
        }

        if (StringUtil.isBlank(email)) {
            throw ErrorResponse.error("Email is required to invite a member", Status.BAD_REQUEST);
        }

        email = email.trim().toLowerCase();
        if (!Validation.isEmailValid(email)) {
            throw ErrorResponse.error("Invalid email format", Status.BAD_REQUEST);
        }

        InvitationTarget invitationTarget = resolveInvitationTarget(clientId);

        OrganizationProvider invitationProvider = session.getProvider(OrganizationProvider.class);
        InvitationManager invitationManager = invitationProvider.getInvitationManager();
        OrganizationInvitationModel existingInvitation = invitationManager.getByEmail(organization, email);

        if (existingInvitation != null) {
            if (!existingInvitation.isExpired()) {
                throw ErrorResponse.error("User already has a pending invitation", Status.CONFLICT);
            } else {
                invitationManager.remove(existingInvitation.getId());
            }
        }

        UserModel user = session.users().getUserByEmail(realm, email);

        if (user != null) {
            if (organization.isMember(user)) {
                throw ErrorResponse.error("User already a member of the organization", Status.CONFLICT);
            }

            return sendInvitation(user, invitationTarget);
        }

        // Create temporary user for new registrations
        user = new InMemoryUserAdapter(session, realm, null);
        user.setEmail(email);

        if (firstName != null && lastName != null) {
            user.setFirstName(firstName);
            user.setLastName(lastName);
        }

        return sendInvitation(user, invitationTarget);
    }

    public Response inviteExistingUser(String id, String clientId) {
        auth.orgs().requireManage(organization);

        if (!organization.isEnabled()) {
            throw ErrorResponse.error("Organization is disabled", Status.BAD_REQUEST);
        }

        if (StringUtil.isBlank(id)) {
            throw new BadRequestException("To invite a member you need to provide the user id");
        }

        UserModel user = session.users().getUserById(realm, id);

        if (user == null) {
            throw auth.users().canQuery() ?
                    ErrorResponse.error("User does not exist", Status.BAD_REQUEST) :
                    new ForbiddenException();
        }

        if (StringUtil.isBlank(user.getEmail())) {
            throw ErrorResponse.error("User does not have an email address", Status.BAD_REQUEST);
        }

        return sendInvitation(user, resolveInvitationTarget(clientId));
    }

    private Response sendInvitation(UserModel user, InvitationTarget invitationTarget) {
        OrganizationProvider provider = session.getProvider(OrganizationProvider.class);
        InvitationManager invitationManager = provider.getInvitationManager();
        // Create persistent invitation record
        OrganizationInvitationModel invitation = invitationManager.create(
            organization,
            user.getEmail(),
            user.getFirstName(),
            user.getLastName()
        );

        String link = user.getId() == null ?
            createRegistrationLink(user, invitation, invitationTarget) :
            createInvitationLink(user, invitation, invitationTarget);
        invitation.setInviteLink(link);

        try {
            session.getProvider(EmailTemplateProvider.class)
                    .setRealm(realm)
                    .setUser(user)
                    .sendOrgInviteEmail(organization, link, TimeUnit.SECONDS.toMinutes(getActionTokenLifespan()));
        } catch (EmailException e) {
            ServicesLogger.LOGGER.failedToSendEmail(e);
            throw ErrorResponse.error("Failed to send invite email", Status.INTERNAL_SERVER_ERROR);
        }

        adminEvent.operation(OperationType.ACTION)
                .representation(toMinimalRepresentation(invitation))
                .resourcePath(session.getContext().getUri())
                .success();

        URI location = AdminRoot.realmsUrl(session.getContext().getUri())
                .path(realm.getName())
                .path("organizations")
                .path(organization.getId())
                .path("invitations")
                .path(invitation.getId())
                .build();
        return Response.created(location).build();
    }

    private int getActionTokenLifespan() {
        return realm.getActionTokenGeneratedByAdminLifespan();
    }

    private String createInvitationLink(UserModel user, OrganizationInvitationModel invitation, InvitationTarget invitationTarget) {
        return LoginActionsService.actionTokenProcessor(session.getContext().getUri())
                .queryParam("key", createToken(user, invitation, invitationTarget))
                .build(realm.getName()).toString();
    }

    private String createRegistrationLink(UserModel user, OrganizationInvitationModel invitation, InvitationTarget invitationTarget) {
        UriBuilder builder = OIDCLoginProtocolService.registrationsUrl(session.getContext().getUri().getBaseUriBuilder())
                .queryParam(OAuth2Constants.RESPONSE_TYPE, OIDCResponseType.CODE)
                .queryParam(Constants.CLIENT_ID, invitationTarget.clientId)
                .queryParam(Constants.TOKEN, createToken(user, invitation, invitationTarget));

        // the registration endpoint only fills in a missing redirect_uri when the client has exactly one redirect URI,
        // so pass the resolved redirect URI explicitly. Only append it when it is a valid redirect URI for the client:
        // a client base URL that is not itself a registered redirect URI must not override the single-redirect-URI fallback.
        if (!StringUtil.isBlank(invitationTarget.redirectUri)) {
            ClientModel client = realm.getClientByClientId(invitationTarget.clientId);
            String validRedirectUri = client == null ? null
                    : RedirectUtils.verifyRedirectUri(session, invitationTarget.redirectUri, client);
            if (validRedirectUri != null) {
                builder.queryParam(OAuth2Constants.REDIRECT_URI, validRedirectUri);
            }
        }

        return builder.buildFromMap(Map.of("realm", realm.getName(), "protocol", OIDCLoginProtocol.LOGIN_PROTOCOL)).toString();
    }

    private String createToken(UserModel user, OrganizationInvitationModel invitation, InvitationTarget invitationTarget) {
        InviteOrgActionToken token = new InviteOrgActionToken(user.getId(), invitation.getExpiresAt(), user.getEmail(), invitationTarget.clientId);

        token.setOrgId(organization.getId());
        token.id(invitation.getId());
        token.setRedirectUri(invitationTarget.redirectUri);

        return token.serialize(session, realm, session.getContext().getUri());
    }

    private InvitationTarget resolveInvitationTarget(String clientId) {
        clientId = StringUtil.isBlank(clientId) ? null : clientId.trim();

        if (clientId == null) {
            clientId = Constants.ACCOUNT_MANAGEMENT_CLIENT_ID;
        }

        ClientModel client = realm.getClientByClientId(clientId);

        if (client == null) {
            throw ErrorResponse.error("Client doesn't exist", Status.BAD_REQUEST);
        }

        if (!client.isEnabled()) {
            throw ErrorResponse.error("Client is not enabled", Status.BAD_REQUEST);
        }

        if (client.getProtocol() != null && !OIDCLoginProtocol.LOGIN_PROTOCOL.equals(client.getProtocol())) {
            throw ErrorResponse.error("Client must use the openid-connect protocol", Status.BAD_REQUEST);
        }

        if (client.isBearerOnly()) {
            throw ErrorResponse.error("Bearer-only clients cannot be used for invitations", Status.BAD_REQUEST);
        }

        return new InvitationTarget(client.getClientId(), resolveRedirectUri(client));
    }

    private String resolveRedirectUri(ClientModel client) {
        boolean isAccountClient = Constants.ACCOUNT_MANAGEMENT_CLIENT_ID.equals(client.getClientId());

        if (isAccountClient && !StringUtil.isBlank(organization.getRedirectUrl())) {
            String verified = RedirectUtils.verifyRedirectUri(session, organization.getRedirectUrl(), client);
            if (verified != null) {
                return verified;
            }
            ServicesLogger.LOGGER.warnf("Organization '%s' redirect URL '%s' is not allowed by client '%s' redirect URIs",
                    organization.getName(), organization.getRedirectUrl(), client.getClientId());
        }

        String baseUrl = client.getBaseUrl();

        if (!StringUtil.isBlank(baseUrl)) {
            return ResolveRelative.resolveRelativeUri(session, client.getRootUrl(), baseUrl);
        }

        String defaultRedirectUri = RedirectUtils.verifyRedirectUri(session, null, client, false);

        if (defaultRedirectUri != null) {
            return defaultRedirectUri;
        }

        if (isAccountClient) {
            return Urls.accountBase(session.getContext().getUri().getBaseUri()).path("/").build(realm.getName()).toString();
        }

        throw ErrorResponse.error("Unable to resolve a redirect uri for the client", Status.BAD_REQUEST);
    }

    private String resolveClientIdFromInviteLink(String inviteLink) {
        if (StringUtil.isBlank(inviteLink)) {
            return null;
        }
        try {
            MultivaluedHashMap<String, String> params = UriUtils.decodeQueryString(URI.create(inviteLink).getRawQuery());
            String tokenValue = params.getFirst(Constants.TOKEN);
            if (tokenValue == null) {
                tokenValue = params.getFirst("key");
            }
            if (tokenValue == null) {
                return null;
            }
            return new JWSInput(tokenValue).readJsonContent(JsonWebToken.class).getIssuedFor();
        } catch (Exception e) {
            return null;
        }
    }

    private static class InvitationTarget {
        final String clientId;
        final String redirectUri;

        private InvitationTarget(String clientId, String redirectUri) {
            this.clientId = clientId;
            this.redirectUri = redirectUri;
        }
    }

    @GET
    @Produces(MediaType.APPLICATION_JSON)
    @Operation(summary = "Get invitations for the organization")
    @APIResponses(value = {
        @APIResponse(responseCode = "200", description = "Success"),
        @APIResponse(responseCode = "403", description = "Forbidden")
    })
    public Stream<OrganizationInvitationRepresentation> getInvitations(
            @QueryParam("first") Integer first,
            @QueryParam("max") Integer max,
            @QueryParam("status") String status,
            @QueryParam("email") String email,
            @QueryParam("search") String search,
            @QueryParam("firstName") String firstName,
            @QueryParam("lastName") String lastName) {
        auth.orgs().requireManage(organization);

        OrganizationProvider provider = session.getProvider(OrganizationProvider.class);
        Map<Filter, String> filters = new HashMap<>();

        if (status != null) {
            filters.put(Filter.STATUS, status);
        }

        if (email != null) {
            filters.put(Filter.EMAIL, email);
        }

        if (search != null) {
            filters.put(Filter.SEARCH, search);
        }

        if (firstName != null) {
            filters.put(Filter.FIRST_NAME, firstName);
        }

        if (lastName != null) {
            filters.put(Filter.LAST_NAME, lastName);
        }

        InvitationManager invitationManager = provider.getInvitationManager();
        Stream<OrganizationInvitationModel> invitations = invitationManager.getAllStream(organization, filters, first, max);

        return invitations.map(this::toRepresentation);
    }

    @GET
    @Path("/{id}")
    @Produces(MediaType.APPLICATION_JSON)
    @Operation(summary = "Get invitation by ID")
    @APIResponses(value = {
        @APIResponse(responseCode = "200", description = "Success"),
        @APIResponse(responseCode = "403", description = "Forbidden"),
        @APIResponse(responseCode = "404", description = "Not Found")
    })
    public OrganizationInvitationRepresentation getInvitation(@PathParam("id") String id) {
        auth.orgs().requireManage(organization);
        OrganizationProvider provider = session.getProvider(OrganizationProvider.class);
        InvitationManager invitationManager = provider.getInvitationManager();

        return toRepresentation(verifyInvitationById(invitationManager, id));
    }

    @DELETE
    @Path("/{id}")
    @Operation(summary = "Delete an invitation")
    @APIResponses(value = {
        @APIResponse(responseCode = "204", description = "No Content"),
        @APIResponse(responseCode = "403", description = "Forbidden"),
        @APIResponse(responseCode = "404", description = "Not Found")
    })
    public Response deleteInvitation(@PathParam("id") String id) {
        auth.orgs().requireManage(organization);
        OrganizationProvider provider = session.getProvider(OrganizationProvider.class);
        InvitationManager invitationManager = provider.getInvitationManager();

        OrganizationInvitationModel invitation = verifyInvitationById(invitationManager, id);
        invitationManager.remove(id);
        adminEvent.operation(OperationType.DELETE)
                .representation(toMinimalRepresentation(invitation))
                .resourcePath(session.getContext().getUri())
                .success();

        return Response.noContent().build();
    }

    @POST
    @Path("/{id}/resend")
    @Operation(summary = "Resend an invitation")
    @APIResponses(value = {
        @APIResponse(responseCode = "201", description = "Created"),
        @APIResponse(responseCode = "403", description = "Forbidden"),
        @APIResponse(responseCode = "404", description = "Not Found")
    })
    public Response resendInvitation(@PathParam("id") String id) {
        auth.orgs().requireManage(organization);

        if (!organization.isEnabled()) {
            throw ErrorResponse.error("Organization is disabled", Status.BAD_REQUEST);
        }

        OrganizationProvider provider = session.getProvider(OrganizationProvider.class);
        InvitationManager invitationManager = provider.getInvitationManager();

        OrganizationInvitationModel invitation = verifyInvitationById(invitationManager, id);
        String clientId = resolveClientIdFromInviteLink(invitation.getInviteLink());
        resolveInvitationTarget(clientId);
        invitationManager.remove(id);
        return inviteUser(invitation.getEmail(), invitation.getFirstName(), invitation.getLastName(), clientId);
    }

    private OrganizationInvitationModel verifyInvitationById(InvitationManager invitationManager, String id) {
        OrganizationInvitationModel invitation = invitationManager.getById(id);

        if (invitation == null || !invitation.getOrganizationId().equals(organization.getId())) {
            throw ErrorResponse.error("Invitation not found", Status.NOT_FOUND);
        }

        return invitation;
    }

    // Helper method to convert model to representation
    private OrganizationInvitationRepresentation toRepresentation(OrganizationInvitationModel model) {
        if (model == null) return null;

        OrganizationInvitationRepresentation rep = new OrganizationInvitationRepresentation();
        rep.setId(model.getId());
        rep.setEmail(model.getEmail());
        rep.setFirstName(model.getFirstName());
        rep.setLastName(model.getLastName());
        rep.setOrganizationId(model.getOrganizationId());
        rep.setSentDate(model.getCreatedAt());
        rep.setExpiresAt(model.getExpiresAt());
        OrganizationInvitationRepresentation.Status dynamicStatus = model.isExpired() ?
                EXPIRED :
                PENDING;
        rep.setStatus(dynamicStatus);

        return rep;
    }

    private OrganizationInvitationRepresentation toMinimalRepresentation(OrganizationInvitationModel model) {
        if (model == null) return null;

        OrganizationInvitationRepresentation rep = new OrganizationInvitationRepresentation();
        rep.setId(model.getId());
        rep.setEmail(model.getEmail());
        rep.setOrganizationId(model.getOrganizationId());
        return rep;
    }

}
