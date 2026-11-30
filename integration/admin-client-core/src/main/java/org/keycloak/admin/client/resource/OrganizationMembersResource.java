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

package org.keycloak.admin.client.resource;

import java.util.List;

import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.DefaultValue;
import jakarta.ws.rs.FormParam;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

import org.keycloak.representations.idm.MemberRepresentation;
import org.keycloak.representations.idm.MembershipType;
import org.keycloak.representations.idm.OrganizationRepresentation;

public interface OrganizationMembersResource {

    @POST
    @Consumes(MediaType.APPLICATION_JSON)
    Response addMember(String userId);

    @Path("{member-id}")
    @DELETE
    Response removeMember(@PathParam("member-id") String memberId);

    /**
     * Return all members in the organization.
     *
     * @return a list containing the organization members. Returns brief user representations by default.
     * @Deprecated Use {@link org.keycloak.admin.client.resource.OrganizationMembersResource#list} instead.
     */
    @Deprecated
    @GET
    @Produces(MediaType.APPLICATION_JSON)
    List<MemberRepresentation> getAll();

    /**
     * Return members in the organization.
     *
     * @param firstResult index of the first element (pagination offset).
     * @param maxResults the maximum number of results.
     * @return a list containing organization members. Returns brief user representations by default.
     *         Use {@link #list(Integer, Integer, boolean)} to control the representation type.
     */
    @GET
    @Produces(MediaType.APPLICATION_JSON)
    List<MemberRepresentation> list(
            @QueryParam("first") Integer firstResult,
            @QueryParam("max") Integer maxResults
    );

    /**
     * Return members in the organization.
     *
     * @param firstResult index of the first element (pagination offset).
     * @param maxResults the maximum number of results.
     * @param briefRepresentation if false, return the full representation. Otherwise, only the basic fields are returned. It is true by default. This parameter is available since Keycloak server 26.7.0
     * @return a list containing organization members.
     * @since Keycloak server 26.7
     */
    @GET
    @Produces(MediaType.APPLICATION_JSON)
    List<MemberRepresentation> list(
            @QueryParam("first") Integer firstResult,
            @QueryParam("max") Integer maxResults,
            @QueryParam("briefRepresentation") @DefaultValue("true") boolean briefRepresentation
    );

    /**
     * Return all organization members that match the specified filters.
     *
     * @param search a {@code String} representing either a member's username, e-mail, first name, or last name.
     * @param exact if {@code true}, the members will be searched using exact match for the {@code search} param - i.e.
     *              at least one of the username main attributes must match exactly the {@code search} param. If false,
     *              the method returns all members with at least one main attribute partially matching the {@code search} param.
     * @param first index of the first element (pagination offset).
     * @param max the maximum number of results.
     * @return a list containing the matched organization members. Returns brief user representations by default.
     *         Use {@link #search(String, Boolean, Integer, Integer, boolean)} to control the representation type.
     * @since Keycloak server 26.7.0
     */
    @GET
    @Produces(MediaType.APPLICATION_JSON)
    List<MemberRepresentation> search(
            @QueryParam("search") String search,
            @QueryParam("exact") Boolean exact,
            @QueryParam("first") Integer first,
            @QueryParam("max") Integer max
    );

    /**
     * Return all organization members that match the specified filters.
     *
     * @param search a {@code String} representing either a member's username, e-mail, first name, or last name.
     * @param exact if {@code true}, the members will be searched using exact match for the {@code search} param - i.e.
     *              at least one of the username main attributes must match exactly the {@code search} param. If false,
     *              the method returns all members with at least one main attribute partially matching the {@code search} param.
     * @param first index of the first element (pagination offset).
     * @param max the maximum number of results.
     * @param briefRepresentation if false, return the full representation. Otherwise, only the basic fields are returned. It is true by default. This parameter is available since Keycloak server 26.7.0
     * @return a list containing the matched organization members.
     * @since Keycloak server 26.7
     */
    @GET
    @Produces(MediaType.APPLICATION_JSON)
    List<MemberRepresentation> search(
            @QueryParam("search") String search,
            @QueryParam("exact") Boolean exact,
            @QueryParam("first") Integer first,
            @QueryParam("max") Integer max,
            @QueryParam("briefRepresentation") @DefaultValue("true") boolean briefRepresentation
    );

    /**
     * Return all organization members that match the specified filters.
     *
     * @param search a {@code String} representing either a member's username, e-mail, first name, or last name.
     * @param exact if {@code true}, the members will be searched using exact match for the {@code search} param - i.e.
     *              at least one of the username main attributes must match exactly the {@code search} param. If false,
     *              the method returns all members with at least one main attribute partially matching the {@code search} param.
     * @param membershipType The {@link org.keycloak.representations.idm.MembershipType}. The parameter is supported since Keycloak 26.1
     * @param first index of the first element (pagination offset).
     * @param max the maximum number of results.
     * @return a list containing the matched organization members. Returns brief user representations by default.
     *         Use {@link #search(String, Boolean, MembershipType, Integer, Integer, boolean)} to control the representation type.
     * @since Keycloak 26.1. Use method {@link #search(String, Boolean, Integer, Integer)} for the older versions of the Keycloak server
     */
    @GET
    @Produces(MediaType.APPLICATION_JSON)
    List<MemberRepresentation> search(
            @QueryParam("search") String search,
            @QueryParam("exact") Boolean exact,
            @QueryParam("membershipType") MembershipType membershipType,
            @QueryParam("first") Integer first,
            @QueryParam("max") Integer max
    );

    /**
     * Return all organization members that match the specified filters.
     *
     * @param search a {@code String} representing either a member's username, e-mail, first name, or last name.
     * @param exact if {@code true}, the members will be searched using exact match for the {@code search} param - i.e.
     *              at least one of the username main attributes must match exactly the {@code search} param. If false,
     *              the method returns all members with at least one main attribute partially matching the {@code search} param.
     * @param membershipType The {@link org.keycloak.representations.idm.MembershipType}. The parameter is supported since Keycloak 26.1
     * @param first index of the first element (pagination offset).
     * @param max the maximum number of results.
     * @param briefRepresentation if false, return the full representation. Otherwise, only the basic fields are returned. It is true by default.
     * @return a list containing the matched organization members.
     * @since Keycloak server 26.7
     */
    @GET
    @Produces(MediaType.APPLICATION_JSON)
    List<MemberRepresentation> search(
            @QueryParam("search") String search,
            @QueryParam("exact") Boolean exact,
            @QueryParam("membershipType") MembershipType membershipType,
            @QueryParam("first") Integer first,
            @QueryParam("max") Integer max,
            @QueryParam("briefRepresentation") @DefaultValue("true") boolean briefRepresentation
    );

    @Path("{id}")
    OrganizationMemberResource member(@PathParam("id") String id);

    /**
     * @deprecated Use {@link #inviteUser(String, String, String, String)} with an explicit {@code client_id} instead.
     */
    @Deprecated
    @POST
    @Path("invite-user")
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    Response inviteUser(@FormParam("email") String email,
                        @FormParam("firstName") String firstName,
                        @FormParam("lastName") String lastName);

    @POST
    @Path("invite-user")
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    Response inviteUser(@FormParam("email") String email,
                        @FormParam("firstName") String firstName,
                        @FormParam("lastName") String lastName,
                        @QueryParam("client_id") String clientId);

    /**
     * Invites a user by e-mail, granting the given roles when the invitation is accepted.
     *
     * @param email the e-mail address of the user to invite.
     * @param firstName the first name of the user to invite.
     * @param lastName the last name of the user to invite.
     * @param clientId the id of the client the user is redirected to after accepting the invitation.
     * @param roleIds the ids of the realm or client roles granted to the user when the invitation is accepted.
     * @since Keycloak server 27
     */
    @POST
    @Path("invite-user")
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    Response inviteUser(@FormParam("email") String email,
                        @FormParam("firstName") String firstName,
                        @FormParam("lastName") String lastName,
                        @QueryParam("client_id") String clientId,
                        @FormParam("roles") List<String> roleIds);

    /**
     * @deprecated Use {@link #inviteExistingUser(String, String)} with an explicit {@code client_id} instead.
     */
    @Deprecated
    @POST
    @Path("invite-existing-user")
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    Response inviteExistingUser(@FormParam("id") String id);

    @POST
    @Path("invite-existing-user")
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    Response inviteExistingUser(@FormParam("id") String id,
                                @QueryParam("client_id") String clientId);

    /**
     * Invites an existing user, granting the given roles when the invitation is accepted.
     *
     * @param id the id of the user to invite.
     * @param clientId the id of the client the user is redirected to after accepting the invitation.
     * @param roleIds the ids of the realm or client roles granted to the user when the invitation is accepted.
     * @since Keycloak server 27
     */
    @POST
    @Path("invite-existing-user")
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    Response inviteExistingUser(@FormParam("id") String id,
                                @QueryParam("client_id") String clientId,
                                @FormParam("roles") List<String> roleIds);

    /**
     * @since Keycloak server 26
     * @return count of members of the organization
     */
    @Path("count")
    @GET
    @Produces(MediaType.APPLICATION_JSON)
    Long count();

    @Path("{id}/organizations")
    @GET
    @Produces(MediaType.APPLICATION_JSON)
    List<OrganizationRepresentation> getOrganizations(
            @PathParam("id") String id,
            @QueryParam("briefRepresentation") @DefaultValue("true") boolean briefRepresentation);
}
