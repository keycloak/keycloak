/*
 * Copyright 2022 Red Hat, Inc. and/or its affiliates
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

package org.keycloak.broker.provider.mappersync;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import org.keycloak.broker.provider.ConfigConstants;
import org.keycloak.models.ClientModel;
import org.keycloak.models.IdentityProviderMapperModel;
import org.keycloak.models.ModelValidationException;
import org.keycloak.models.RealmModel;

import static org.keycloak.models.utils.KeycloakModelUtils.CLIENT_ROLE_SEPARATOR;
import static org.keycloak.models.utils.KeycloakModelUtils.MAX_CLIENT_LOOKUPS_DURING_ROLE_RESOLVE;

/**
 * Updates a role reference in a mapper config, when a client ID changes.
 * <p>
 * A role reference can be ambiguous (see {@link RoleReferenceResolver}), and the lookup cache used at login can return
 * another role than a fresh lookup. So the client ID is only changed if no mapper reference that is affected by it can
 * end up granting another role, otherwise the change is rejected. All references are checked before the first mapper
 * is updated.
 *
 * @author <a href="mailto:daniel.fesenmeyer@bosch.io">Daniel Fesenmeyer</a>
 */
public class RoleConfigPropertyByClientIdSynchronizer implements ConfigSynchronizer<ClientModel.ClientIdChangeEvent> {

    public static final RoleConfigPropertyByClientIdSynchronizer INSTANCE =
            new RoleConfigPropertyByClientIdSynchronizer();

    private RoleConfigPropertyByClientIdSynchronizer() {
        // noop
    }

    @Override
    public Class<ClientModel.ClientIdChangeEvent> getEventClass() {
        return ClientModel.ClientIdChangeEvent.class;
    }

    @Override
    public void handleEvent(ClientModel.ClientIdChangeEvent event) {
        String previousClientId = event.getPreviousClientId();
        String newClientId = event.getNewClientId();

        // never rewrite references if the client ID did not actually change to a new value
        if (previousClientId == null || newClientId == null || previousClientId.equals(newClientId)) {
            LOG.debugf("Ignoring client ID change event without an actual change of the client ID (previous: '%s', new: '%s').",
                    previousClientId, newClientId);
            return;
        }

        ClientModel updatedClient = event.getUpdatedClient();
        RealmModel realm = updatedClient.getRealm();
        String previousPrefix = previousClientId + CLIENT_ROLE_SEPARATOR;
        String newPrefix = newClientId + CLIENT_ROLE_SEPARATOR;
        RoleReferenceResolver before =
                RoleReferenceResolver.beforeClientIdChange(realm, updatedClient, previousClientId, newClientId);
        RoleReferenceResolver after =
                RoleReferenceResolver.afterClientIdChange(realm, updatedClient, previousClientId, newClientId);

        List<PendingRewrite> rewrites = new ArrayList<>();
        // The mappers with a reference that starts with the previous client ID can refer to a role of the client. The
        // ones with a reference that starts with the new client ID can start to refer to a role of the client too (e.g.
        // the new client ID 'other.sub' shadows the prefix of the reference 'other.sub.admin' to the role 'sub.admin'
        // of the client 'other'), so they are checked as well.
        for (IdentityProviderMapperModel idpMapper : findCandidateMappers(event, previousPrefix, newPrefix)) {
            String currentRoleValue = idpMapper.getConfig().get(ConfigConstants.ROLE);
            boolean rewrite = isRoleOfChangedClient(before, updatedClient, currentRoleValue, previousPrefix);
            // keep the complete role name, as it may contain dots itself
            String newRoleValue = rewrite ? newPrefix + currentRoleValue.substring(previousPrefix.length()) : currentRoleValue;

            // A mapper that is affected by the change is only safe if its reference is not ambiguous and does not end
            // up referring to another role, so that it cannot grant another role than the one it is configured for,
            // depending on the content of the lookup cache of the node that handles the login. This covers a realm role
            // or the role of another client that has the same qualified name as the role of the renamed client.
            if (!RoleReferenceResolver.isSafe(before.candidates(currentRoleValue), after.candidates(newRoleValue), rewrite)) {
                throw rejectChange(event, realm.getName(), currentRoleValue, idpMapper);
            }
            if (rewrite) {
                rewrites.add(new PendingRewrite(idpMapper, currentRoleValue, newRoleValue));
            }
        }

        for (PendingRewrite rewrite : rewrites) {
            rewrite.mapper().getConfig().put(ConfigConstants.ROLE, rewrite.newRoleValue());
            logEventProcessed(ConfigConstants.ROLE, rewrite.currentRoleValue(), rewrite.newRoleValue(), realm.getName(),
                    rewrite.mapper().getName(), rewrite.mapper().getIdentityProviderAlias());
            event.getKeycloakSession().identityProviders().updateMapper(rewrite.mapper());
        }
    }

    private record PendingRewrite(IdentityProviderMapperModel mapper, String currentRoleValue, String newRoleValue) {
    }

    /**
     * Finds the mappers with a role that starts with the previous or with the new client ID. The query only
     * pre-selects candidates (it is a prefix search, in which '*' characters of the client ID are wildcards too), so the
     * prefix is verified for each candidate.
     */
    private static Iterable<IdentityProviderMapperModel> findCandidateMappers(ClientModel.ClientIdChangeEvent event,
            String previousPrefix, String newPrefix) {
        Map<String, IdentityProviderMapperModel> mappers = new LinkedHashMap<>();
        for (String prefix : List.of(previousPrefix, newPrefix)) {
            try (Stream<IdentityProviderMapperModel> found = event.getKeycloakSession().identityProviders()
                    .getMappersStream(Map.of(ConfigConstants.ROLE, prefix + "*"), null, null)) {
                found.filter(idpMapper -> {
                    String roleValue = idpMapper.getConfig().get(ConfigConstants.ROLE);
                    return roleValue != null && roleValue.startsWith(prefix);
                }).forEach(idpMapper -> mappers.putIfAbsent(idpMapper.getId(), idpMapper));
            }
        }
        return mappers.values();
    }

    private static ModelValidationException rejectChange(ClientModel.ClientIdChangeEvent event, String realmName,
            String roleValue, IdentityProviderMapperModel idpMapper) {
        LOG.warnf("Rejecting the change of the client ID from '%s' to '%s' in realm '%s': the role reference '%s' of mapper '%s' of IDP '%s' could refer to another role afterwards.",
                event.getPreviousClientId(), event.getNewClientId(), realmName, roleValue,
                idpMapper.getName(), idpMapper.getIdentityProviderAlias());
        return new ModelValidationException(
                "The client ID cannot be changed, as it would make an identity provider mapper role reference ambiguous with a role of another client or a realm role.");
    }

    /**
     * Checks that the role reference is resolved to a role of the changed client, the same way as when it is used: the
     * longest prefix that is the ID of an existing client wins, so a reference like {@code my.client.admin} starting
     * with the previous client ID {@code my} may belong to another existing client with the ID {@code my.client}.
     *
     * @param resolver resolver for the state before the change of the client ID
     */
    private static boolean isRoleOfChangedClient(RoleReferenceResolver resolver, ClientModel changedClient, String roleValue,
            String previousPrefix) {
        if (roleValue == null || !roleValue.startsWith(previousPrefix)) {
            return false;
        }

        int lookups = 0;
        int separatorIndex = roleValue.indexOf(CLIENT_ROLE_SEPARATOR, previousPrefix.length());
        while (separatorIndex >= 0) {
            // one more lookup is needed for the previous client ID itself, so the reference can only be resolved
            // at runtime if the lookups for the longer prefixes stay below the limit
            if (++lookups >= MAX_CLIENT_LOOKUPS_DURING_ROLE_RESOLVE) {
                // cannot be resolved, so do not touch the mapper
                return false;
            }
            ClientModel otherClient = resolver.getClient(roleValue.substring(0, separatorIndex));
            if (otherClient != null && !otherClient.getId().equals(changedClient.getId())) {
                return false;
            }
            separatorIndex = roleValue.indexOf(CLIENT_ROLE_SEPARATOR, separatorIndex + 1);
        }
        return true;
    }
}
