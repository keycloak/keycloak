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
import java.util.Set;
import java.util.stream.Stream;

import org.keycloak.broker.provider.ConfigConstants;
import org.keycloak.models.IdentityProviderMapperModel;
import org.keycloak.models.ModelValidationException;
import org.keycloak.models.RoleModel;
import org.keycloak.models.utils.KeycloakModelUtils;

/**
 * Updates a role reference a in mapper config, when a role name changes.
 * <p>
 * A role reference can be ambiguous (see {@link RoleReferenceResolver}), and the lookup cache used at login can return
 * another role than a fresh lookup. So the role name is only changed if no mapper reference that is affected by it can
 * end up granting another role, otherwise the change is rejected. All references are checked before the first mapper
 * is updated.
 *
 * @author <a href="mailto:daniel.fesenmeyer@bosch.io">Daniel Fesenmeyer</a>
 */
public class RoleConfigPropertyByRoleNameSynchronizer implements ConfigSynchronizer<RoleModel.RoleNameChangeEvent> {

    public static final RoleConfigPropertyByRoleNameSynchronizer INSTANCE =
            new RoleConfigPropertyByRoleNameSynchronizer();

    private RoleConfigPropertyByRoleNameSynchronizer() {
        // noop
    }

    @Override
    public Class<RoleModel.RoleNameChangeEvent> getEventClass() {
        return RoleModel.RoleNameChangeEvent.class;
    }

    @Override
    public void handleEvent(RoleModel.RoleNameChangeEvent event) {
        if (event.getPreviousName() == null || event.getNewName() == null
                || event.getPreviousName().equals(event.getNewName())) {
            LOG.debugf("Ignoring role name change event without an actual change of the role name (previous: '%s', new: '%s').",
                    event.getPreviousName(), event.getNewName());
            return;
        }

        String currentRoleValue = KeycloakModelUtils.buildRoleQualifier(event.getClientId(), event.getPreviousName());
        String newRoleValue = KeycloakModelUtils.buildRoleQualifier(event.getClientId(), event.getNewName());
        RoleReferenceResolver before = RoleReferenceResolver.beforeRoleNameChange(event.getRealm(), event.getClientId(),
                event.getPreviousName(), event.getNewName());
        RoleReferenceResolver after = RoleReferenceResolver.afterRoleNameChange(event.getRealm(), event.getClientId(),
                event.getPreviousName(), event.getNewName());

        List<IdentityProviderMapperModel> rewrites = new ArrayList<>();
        // The mappers that refer to the current qualifier are rewritten. The ones that refer to the new qualifier are
        // not, but they can start to refer to the renamed role (or to another role too), so they are checked as well.
        // A reference can be ambiguous (e.g. 'my.sub.admin' can be the role 'sub.admin' of the client 'my' or the role
        // 'admin' of the client 'my.sub'), so no other reference can refer to the renamed role.
        for (IdentityProviderMapperModel idpMapper : findMappers(event, currentRoleValue, newRoleValue)) {
            String roleValue = idpMapper.getConfig().get(ConfigConstants.ROLE);
            Set<RoleReferenceResolver.RoleCandidate> rolesBefore = before.candidates(roleValue);
            // a reference that cannot be resolved to any role (e.g. too many dots) is not active, so it is left alone
            boolean rewrite = currentRoleValue.equals(roleValue) && !rolesBefore.isEmpty();
            String roleValueAfter = rewrite ? newRoleValue : roleValue;

            // Client IDs and role names can both contain dots, so the same string can also be resolved to a realm role
            // or to the role of another client (e.g. the role 'sub.admin' of the client 'my' and the role 'admin' of
            // the client 'my.sub'), depending on the content of the lookup cache of the node that handles the login.
            // A mapper that is affected by the change is only safe if its reference is not ambiguous and does not
            // end up referring to another role, so that it cannot grant another role than the one it is configured for.
            if (!RoleReferenceResolver.isSafe(rolesBefore, after.candidates(roleValueAfter), rewrite)) {
                LOG.warnf("Rejecting the change of the role name from '%s' to '%s' in realm '%s': the role reference '%s' of mapper '%s' of IDP '%s' could refer to another role afterwards.",
                        currentRoleValue, newRoleValue, event.getRealm().getName(), roleValue,
                        idpMapper.getName(), idpMapper.getIdentityProviderAlias());
                throw new ModelValidationException(
                        "The role name cannot be changed, as it would make an identity provider mapper role reference ambiguous with a role of another client or a realm role.");
            }
            if (rewrite) {
                rewrites.add(idpMapper);
            }
        }

        for (IdentityProviderMapperModel idpMapper : rewrites) {
            idpMapper.getConfig().put(ConfigConstants.ROLE, newRoleValue);
            logEventProcessed(ConfigConstants.ROLE, currentRoleValue, newRoleValue, event.getRealm().getName(),
                    idpMapper.getName(), idpMapper.getIdentityProviderAlias());
            event.getKeycloakSession().identityProviders().updateMapper(idpMapper);
        }
    }

    /**
     * Finds the mappers with exactly one of the role references. The search treats a trailing '*' as a wildcard, so the
     * match is verified for each result.
     */
    private static Iterable<IdentityProviderMapperModel> findMappers(RoleModel.RoleNameChangeEvent event,
            String currentRoleValue, String newRoleValue) {
        Map<String, IdentityProviderMapperModel> mappers = new LinkedHashMap<>();
        for (String roleValue : List.of(currentRoleValue, newRoleValue)) {
            try (Stream<IdentityProviderMapperModel> found = event.getKeycloakSession().identityProviders()
                    .getMappersStream(Map.of(ConfigConstants.ROLE, roleValue), null, null)) {
                found.filter(idpMapper -> roleValue.equals(idpMapper.getConfig().get(ConfigConstants.ROLE)))
                        .forEach(idpMapper -> mappers.putIfAbsent(idpMapper.getId(), idpMapper));
            }
        }
        return mappers.values();
    }
}
