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

package org.keycloak.services.clientregistration;

import java.net.URI;

import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

import org.keycloak.authorization.fgap.AdminPermissionsSchema;
import org.keycloak.models.ClientModel;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.utils.ModelToRepresentation;
import org.keycloak.models.utils.RepresentationToModel;
import org.keycloak.representations.idm.ClientRepresentation;
import org.keycloak.representations.idm.authorization.ResourceServerRepresentation;

/**
 * @author <a href="mailto:sthorger@redhat.com">Stian Thorgersen</a>
 */

/**
 * @deprecated This provider is deprecated for removal since Keycloak 26.8.
 * Use the Admin REST API or the OpenID Connect dynamic client registration endpoint
 * ({@code /realms/<realm>/clients-registrations/openid-connect}) instead.
 */
@Deprecated(forRemoval = true, since = "26.8")
public class DefaultClientRegistrationProvider extends AbstractClientRegistrationProvider {

    public DefaultClientRegistrationProvider(KeycloakSession session) {
        super(session);
    }

    @POST
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    public Response createDefault(ClientRepresentation client) {
        DefaultClientRegistrationContext context = new DefaultClientRegistrationContext(session, client, this);
        client = create(context);
        ClientModel clientModel = session.getContext().getRealm().getClientByClientId(client.getClientId());
        validateClient(client, true);
        client.setProtocolMappers(ModelToRepresentation.toRepresentation(clientModel, session).getProtocolMappers());
        URI uri = session.getContext().getUri().getAbsolutePathBuilder().path(client.getClientId()).build();
        return Response.created(uri).entity(client).build();
    }

    @GET
    @Path("{clientId}")
    @Produces(MediaType.APPLICATION_JSON)
    public Response getDefault(@PathParam("clientId") String clientId) {
        ClientModel client = session.getContext().getRealm().getClientByClientId(clientId);
        ClientRepresentation clientRepresentation = get(client);
        return Response.ok(clientRepresentation).build();
    }

    @PUT
    @Path("{clientId}")
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    public Response updateDefault(@PathParam("clientId") String clientId, ClientRepresentation client) {
        DefaultClientRegistrationContext context = new DefaultClientRegistrationContext(session, client, this);
        ResourceServerRepresentation authorizationSettings = client.getAuthorizationSettings();
        client = update(clientId, context);
        updateAuthorizationSettings(client, authorizationSettings);
        validateClient(client, false);
        client.setProtocolMappers(ModelToRepresentation.toRepresentation(session.getContext()
                .getRealm()
                .getClientByClientId(clientId), session).getProtocolMappers());
        return Response.ok(client).build();
    }

    @DELETE
    @Path("{clientId}")
    public void deleteDefault(@PathParam("clientId") String clientId) {
        delete(clientId);
    }

    private void updateAuthorizationSettings(ClientRepresentation rep, ResourceServerRepresentation authorizationSettings) {
        rep.setAuthorizationSettings(authorizationSettings);
        ClientModel client = session.getContext().getRealm().getClientByClientId(rep.getClientId());
        AdminPermissionsSchema.SCHEMA.throwExceptionIfAdminPermissionClient(session, client.getId());
        boolean serviceAccountsEnabled = client.isServiceAccountsEnabled();

        RepresentationToModel.importAuthorizationSettings(rep, client, session);

        // Restore service accounts state to prevent registration
        // access tokens from re-enabling an admin-disabled flag during authorization settings import.
        if (auth.isRegistrationAccessToken() && client.isServiceAccountsEnabled() != serviceAccountsEnabled) {
            client.setServiceAccountsEnabled(serviceAccountsEnabled);
        }
    }
}
