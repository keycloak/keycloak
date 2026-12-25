/*
 * Copyright 2026 Red Hat, Inc. and/or its affiliates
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

package org.keycloak.protocol.oidc.mappers;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.keycloak.models.ClientModel;
import org.keycloak.models.ClientSessionContext;
import org.keycloak.models.Constants;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.ProtocolMapperModel;
import org.keycloak.models.RealmModel;
import org.keycloak.models.RoleModel;
import org.keycloak.models.UserSessionModel;
import org.keycloak.models.utils.KeycloakModelUtils;
import org.keycloak.protocol.ProtocolMapperUtils;
import org.keycloak.protocol.oidc.OIDCLoginProtocol;
import org.keycloak.provider.ProviderConfigProperty;
import org.keycloak.representations.IDToken;

/**
 * Maps attributes of the user's roles to a token claim. Only the roles that are effective for the client,
 * after applying its role scope mappings, are taken into account.
 */
public class RoleAttributeMapper extends AbstractOIDCProtocolMapper implements OIDCAccessTokenMapper, OIDCIDTokenMapper, UserInfoTokenMapper, TokenIntrospectionTokenMapper {

    public static final String PROVIDER_ID = "oidc-role-attribute-mapper";

    public static final String ROLE = "role";

    public static final String ROLE_ATTRIBUTE = "role.attribute";

    private static final List<ProviderConfigProperty> configProperties = new ArrayList<>();

    static {
        ProviderConfigProperty property = new ProviderConfigProperty();
        property.setName(ROLE);
        property.setLabel("roleAttributeMapper.role.label");
        property.setHelpText("roleAttributeMapper.role.tooltip");
        property.setType(ProviderConfigProperty.ROLE_TYPE);
        configProperties.add(property);

        property = new ProviderConfigProperty();
        property.setName(ROLE_ATTRIBUTE);
        property.setLabel("roleAttributeMapper.attribute.label");
        property.setHelpText("roleAttributeMapper.attribute.tooltip");
        property.setType(ProviderConfigProperty.STRING_TYPE);
        configProperties.add(property);

        property = new ProviderConfigProperty();
        property.setName(ProtocolMapperUtils.USER_MODEL_CLIENT_ROLE_MAPPING_CLIENT_ID);
        property.setLabel(ProtocolMapperUtils.USER_MODEL_CLIENT_ROLE_MAPPING_CLIENT_ID_LABEL);
        property.setHelpText("roleAttributeMapper.clientId.tooltip");
        property.setType(ProviderConfigProperty.CLIENT_LIST_TYPE);
        configProperties.add(property);

        OIDCAttributeMapperHelper.addAttributeConfig(configProperties, RoleAttributeMapper.class);

        property = new ProviderConfigProperty();
        property.setName(ProtocolMapperUtils.MULTIVALUED);
        property.setLabel(ProtocolMapperUtils.MULTIVALUED_LABEL);
        property.setHelpText(ProtocolMapperUtils.MULTIVALUED_HELP_TEXT);
        property.setType(ProviderConfigProperty.BOOLEAN_TYPE);
        configProperties.add(property);
    }

    @Override
    public List<ProviderConfigProperty> getConfigProperties() {
        return configProperties;
    }

    @Override
    public String getId() {
        return PROVIDER_ID;
    }

    @Override
    public String getDisplayType() {
        return "Role Attribute";
    }

    @Override
    public String getDisplayCategory() {
        return TOKEN_MAPPER_CATEGORY;
    }

    @Override
    public String getHelpText() {
        return "Map attributes of the user's roles to a token claim.";
    }

    @Override
    protected void setClaim(IDToken token, ProtocolMapperModel mappingModel, UserSessionModel userSession, KeycloakSession keycloakSession,
                            ClientSessionContext clientSessionCtx) {
        String roleName = mappingModel.getConfig().get(ROLE);
        String attributeName = mappingModel.getConfig().get(ROLE_ATTRIBUTE);
        boolean attributeSet = attributeName != null && !attributeName.isBlank();
        Predicate<RoleModel> inRequestedAudience = isInRequestedAudience(clientSessionCtx);

        if (roleName != null && !roleName.isBlank()) {
            RoleModel role = KeycloakModelUtils.getRoleFromString(keycloakSession, userSession.getRealm(), roleName);
            if (role == null || !isFromEnabledContainer(role) || !inRequestedAudience.test(role)
                    || clientSessionCtx.getRolesStream().noneMatch(role::equals)) {
                return;
            }
            if (attributeSet) {
                OIDCAttributeMapperHelper.mapClaim(token, mappingModel, attributeValues(Stream.of(role), attributeName));
            } else {
                mapObjectClaim(token, mappingModel, sortedAttributes(role));
            }
            return;
        }

        Stream<RoleModel> roles = clientSessionCtx.getRolesStream().filter(inRequestedAudience);
        if (attributeSet) {
            // administrators of other clients could otherwise inject values into this claim
            ClientModel client = getAttributeClient(mappingModel, userSession.getRealm(), clientSessionCtx);
            roles = roles.filter(role -> !role.isClientRole()
                    || client != null && client.isEnabled() && client.getId().equals(role.getContainerId()));
            OIDCAttributeMapperHelper.mapClaim(token, mappingModel, attributeValues(roles, attributeName));
        } else {
            mapObjectClaim(token, mappingModel, groupByContainer(roles.filter(RoleAttributeMapper::isFromEnabledContainer)));
        }
    }

    public static ProtocolMapperModel create(String clientId, String role, String roleAttribute, String name, String tokenClaimName,
                                             boolean accessToken, boolean idToken, boolean introspectionEndpoint, boolean multivalued) {
        ProtocolMapperModel mapper = new ProtocolMapperModel();
        mapper.setName(name);
        mapper.setProtocolMapper(PROVIDER_ID);
        mapper.setProtocol(OIDCLoginProtocol.LOGIN_PROTOCOL);
        Map<String, String> config = new HashMap<>();
        if (clientId != null) config.put(ProtocolMapperUtils.USER_MODEL_CLIENT_ROLE_MAPPING_CLIENT_ID, clientId);
        if (role != null) config.put(ROLE, role);
        if (roleAttribute != null) config.put(ROLE_ATTRIBUTE, roleAttribute);
        config.put(OIDCAttributeMapperHelper.TOKEN_CLAIM_NAME, tokenClaimName);
        config.put(OIDCAttributeMapperHelper.INCLUDE_IN_ACCESS_TOKEN, String.valueOf(accessToken));
        config.put(OIDCAttributeMapperHelper.INCLUDE_IN_ID_TOKEN, String.valueOf(idToken));
        config.put(OIDCAttributeMapperHelper.INCLUDE_IN_INTROSPECTION, String.valueOf(introspectionEndpoint));
        config.put(ProtocolMapperUtils.MULTIVALUED, String.valueOf(multivalued));
        mapper.setConfig(config);
        return mapper;
    }

    private static void mapObjectClaim(IDToken token, ProtocolMapperModel mappingModel, Map<String, ?> attributes) {
        if (!attributes.isEmpty()) {
            OIDCAttributeMapperHelper.mapClaim(token, toObjectClaimModel(mappingModel), attributes);
        }
    }

    private static ProtocolMapperModel toObjectClaimModel(ProtocolMapperModel mappingModel) {
        // the claim is a JSON object regardless of the Claim JSON Type and Multivalued options
        Map<String, String> config = new HashMap<>(mappingModel.getConfig());
        config.remove(OIDCAttributeMapperHelper.JSON_TYPE);
        config.put(ProtocolMapperUtils.MULTIVALUED, Boolean.FALSE.toString());
        ProtocolMapperModel model = new ProtocolMapperModel();
        model.setName(mappingModel.getName());
        model.setConfig(config);
        return model;
    }

    private static boolean isFromEnabledContainer(RoleModel role) {
        // resource_access also leaves out roles of disabled and removed clients
        return !role.isClientRole() || role.getContainer() instanceof ClientModel client && client.isEnabled();
    }

    private static Predicate<RoleModel> isInRequestedAudience(ClientSessionContext clientSessionCtx) {
        // resource_access is also restricted to the requested audience, for example in token exchange
        ClientModel[] requestedAudienceClients = clientSessionCtx.getAttribute(Constants.REQUESTED_AUDIENCE_CLIENTS, ClientModel[].class);
        if (requestedAudienceClients == null) {
            return role -> true;
        }
        Set<String> requestedClientIds = Arrays.stream(requestedAudienceClients)
                .map(ClientModel::getId)
                .collect(Collectors.toSet());
        return role -> !role.isClientRole() || requestedClientIds.contains(role.getContainerId());
    }

    private static ClientModel getAttributeClient(ProtocolMapperModel mappingModel, RealmModel realm, ClientSessionContext clientSessionCtx) {
        String clientId = mappingModel.getConfig().get(ProtocolMapperUtils.USER_MODEL_CLIENT_ROLE_MAPPING_CLIENT_ID);
        if (clientId == null || clientId.isBlank()) {
            return clientSessionCtx.getClientSession().getClient();
        }
        return realm.getClientByClientId(clientId);
    }

    private static Set<String> attributeValues(Stream<RoleModel> roles, String attributeName) {
        return sortedValues(roles.flatMap(role -> role.getAttributeStream(attributeName)));
    }

    private static Set<String> sortedValues(Stream<String> values) {
        return values.filter(Objects::nonNull).collect(Collectors.toCollection(TreeSet::new));
    }

    private static Map<String, ?> groupByContainer(Stream<RoleModel> roles) {
        Map<String, Map<String, List<String>>> realmRoles = new TreeMap<>();
        Map<String, Map<String, Map<String, List<String>>>> clientRoles = new TreeMap<>();

        roles.forEach(role -> {
            Map<String, List<String>> attributes = sortedAttributes(role);
            if (attributes.isEmpty()) {
                return;
            }
            if (!role.isClientRole()) {
                realmRoles.put(role.getName(), attributes);
            } else if (role.getContainer() instanceof ClientModel client) {
                clientRoles.computeIfAbsent(client.getClientId(), clientId -> new TreeMap<>())
                        .put(role.getName(), attributes);
            }
        });

        Map<String, Object> claim = new TreeMap<>();
        if (!realmRoles.isEmpty()) {
            claim.put("realm", realmRoles);
        }
        if (!clientRoles.isEmpty()) {
            claim.put("clients", clientRoles);
        }
        return claim;
    }

    private static Map<String, List<String>> sortedAttributes(RoleModel role) {
        Map<String, List<String>> attributes = new TreeMap<>();
        role.getAttributes().forEach((name, values) -> {
            Set<String> sortedValues = sortedValues(values.stream());
            if (!sortedValues.isEmpty()) {
                attributes.put(name, new ArrayList<>(sortedValues));
            }
        });
        return attributes;
    }
}
