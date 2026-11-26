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

import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.ForbiddenException;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

import org.keycloak.authorization.fgap.AdminPermissionsSchema;
import org.keycloak.common.ClientConnection;
import org.keycloak.common.Profile;
import org.keycloak.events.admin.OperationType;
import org.keycloak.events.admin.ResourceType;
import org.keycloak.models.Constants;
import org.keycloak.models.GroupModel;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.ModelDuplicateException;
import org.keycloak.models.ModelException;
import org.keycloak.models.ModelIllegalStateException;
import org.keycloak.models.RealmModel;
import org.keycloak.models.UserModel;
import org.keycloak.models.UserSessionModel;
import org.keycloak.models.light.LightweightUserAdapter;
import org.keycloak.models.utils.ModelToRepresentation;
import org.keycloak.models.utils.RepresentationToModel;
import org.keycloak.policy.PasswordPolicyNotMetException;
import org.keycloak.representations.idm.CredentialRepresentation;
import org.keycloak.representations.idm.ErrorRepresentation;
import org.keycloak.representations.idm.UserRepresentation;
import org.keycloak.services.ErrorResponse;
import org.keycloak.services.ErrorResponseException;
import org.keycloak.services.resources.KeycloakOpenAPI;
import org.keycloak.services.resources.admin.fgap.AdminPermissionEvaluator;
import org.keycloak.services.resources.admin.fgap.UserPermissionEvaluator;
import org.keycloak.services.util.DateUtil;
import org.keycloak.storage.ReadOnlyException;
import org.keycloak.storage.UserStorageProvider;
import org.keycloak.storage.UserStorageProviderModel;
import org.keycloak.userprofile.LoginActivityAttributeRegistrar;
import org.keycloak.userprofile.UserProfile;
import org.keycloak.userprofile.UserProfileProvider;
import org.keycloak.utils.GroupUtils;
import org.keycloak.utils.SearchQueryUtils;

import org.eclipse.microprofile.openapi.annotations.Operation;
import org.eclipse.microprofile.openapi.annotations.enums.SchemaType;
import org.eclipse.microprofile.openapi.annotations.extensions.Extension;
import org.eclipse.microprofile.openapi.annotations.media.Content;
import org.eclipse.microprofile.openapi.annotations.media.Schema;
import org.eclipse.microprofile.openapi.annotations.parameters.Parameter;
import org.eclipse.microprofile.openapi.annotations.responses.APIResponse;
import org.eclipse.microprofile.openapi.annotations.responses.APIResponses;
import org.eclipse.microprofile.openapi.annotations.tags.Tag;
import org.jboss.logging.Logger;
import org.jboss.resteasy.reactive.NoCache;

import static org.keycloak.models.utils.KeycloakModelUtils.findGroupByPath;
import static org.keycloak.userprofile.UserProfileContext.USER_API;

/**
 * Base resource for managing users
 *
 * @resource Users
 * @author <a href="mailto:bill@burkecentral.com">Bill Burke</a>
 * @version $Revision: 1 $
 */
@Extension(name = KeycloakOpenAPI.Profiles.ADMIN, value = "")
public class UsersResource {

    private static final Logger logger = Logger.getLogger(UsersResource.class);

    protected final RealmModel realm;

    private final AdminPermissionEvaluator auth;

    private final AdminEventBuilder adminEvent;

    protected final ClientConnection clientConnection;

    protected final KeycloakSession session;

    protected final HttpHeaders headers;

    public UsersResource(KeycloakSession session, AdminPermissionEvaluator auth, AdminEventBuilder adminEvent) {
        this.session = session;
        this.clientConnection = session.getContext().getConnection();
        this.auth = auth;
        this.realm = session.getContext().getRealm();
        this.adminEvent = adminEvent.resource(ResourceType.USER);
        this.headers = session.getContext().getRequestHeaders();
    }

    /**
     * Create a new user
     *
     * Username must be unique.
     *
     * @param rep
     * @return
     */
    @POST
    @Consumes(MediaType.APPLICATION_JSON)
    @APIResponses(value = {
        @APIResponse(responseCode = "201", description = "Created"),
        @APIResponse(responseCode = "400", description = "Bad Request", content = @Content(schema = @Schema(implementation = ErrorRepresentation.class))),
        @APIResponse(responseCode = "403", description = "Forbidden"),
        @APIResponse(responseCode = "409", description = "Conflict", content = @Content(schema = @Schema(implementation = ErrorRepresentation.class))),
        @APIResponse(responseCode = "500", description = "Internal Server Error", content = @Content(schema = @Schema(implementation = ErrorRepresentation.class)))
    })
    @Tag(name = KeycloakOpenAPI.Admin.Tags.USERS)
    @Operation(summary = "Create a new user Username must be unique.")
    public Response createUser(final UserRepresentation rep) {
        // first check if user has manage rights
        try {
            auth.users().requireManage();
        } catch (ForbiddenException exception) {
            if (!canCreateGroupMembers(rep)) {
                throw exception;
            }
        }

        String username = rep.getUsername();
        if(realm.isRegistrationEmailAsUsername()) {
            username = rep.getEmail();
        }

        UserProfileProvider profileProvider = session.getProvider(UserProfileProvider.class);

        UserProfile profile = profileProvider.create(USER_API, rep.getRawAttributes());

        try {
            Response response = UserResource.validateUserProfile(profile, session, auth.adminAuth());
            if (response != null) {
                return response;
            }

            if (rep.getGroups() != null) {
                for (String path : rep.getGroups()) {
                    if (findGroupByPath(session, realm, path) == null) {
                        throw ErrorResponse.error("Unable to find group specified by path: " + path, Response.Status.BAD_REQUEST);
                    }
                }
            }

            UserModel user = profile.create();

            UserResource.updateUserFromRep(profile, user, rep, session, false);
            RepresentationToModel.createFederatedIdentities(rep, session, realm, user);
            RepresentationToModel.createGroups(session, rep, realm, user, (g) -> {
                auth.groups().requireManageMembership(g);
                GroupUtils.checkAdminGroupRoles(g, auth);
                user.joinGroup(g);
            });

            if (rep.getCredentials() != null && rep.getCredentials().stream()
                    .anyMatch(c -> c.getType() == null || CredentialRepresentation.PASSWORD.equals(c.getType()))) {
                auth.users().requireResetPassword(user);
            }
            RepresentationToModel.createCredentials(rep, session, realm, user, true);
            RepresentationToModel.createVerifiableCredentials(rep, session, user);
            adminEvent.operation(OperationType.CREATE).resourcePath(session.getContext().getUri(), user.getId()).representation(rep).success();

            return Response.created(session.getContext().getUri().getAbsolutePathBuilder().path(user.getId()).build()).build();
        } catch (ModelDuplicateException e) {
            throw ErrorResponse.exists("User exists with same username or email");
        } catch (PasswordPolicyNotMetException e) {
            logger.warn("Password policy not met for user " + e.getUsername(), e);
            throw new ErrorResponseException(e.getMessage(), ErrorResponse.resolveMessage(session, auth.adminAuth().getToken().getLocale(), e.getMessage(), e.getParameters()),
                    Response.Status.BAD_REQUEST);
        } catch (ModelIllegalStateException e) {
            logger.error(e.getMessage(), e);
            throw ErrorResponse.error(e.getMessage(), Response.Status.INTERNAL_SERVER_ERROR);
        } catch (ModelException me){
            logger.warn("Could not create user", me);
            throw ErrorResponse.error("Could not create user", Response.Status.BAD_REQUEST);
        }
    }

    private boolean canCreateGroupMembers(UserRepresentation rep) {
        if (!Profile.isFeatureEnabled(Profile.Feature.ADMIN_FINE_GRAINED_AUTHZ) && !Profile.isFeatureEnabled(Profile.Feature.ADMIN_FINE_GRAINED_AUTHZ_V2)) {
            return false;
        }

        List<GroupModel> groups = Optional.ofNullable(rep.getGroups())
                .orElse(Collections.emptyList())
                .stream().map(path -> findGroupByPath(session, realm, path))
                .filter(Objects::nonNull)
                .collect(Collectors.toList());

        if (groups.isEmpty()) {
            return false;
        }

        // if groups is part of the user rep, check if admin has manage_members and manage_membership on each group
        // an exception is thrown in case the current user does not have permissions to manage any of the groups
        for (GroupModel group : groups) {
            auth.groups().requireManageMembers(group);
            auth.groups().requireManageMembership(group);
            GroupUtils.checkAdminGroupRoles(group, auth);
        }

        return true;
    }

    /**
     * Get representation of the user
     *
     * @param id User id
     * @return
     */
    @Path("{user-id}")
    public UserResource user(final @PathParam("user-id") String id) {
        UserModel user = null;
        if (LightweightUserAdapter.isLightweightUser(id)) {
            UserSessionModel userSession = session.sessions().getUserSession(realm, LightweightUserAdapter.getLightweightUserId(id));
            if (userSession != null) {
                user = userSession.getUser();
            }
        } else {
            user = session.users().getUserById(realm, id);
        }

        if (user == null) {
            // we do this to make sure somebody can't phish ids
            if (auth.users().canQuery()) throw new NotFoundException("User not found");
            else throw new ForbiddenException();
        }

        return new UserResource(session, user, auth, adminEvent);
    }

    /**
     * Get users
     *
     * Returns a stream of users, filtered according to query parameters.
     *
     * @param search A String contained in username, first or last name, or email. Default search behavior is prefix-based (e.g., <code>foo</code> or <code>foo*</code>). Use <code>*foo*</code> for infix search and <code>"foo"</code> for exact search.
     * @param last A String contained in lastName, or the complete lastName, if param "exact" is true
     * @param first A String contained in firstName, or the complete firstName, if param "exact" is true
     * @param email A String contained in email, or the complete email, if param "exact" is true
     * @param username A String contained in username, or the complete username, if param "exact" is true
     * @param emailVerified whether the email has been verified
     * @param idpAlias The alias of an Identity Provider linked to the user
     * @param idpUserId The userId at an Identity Provider linked to the user
     * @param firstResult Pagination offset
     * @param maxResults Maximum results size (defaults to 100)
     * @param enabled Boolean representing if user is enabled or not
     * @param briefRepresentation Boolean which defines whether brief representations are returned (default: false)
     * @param exact Boolean which defines whether the params "last", "first", "email" and "username" must match exactly
     * @param searchQuery A query to search for custom attributes, in the format 'key1:value2 key2:value2'
     * @return a non-null {@code Stream} of users
     */
    @GET
    @NoCache
    @Produces(MediaType.APPLICATION_JSON)
    @APIResponses(value = {
        @APIResponse(responseCode = "200", description = "OK", content = @Content(schema = @Schema(implementation = UserRepresentation.class, type = SchemaType.ARRAY))),
        @APIResponse(responseCode = "403", description = "Forbidden")
    })
    @Tag(name = KeycloakOpenAPI.Admin.Tags.USERS)
    @Operation(summary = "Get users Returns a stream of users, filtered according to query parameters.",
               description = "Returns a stream of users. Note that the 'credentials' field in the returned UserRepresentation objects is typically not populated for performance reasons. If specific credential metadata is required, use the dedicated 'GET /admin/realms/{realm}/users/{user-id}/credentials' endpoint.")
    public Stream<UserRepresentation> getUsers(
            @Parameter(description = "A String contained in username, first or last name, or email. Default search behavior is prefix-based (e.g., foo or foo*). Use *foo* for infix search and \"foo\" for exact search.") @QueryParam("search") String search,
            @Parameter(description = "A String contained in lastName, or the complete lastName, if param \"exact\" is true") @QueryParam("lastName") String last,
            @Parameter(description = "A String contained in firstName, or the complete firstName, if param \"exact\" is true") @QueryParam("firstName") String first,
            @Parameter(description = "A String contained in email, or the complete email, if param \"exact\" is true") @QueryParam("email") String email,
            @Parameter(description = "A String contained in username, or the complete username, if param \"exact\" is true") @QueryParam("username") String username,
            @Parameter(description = "whether the email has been verified") @QueryParam("emailVerified") Boolean emailVerified,
            @Parameter(description = "The alias of an Identity Provider linked to the user") @QueryParam("idpAlias") String idpAlias,
            @Parameter(description = "The userId at an Identity Provider linked to the user") @QueryParam("idpUserId") String idpUserId,
            @Parameter(description = "Pagination offset") @QueryParam("first") Integer firstResult,
            @Parameter(description = "Maximum results size (defaults to 100)") @QueryParam("max") Integer maxResults,
            @Parameter(description = "Boolean representing if user is enabled or not") @QueryParam("enabled") Boolean enabled,
            @Parameter(description = "Boolean which defines whether brief representations are returned (default: false)") @QueryParam("briefRepresentation") Boolean briefRepresentation,
            @Parameter(description = "Boolean which defines whether the params \"last\", \"first\", \"email\" and \"username\" must match exactly") @QueryParam("exact") Boolean exact,
            @Parameter(description = "A query to search for custom attributes, in the format 'key1:value2 key2:value2'") @QueryParam("q") String searchQuery,
            @Parameter(description = "Only return users created after (inclusive) the given date, in ISO-8601 format (yyyy-MM-dd) or epoch milliseconds") @QueryParam("createdAfter") String createdAfter,
            @Parameter(description = "Only return users created before (inclusive) the given date, in ISO-8601 format (yyyy-MM-dd) or epoch milliseconds") @QueryParam("createdBefore") String createdBefore,
            @Parameter(description = "Only return users who last successfully authenticated after (inclusive) the given date, in ISO-8601 format (yyyy-MM-dd) or epoch milliseconds") @QueryParam("lastSuccessfulAuthenticationAfter") String lastSuccessfulAuthenticationAfter,
            @Parameter(description = "Only return users who last successfully authenticated before (inclusive) the given date, in ISO-8601 format (yyyy-MM-dd) or epoch milliseconds") @QueryParam("lastSuccessfulAuthenticationBefore") String lastSuccessfulAuthenticationBefore) {
        UserPermissionEvaluator userPermissionEvaluator = auth.users();

        userPermissionEvaluator.requireQuery();

        firstResult = firstResult != null ? firstResult : -1;
        maxResults = maxResults != null ? maxResults : Constants.DEFAULT_MAX_RESULTS;

        Map<String, String> searchAttributes = searchQuery == null
                ? Collections.emptyMap()
                : SearchQueryUtils.getFields(searchQuery);

        Stream<UserModel> userModels = Stream.empty();
        if (search != null) {
            SearchQueryUtils.UserSearchPrefix prefix = SearchQueryUtils.UserSearchPrefix.matching(search);
            if (prefix != null) {
                userModels = Arrays.stream(prefix.splitTerms(search))
                        .map(term -> prefix.lookup(session.users(), realm, term))
                        .filter(Objects::nonNull);
                userModels = filterByLastSuccessfulAuthenticationBounds(userModels,
                        lastSuccessfulAuthenticationBounds(lastSuccessfulAuthenticationAfter, lastSuccessfulAuthenticationBefore));
                if (AdminPermissionsSchema.SCHEMA.isAdminPermissionsEnabled(realm)) {
                    userModels = userModels.filter(userPermissionEvaluator::canView);
                }
            } else {
                Map<String, String> attributes = new HashMap<>();
                attributes.put(UserModel.SEARCH, search.trim());
                if (enabled != null) {
                    attributes.put(UserModel.ENABLED, enabled.toString());
                }
                if (emailVerified != null) {
                    attributes.put(UserModel.EMAIL_VERIFIED, emailVerified.toString());
                }
                addCreatedTimestampConditions(attributes, createdAfter, createdBefore);
                addLastSuccessfulAuthenticationConditions(attributes, lastSuccessfulAuthenticationAfter, lastSuccessfulAuthenticationBefore);

                return searchForUser(attributes, realm, userPermissionEvaluator, briefRepresentation, firstResult,
                        maxResults, false);
            }
        } else if (last != null || first != null || email != null || username != null || emailVerified != null
                || idpAlias != null || idpUserId != null || enabled != null || exact != null || !searchAttributes.isEmpty()
                || createdAfter != null || createdBefore != null
                || lastSuccessfulAuthenticationAfter != null || lastSuccessfulAuthenticationBefore != null) {
                    Map<String, String> attributes = new HashMap<>();
                    if (last != null) {
                        attributes.put(UserModel.LAST_NAME, last);
                    }
                    if (first != null) {
                        attributes.put(UserModel.FIRST_NAME, first);
                    }
                    if (email != null) {
                        attributes.put(UserModel.EMAIL, email);
                    }
                    if (username != null) {
                        attributes.put(UserModel.USERNAME, username);
                    }
                    if (emailVerified != null) {
                        attributes.put(UserModel.EMAIL_VERIFIED, emailVerified.toString());
                    }
                    if (idpAlias != null) {
                        attributes.put(UserModel.IDP_ALIAS, idpAlias);
                    }
                    if (idpUserId != null) {
                        attributes.put(UserModel.IDP_USER_ID, idpUserId);
                    }
                    if (enabled != null) {
                        attributes.put(UserModel.ENABLED, enabled.toString());
                    }
                    if (exact != null) {
                        attributes.put(UserModel.EXACT, exact.toString());
                    }
                    addCreatedTimestampConditions(attributes, createdAfter, createdBefore);
                    addLastSuccessfulAuthenticationConditions(attributes, lastSuccessfulAuthenticationAfter, lastSuccessfulAuthenticationBefore);

                    attributes.putAll(searchAttributes);

                    return searchForUser(attributes, realm, userPermissionEvaluator, briefRepresentation, firstResult,
                            maxResults, true);
                } else {
                    return searchForUser(new HashMap<>(), realm, userPermissionEvaluator, briefRepresentation,
                            firstResult, maxResults, false);
                }

        return toRepresentation(realm, userPermissionEvaluator, briefRepresentation, userModels);
    }

    /**
     * Returns the number of users that match the given criteria.
     * It can be called in three different ways.
     * 1. Don't specify any criteria and pass {@code null}. The number of all
     * users within that realm will be returned.
     * <p>
     * 2. If {@code search} is specified other criteria such as {@code last} will
     * be ignored even though you set them. The {@code search} string will be
     * matched against the first and last name, the username and the email of a
     * user.
     * <p>
     * 3. If {@code search} is unspecified but any of {@code last}, {@code first},
     * {@code email} or {@code username} those criteria are matched against their
     * respective fields on a user entity. Combined with a logical and.
     *
     * @param search A String contained in username, first or last name, or email. Default search behavior is prefix-based (e.g., <code>foo</code> or <code>foo*</code>). Use <code>*foo*</code> for infix search and <code>"foo"</code> for exact search.
     * @param last A String contained in lastName, or the complete lastName, if param "exact" is true
     * @param first A String contained in firstName, or the complete firstName, if param "exact" is true
     * @param email A String contained in email, or the complete email, if param "exact" is true
     * @param username A String contained in username, or the complete username, if param "exact" is true
     * @param emailVerified whether the email has been verified
     * @param idpAlias The alias of an Identity Provider linked to the user
     * @param idpUserId The userId at an Identity Provider linked to the user
     * @param enabled Boolean representing if user is enabled or not
     * @param exact Boolean which defines whether the params "last", "first", "email" and "username" must match exactly
     * @param searchQuery A query to search for custom attributes, in the format 'key1:value2 key2:value2'
     * @return the number of users that match the given criteria
     */
    @Path("count")
    @GET
    @NoCache
    @Produces(MediaType.APPLICATION_JSON)
    @APIResponses(value = {
        @APIResponse(responseCode = "200", description = "OK", content = @Content(schema = @Schema(implementation = Integer.class))),
        @APIResponse(responseCode = "403", description = "Forbidden")
    })
    @Tag(name = KeycloakOpenAPI.Admin.Tags.USERS)
    @Operation(
            summary = "Returns the number of users that match the given criteria.",
            description = "It can be called in three different ways. " +
                    "1. Don’t specify any criteria and pass {@code null}. The number of all users within that realm will be returned. <p> " +
                    "2. If {@code search} is specified other criteria such as {@code last} will be ignored even though you set them. The {@code search} string will be matched against the first and last name, the username and the email of a user. <p> " +
                    "3. If {@code search} is unspecified but any of {@code last}, {@code first}, {@code email} or {@code username} those criteria are matched against their respective fields on a user entity. Combined with a logical and.")
    public Integer getUsersCount(
            @Parameter(description = "A String contained in username, first or last name, or email. Default search behavior is prefix-based (e.g., foo or foo*). Use *foo* for infix search and \"foo\" for exact search.") @QueryParam("search") String search,
            @Parameter(description = "A String contained in lastName, or the complete lastName, if param \"exact\" is true") @QueryParam("lastName") String last,
            @Parameter(description = "A String contained in firstName, or the complete firstName, if param \"exact\" is true") @QueryParam("firstName") String first,
            @Parameter(description = "A String contained in email, or the complete email, if param \"exact\" is true") @QueryParam("email") String email,
            @Parameter(description = "A String contained in username, or the complete username, if param \"exact\" is true") @QueryParam("username") String username,
            @Parameter(description = "whether the email has been verified") @QueryParam("emailVerified") Boolean emailVerified,
            @Parameter(description = "The alias of an Identity Provider linked to the user") @QueryParam("idpAlias") String idpAlias,
            @Parameter(description = "The userId at an Identity Provider linked to the user") @QueryParam("idpUserId") String idpUserId,
            @Parameter(description = "Boolean representing if user is enabled or not") @QueryParam("enabled") Boolean enabled,
            @Parameter(description = "Boolean which defines whether the params \"last\", \"first\", \"email\" and \"username\" must match exactly") @QueryParam("exact") Boolean exact,
            @Parameter(description = "A query to search for custom attributes, in the format 'key1:value2 key2:value2'") @QueryParam("q") String searchQuery,
            @Parameter(description = "Only return users created after (inclusive) the given date, in ISO-8601 format (yyyy-MM-dd) or epoch milliseconds") @QueryParam("createdAfter") String createdAfter,
            @Parameter(description = "Only return users created before (inclusive) the given date, in ISO-8601 format (yyyy-MM-dd) or epoch milliseconds") @QueryParam("createdBefore") String createdBefore,
            @Parameter(description = "Only return users who last successfully authenticated after (inclusive) the given date, in ISO-8601 format (yyyy-MM-dd) or epoch milliseconds") @QueryParam("lastSuccessfulAuthenticationAfter") String lastSuccessfulAuthenticationAfter,
            @Parameter(description = "Only return users who last successfully authenticated before (inclusive) the given date, in ISO-8601 format (yyyy-MM-dd) or epoch milliseconds") @QueryParam("lastSuccessfulAuthenticationBefore") String lastSuccessfulAuthenticationBefore) {
        UserPermissionEvaluator userPermissionEvaluator = auth.users();
        userPermissionEvaluator.requireQuery();

        Map<String, String> searchAttributes = searchQuery == null
                ? Collections.emptyMap()
                : SearchQueryUtils.getFields(searchQuery);
        if (search != null) {
            SearchQueryUtils.UserSearchPrefix prefix = SearchQueryUtils.UserSearchPrefix.matching(search);
            if (prefix != null) {
                Stream<UserModel> userModels = Arrays.stream(prefix.splitTerms(search))
                        .map(term -> prefix.lookup(session.users(), realm, term))
                        .filter(Objects::nonNull);
                return (int) filterByLastSuccessfulAuthenticationBounds(userModels,
                        lastSuccessfulAuthenticationBounds(lastSuccessfulAuthenticationAfter, lastSuccessfulAuthenticationBefore))
                        .filter(userPermissionEvaluator::canView)
                        .count();
            }

            Map<String, String> parameters = new HashMap<>();
            parameters.put(UserModel.SEARCH, search.trim());

            if (enabled != null) {
                parameters.put(UserModel.ENABLED, enabled.toString());
            }
            if (emailVerified != null) {
                parameters.put(UserModel.EMAIL_VERIFIED, emailVerified.toString());
            }
            addCreatedTimestampConditions(parameters, createdAfter, createdBefore);
            addLastSuccessfulAuthenticationConditions(parameters, lastSuccessfulAuthenticationAfter, lastSuccessfulAuthenticationBefore);
            // search /users equivalent to this doesn't include service-accounts so counting shouldn't as well
            parameters.put(UserModel.INCLUDE_SERVICE_ACCOUNT, "false");
            if (needsPostFilteredCount(parameters)) {
                return countWithLastSuccessfulAuthenticationBounds(parameters, userPermissionEvaluator);
            }
            return countUsers(parameters, userPermissionEvaluator);
        } else if (last != null || first != null || email != null || username != null || emailVerified != null
                || idpAlias != null || idpUserId != null || enabled != null || exact != null || !searchAttributes.isEmpty()
                || createdAfter != null || createdBefore != null
                || lastSuccessfulAuthenticationAfter != null || lastSuccessfulAuthenticationBefore != null) {
            Map<String, String> parameters = new HashMap<>();
            if (last != null) {
                parameters.put(UserModel.LAST_NAME, last);
            }
            if (first != null) {
                parameters.put(UserModel.FIRST_NAME, first);
            }
            if (email != null) {
                parameters.put(UserModel.EMAIL, email);
            }
            if (username != null) {
                parameters.put(UserModel.USERNAME, username);
            }
            if (emailVerified != null) {
                parameters.put(UserModel.EMAIL_VERIFIED, emailVerified.toString());
            }
            if (idpAlias != null) {
                parameters.put(UserModel.IDP_ALIAS, idpAlias);
            }
            if (idpUserId != null) {
                parameters.put(UserModel.IDP_USER_ID, idpUserId);
            }
            if (enabled != null) {
                parameters.put(UserModel.ENABLED, enabled.toString());
            }
            if (exact != null) {
                parameters.put(UserModel.EXACT, exact.toString());
            }
            addCreatedTimestampConditions(parameters, createdAfter, createdBefore);
            addLastSuccessfulAuthenticationConditions(parameters, lastSuccessfulAuthenticationAfter, lastSuccessfulAuthenticationBefore);
            parameters.putAll(searchAttributes);
            // search /users equivalent to this does include service-accounts so we should be explicit
            parameters.put(UserModel.INCLUDE_SERVICE_ACCOUNT, "true");
            if (needsPostFilteredCount(parameters)) {
                return countWithLastSuccessfulAuthenticationBounds(parameters, userPermissionEvaluator);
            }
            return countUsers(parameters, userPermissionEvaluator);
        } else {
            Map<String, String> parameters = new HashMap<>();
            // list /users equivalent to this doesn't include service-accounts so counting shouldn't as well
            parameters.put(UserModel.INCLUDE_SERVICE_ACCOUNT, "false");
            return countUsers(parameters, userPermissionEvaluator);
        }
    }

    /**
     * Count users with the same visibility rules as {@link #getUsers}.
     * Callers who can view all users get an unrestricted count. FGAP v2 realms apply authorization filters in the
     * provider. FGAP v1 restricts to groups with view-members. Otherwise a caller without view permission sees no
     * users on the list endpoint, so the count is {@code 0}.
     */
    private int countUsers(Map<String, String> parameters, UserPermissionEvaluator userPermissionEvaluator) {
        if (userPermissionEvaluator.canView() || AdminPermissionsSchema.SCHEMA.isAdminPermissionsEnabled(realm)) {
            return session.users().getUsersCount(realm, parameters);
        }
        if (Profile.isFeatureEnabled(Profile.Feature.ADMIN_FINE_GRAINED_AUTHZ)) {
            return session.users().getUsersCount(realm, parameters, auth.groups().getGroupIdsWithViewPermission());
        }
        return 0;
    }

    /**
     * Get representation of the user
     *
     * @param id User id
     * @return
     */
    @Path("profile")
    public UserProfileResource userProfile() {
        return new UserProfileResource(session, auth, adminEvent);
    }

    /**
     * Idempotent migration helper for deployments previously using the community keycloak-auditor
     * SPI plugin. For every user in the given page with a non-null {@code aud_usr_last-login}
     * attribute (an ISO-8601 {@link OffsetDateTime} string, as written by that plugin) and no
     * {@code lastSuccessfulAuthentication} value yet, parses that attribute and populates the
     * native field. Never overwrites an already-set value, so it's safe to run again after native
     * tracking has started. Does not remove the legacy attribute.
     * <p>
     * Processes one bounded page at a time (default {@value Constants#DEFAULT_MAX_RESULTS} users)
     * rather than the whole realm, so it doesn't materialize every user into memory or hold a single
     * transaction open for the entire realm on large deployments. Callers migrating a large realm
     * should repeatedly call this with {@code first} advanced to the returned {@code nextFirstResult}
     * until it comes back {@code -1}.
     */
    @Path("migrate-last-login")
    @POST
    @NoCache
    @Produces(MediaType.APPLICATION_JSON)
    @APIResponses(value = {
        @APIResponse(responseCode = "200", description = "OK"),
        @APIResponse(responseCode = "400", description = "Bad Request"),
        @APIResponse(responseCode = "403", description = "Forbidden")
    })
    @Tag(name = KeycloakOpenAPI.Admin.Tags.USERS)
    @Operation(summary = "Backfill lastSuccessfulAuthentication from the keycloak-auditor plugin's aud_usr_last-login attribute",
               description = "Idempotent, paginated migration helper for deployments previously using the community keycloak-auditor SPI plugin. " +
                       "Call repeatedly with 'first' set to the previous response's 'nextFirstResult' until that comes back -1.")
    public LastSuccessfulAuthenticationMigrationResult migrateLastLoginAttribute(
            @Parameter(description = "Pagination offset") @QueryParam("first") Integer firstResult,
            @Parameter(description = "Maximum users to migrate in this call (defaults to " + Constants.DEFAULT_MAX_RESULTS + ")") @QueryParam("max") Integer maxResults) {
        auth.users().requireManage();

        if (!Profile.isFeatureEnabled(Profile.Feature.USER_LAST_SUCCESSFUL_AUTHENTICATION)) {
            throw new BadRequestException("The 'user-last-successful-authentication' feature is not enabled");
        }

        int first = firstResult != null ? firstResult : 0;
        int max = maxResults != null ? maxResults : Constants.DEFAULT_MAX_RESULTS;

        if (first < 0) {
            throw new BadRequestException("'first' must not be negative");
        }
        if (max <= 0) {
            // max <= 0 is treated by the underlying query as "unlimited" (negative) or as a non-advancing
            // continuation (zero), either of which breaks the endpoint's bounded-page guarantee.
            throw new BadRequestException("'max' must be a positive number");
        }

        Map<String, String> searchParams = Map.of(UserModel.INCLUDE_SERVICE_ACCOUNT, "true");

        List<UserModel> page;
        try (Stream<UserModel> users = session.users().searchForUserStream(realm, searchParams, first, max)) {
            page = users.toList();
        }

        int migrated = 0;
        int skipped = 0;

        for (UserModel user : page) {
            if (user.getLastSuccessfulAuthentication() != null) {
                continue;
            }
            String legacyValue = user.getFirstAttribute(LoginActivityAttributeRegistrar.LEGACY_GLOBAL_LAST_LOGIN_ATTRIBUTE);
            if (legacyValue == null || legacyValue.isBlank()) {
                continue;
            }
            try {
                long millis = OffsetDateTime.parse(legacyValue, DateTimeFormatter.ISO_DATE_TIME).toInstant().toEpochMilli();
                try {
                    user.setLastSuccessfulAuthentication(millis);
                } catch (ReadOnlyException e) {
                    // Read-only user storage rejects the write; treated like one that can't store it.
                }
                if (user.getLastSuccessfulAuthentication() == null) {
                    // Providers that inherit UserModel's default no-op setter (or reject the write) can't store it;
                    // don't claim data that was never persisted.
                    logger.warnf("Could not store last successful authentication for user '%s': the user storage does not support it", user.getId());
                    skipped++;
                } else {
                    migrated++;
                }
            } catch (DateTimeParseException | ArithmeticException e) {
                // ArithmeticException: a syntactically valid value such as +999999999-12-31T00:00:00Z parses,
                // but doesn't fit into epoch milliseconds (toEpochMilli()); skip it like any malformed value
                // rather than aborting the whole page.
                logger.warnf("Could not parse legacy '%s' attribute value '%s' for user '%s': %s",
                        LoginActivityAttributeRegistrar.LEGACY_GLOBAL_LAST_LOGIN_ATTRIBUTE, legacyValue, user.getId(), e.getMessage());
                skipped++;
            }
        }

        // A short page doesn't mean the end: UserStorageManager paginates each provider's results first and
        // only then drops users that fail import validation (e.g. an imported user deleted from LDAP), so a
        // page can come back short - even empty - while later users still need migrating. A full page always
        // continues; a short one only ends the migration once the offset has moved past the realm's total
        // user count, which (via UserStorageManager) includes the user storage providers' own counts. That
        // count can over-estimate (validation-dropped users), costing at most a few extra empty pages, and
        // never ends a run earlier than the page-size rule alone would have.
        boolean more = page.size() == max || (long) first + max < session.users().getUsersCount(realm, true);
        int nextFirstResult = more ? first + max : -1;

        return new LastSuccessfulAuthenticationMigrationResult(migrated, skipped, nextFirstResult);
    }

    public record LastSuccessfulAuthenticationMigrationResult(int migratedUsers, int skippedUsers, int nextFirstResult) {
    }

    private static void addCreatedTimestampConditions(Map<String, String> attributes, String createdAfter, String createdBefore) {
        if (createdAfter != null) {
            try {
                attributes.put(UserModel.CREATED_AFTER, String.valueOf(DateUtil.toStartOfDay(createdAfter)));
            } catch (Throwable t) {
                throw new BadRequestException("Invalid value for 'createdAfter', expected format is yyyy-MM-dd or an Epoch timestamp");
            }
        }
        if (createdBefore != null) {
            try {
                attributes.put(UserModel.CREATED_BEFORE, String.valueOf(DateUtil.toEndOfDay(createdBefore)));
            } catch (Throwable t) {
                throw new BadRequestException("Invalid value for 'createdBefore', expected format is yyyy-MM-dd or an Epoch timestamp");
            }
        }
    }

    private static void addLastSuccessfulAuthenticationConditions(Map<String, String> attributes, String lastSuccessfulAuthenticationAfter, String lastSuccessfulAuthenticationBefore) {
        if (lastSuccessfulAuthenticationAfter != null) {
            try {
                attributes.put(UserModel.LAST_SUCCESSFUL_AUTHENTICATION_AFTER, String.valueOf(DateUtil.toStartOfDay(lastSuccessfulAuthenticationAfter)));
            } catch (Throwable t) {
                throw new BadRequestException("Invalid value for 'lastSuccessfulAuthenticationAfter', expected format is yyyy-MM-dd or an Epoch timestamp");
            }
        }
        if (lastSuccessfulAuthenticationBefore != null) {
            try {
                attributes.put(UserModel.LAST_SUCCESSFUL_AUTHENTICATION_BEFORE, String.valueOf(DateUtil.toEndOfDay(lastSuccessfulAuthenticationBefore)));
            } catch (Throwable t) {
                throw new BadRequestException("Invalid value for 'lastSuccessfulAuthenticationBefore', expected format is yyyy-MM-dd or an Epoch timestamp");
            }
        }
    }

    private static Map<String, String> lastSuccessfulAuthenticationBounds(String lastSuccessfulAuthenticationAfter, String lastSuccessfulAuthenticationBefore) {
        Map<String, String> bounds = new HashMap<>();
        addLastSuccessfulAuthenticationConditions(bounds, lastSuccessfulAuthenticationAfter, lastSuccessfulAuthenticationBefore);
        return bounds;
    }

    private Stream<UserRepresentation> searchForUser(Map<String, String> attributes, RealmModel realm, UserPermissionEvaluator usersEvaluator, Boolean briefRepresentation, Integer firstResult, Integer maxResults, Boolean includeServiceAccounts) {
        attributes.put(UserModel.INCLUDE_SERVICE_ACCOUNT, includeServiceAccounts.toString());

        if (Profile.isFeatureEnabled(Profile.Feature.ADMIN_FINE_GRAINED_AUTHZ)) {
            Set<String> groupIds = auth.groups().getGroupIdsWithViewPermission();
            if (!groupIds.isEmpty()) {
                session.setAttribute(UserModel.GROUPS, groupIds);
            }
        }

        return session.runAsReadOnly(() -> {
            Stream<UserModel> userModels = session.users().searchForUserStream(realm, attributes, firstResult, maxResults);
            userModels = filterByLastSuccessfulAuthenticationBounds(userModels, attributes);
            return toRepresentation(realm, usersEvaluator, briefRepresentation, userModels);
        });
    }

    /**
     * {@code LAST_SUCCESSFUL_AUTHENTICATION_AFTER}/{@code _BEFORE} are only evaluated by the JPA provider.
     * When a search also queries other providers (e.g. LDAP, via the free-text {@code SEARCH} parameter),
     * those providers' own search branch can silently ignore the bound and return users regardless of it.
     * {@link UserModel#getLastSuccessfulAuthentication()} itself is provider-agnostic, so re-checking the
     * bound here catches anything a provider let through unfiltered - at the cost of a correctly-bounded
     * page coming back smaller than requested if a provider contributed non-matching results to it.
     * <p>
     * {@code LDAPStorageProvider} (without import) doesn't forward these two keys as LDAP criteria; it
     * ignores them so its users reach this filter, where their federated-storage timestamp (see
     * {@code AbstractUserAdapterFederatedStorage}) is evaluated. Because LDAP paginates before this filter
     * runs, a page can come back smaller than requested for such users.
     */
    private static Stream<UserModel> filterByLastSuccessfulAuthenticationBounds(Stream<UserModel> userModels, Map<String, String> attributes) {
        String afterStr = attributes.get(UserModel.LAST_SUCCESSFUL_AUTHENTICATION_AFTER);
        String beforeStr = attributes.get(UserModel.LAST_SUCCESSFUL_AUTHENTICATION_BEFORE);
        if (afterStr == null && beforeStr == null) {
            return userModels;
        }

        Long after = afterStr == null ? null : Long.valueOf(afterStr);
        Long before = beforeStr == null ? null : Long.valueOf(beforeStr);

        return userModels.filter(user -> {
            Long lastSuccessfulAuthentication = user.getLastSuccessfulAuthentication();
            if (lastSuccessfulAuthentication == null) {
                return false;
            }
            return (after == null || lastSuccessfulAuthentication >= after)
                    && (before == null || lastSuccessfulAuthentication <= before);
        });
    }

    /**
     * Only the JPA provider evaluates the last-successful-authentication bounds. In a realm without user
     * storage providers the provider-side {@code COUNT} is therefore exact, and stays the (scalar, constant
     * memory) path. Counts are post-filtered only where a user storage provider could ignore the bounds.
     */
    private boolean needsPostFilteredCount(Map<String, String> parameters) {
        boolean bounded = parameters.containsKey(UserModel.LAST_SUCCESSFUL_AUTHENTICATION_AFTER)
                || parameters.containsKey(UserModel.LAST_SUCCESSFUL_AUTHENTICATION_BEFORE);
        return bounded && realm.getStorageProviders(UserStorageProvider.class)
                .map(UserStorageProviderModel::new)
                .anyMatch(UserStorageProviderModel::isEnabled);
    }

    /**
     * Counts what {@code GET /users} would list for the same parameters, for realms where a user storage
     * provider may ignore a last-successful-authentication bound (e.g. user property file storage) and
     * would count never-authenticated or out-of-range users the listing drops via
     * {@link #filterByLastSuccessfulAuthenticationBounds}. The matching users are enumerated, the bound is
     * re-checked on each, and the same view-permission restriction as the listing is applied. This is a
     * full pass over the matches, so it is limited to {@link #needsPostFilteredCount}.
     */
    private int countWithLastSuccessfulAuthenticationBounds(Map<String, String> parameters, UserPermissionEvaluator usersEvaluator) {
        if (Profile.isFeatureEnabled(Profile.Feature.ADMIN_FINE_GRAINED_AUTHZ)) {
            Set<String> groupIds = auth.groups().getGroupIdsWithViewPermission();
            if (!groupIds.isEmpty()) {
                session.setAttribute(UserModel.GROUPS, groupIds);
            }
        }

        Long count = session.runAsReadOnly(() -> {
            Stream<UserModel> userModels = session.users().searchForUserStream(realm, parameters);
            userModels = filterByLastSuccessfulAuthenticationBounds(userModels, parameters);
            if (!AdminPermissionsSchema.SCHEMA.isAdminPermissionsEnabled(realm)) {
                usersEvaluator.grantIfNoPermission(session.getAttribute(UserModel.GROUPS) != null);
                userModels = userModels.filter(usersEvaluator::canView);
                usersEvaluator.grantIfNoPermission(session.getAttribute(UserModel.GROUPS) != null);
            }
            return userModels.count();
        });
        return count.intValue();
    }

    private Stream<UserRepresentation> toRepresentation(RealmModel realm, UserPermissionEvaluator usersEvaluator, Boolean briefRepresentation, Stream<UserModel> userModels) {
        boolean briefRep = Boolean.TRUE.equals(briefRepresentation);

        if (!AdminPermissionsSchema.SCHEMA.isAdminPermissionsEnabled(realm)) {
            usersEvaluator.grantIfNoPermission(session.getAttribute(UserModel.GROUPS) != null);
            userModels = userModels.filter(usersEvaluator::canView);
            usersEvaluator.grantIfNoPermission(session.getAttribute(UserModel.GROUPS) != null);
        }

        return userModels
                .map(user -> {
                    UserRepresentation userRep = ModelToRepresentation.toRepresentation(session, user, briefRep);
                    userRep.setAccess(usersEvaluator.getAccessForListing(user));
                    return userRep;
                });
    }
}
