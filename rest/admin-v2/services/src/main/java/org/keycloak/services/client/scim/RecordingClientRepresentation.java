package org.keycloak.services.client.scim;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import org.keycloak.representations.idm.ClientRepresentation;
import org.keycloak.representations.idm.ProtocolMapperRepresentation;
import org.keycloak.representations.idm.authorization.ResourceServerRepresentation;
import org.keycloak.util.JsonSerialization;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

/**
 * A {@link ClientRepresentation} that records which fields client policy executors write when
 * auto-configuring a client, so that the Admin API v2, which populates the stored client from the
 * v2 payload, can apply the executors' changes afterwards. Every write is recorded, including
 * writes of a value the representation already has: the temporary representation is built from
 * the v2 payload alone, so a value that is unchanged for the representation may still differ from
 * what the stored client has.
 * <p>
 * {@link #startRecording()} also snapshots the attributes, so that a plain before/after
 * comparison covers every mutation path on the map, including replacement and mutation through
 * its views. Writes are only recorded once {@link #startRecording()} has been called, so that
 * populating the representation from the v2 payload is not mistaken for executor changes.
 * <p>
 * Changes to the fields that are not recorded cannot be applied to the stored client. Every invocation of their setters
 * is recorded as well, even when it writes the value the representation already has, as the representation is built
 * from the v2 payload alone and the stored client may have a different value. Changes that do not go through a setter,
 * such as the in-place mutation of a collection, are detected by comparing the representation with a snapshot taken by
 * {@link #startRecording()}, see {@link #unsupportedChanges()}.
 * A field is therefore supported exactly when it has a recording setter below, and the caller must apply each of them.
 * The snapshot is taken after the representation was populated from the v2 payload and adjusted for the protocol,
 * so those writes are not mistaken for executor changes. Nulls are not part of it, as {@link JsonSerialization#mapper}
 * omits them, which is the same mapper that {@link #copyOf} uses.
 */
class RecordingClientRepresentation extends ClientRepresentation {

    static final String NAME = "name";
    static final String DESCRIPTION = "description";
    static final String ROOT_URL = "rootUrl";
    static final String ADMIN_URL = "adminUrl";
    static final String BASE_URL = "baseUrl";
    static final String ENABLED = "enabled";
    static final String ALWAYS_DISPLAY_IN_CONSOLE = "alwaysDisplayInConsole";
    static final String NOT_BEFORE = "notBefore";
    static final String NODE_RE_REGISTRATION_TIMEOUT = "nodeReRegistrationTimeout";
    static final String WEB_ORIGINS = "webOrigins";
    static final String FULL_SCOPE_ALLOWED = "fullScopeAllowed";
    static final String CONSENT_REQUIRED = "consentRequired";
    static final String STANDARD_FLOW_ENABLED = "standardFlowEnabled";
    static final String IMPLICIT_FLOW_ENABLED = "implicitFlowEnabled";
    static final String DIRECT_ACCESS_GRANTS_ENABLED = "directAccessGrantsEnabled";
    static final String FRONTCHANNEL_LOGOUT = "frontchannelLogout";
    static final String CLIENT_AUTHENTICATOR_TYPE = "clientAuthenticatorType";
    static final String REDIRECT_URIS = "redirectUris";

    private static final long serialVersionUID = 1L;

    private final Set<String> touchedFields = new LinkedHashSet<>();
    private final Set<String> unsupportedWrites = new LinkedHashSet<>();
    private Map<String, String> attributesBeforeEvent;
    private JsonNode snapshot;
    private boolean recording;

    static RecordingClientRepresentation copyOf(ClientRepresentation source) {
        return JsonSerialization.mapper.convertValue(source, RecordingClientRepresentation.class);
    }

    void startRecording() {
        attributesBeforeEvent = getAttributes() == null ? null : new LinkedHashMap<>(getAttributes());
        snapshot = JsonSerialization.mapper.valueToTree(this);
        recording = true;
    }

    /**
     * @return the fields that the executors wrote or changed and that are not recorded, so that they cannot be applied
     *         to the stored client, including the ones that were set to null, were set to the value they already had,
     *         or whose collection was mutated in place
     */
    List<String> unsupportedChanges() {
        ObjectNode before = (ObjectNode) snapshot;
        ObjectNode after = JsonSerialization.mapper.valueToTree(this);
        Set<String> changed = new LinkedHashSet<>(unsupportedWrites);
        Set<String> names = new LinkedHashSet<>();
        before.fieldNames().forEachRemaining(names::add);
        after.fieldNames().forEachRemaining(names::add);
        for (String name : names) {
            if (!touchedFields.contains(name) && !"attributes".equals(name) && !Objects.equals(before.get(name), after.get(name))) {
                changed.add(name);
            }
        }
        return new ArrayList<>(changed);
    }

    boolean isTouched(String field) {
        return touchedFields.contains(field);
    }

    /**
     * @return whether the field was written, and its value is not null, so that it is applied to the stored client
     *         and wins over the v2 payload. The names of the field constants are the JSON property names.
     */
    boolean hasWrittenValue(String field) {
        return touchedFields.contains(field) && JsonSerialization.mapper.valueToTree(this).hasNonNull(field);
    }

    Map<String, String> attributesBeforeEvent() {
        return attributesBeforeEvent;
    }

    private void touch(String field) {
        if (recording) {
            touchedFields.add(field);
        }
    }

    private void unsupportedWrite(String field) {
        if (recording) {
            unsupportedWrites.add(field);
        }
    }

    @Override
    public void setName(String name) {
        super.setName(name);
        touch(NAME);
    }

    @Override
    public void setDescription(String description) {
        super.setDescription(description);
        touch(DESCRIPTION);
    }

    @Override
    public void setRootUrl(String rootUrl) {
        super.setRootUrl(rootUrl);
        touch(ROOT_URL);
    }

    @Override
    public void setAdminUrl(String adminUrl) {
        super.setAdminUrl(adminUrl);
        touch(ADMIN_URL);
    }

    @Override
    public void setBaseUrl(String baseUrl) {
        super.setBaseUrl(baseUrl);
        touch(BASE_URL);
    }

    @Override
    public void setEnabled(Boolean enabled) {
        super.setEnabled(enabled);
        touch(ENABLED);
    }

    @Override
    public void setAlwaysDisplayInConsole(Boolean alwaysDisplayInConsole) {
        super.setAlwaysDisplayInConsole(alwaysDisplayInConsole);
        touch(ALWAYS_DISPLAY_IN_CONSOLE);
    }

    @Override
    public void setNotBefore(Integer notBefore) {
        super.setNotBefore(notBefore);
        touch(NOT_BEFORE);
    }

    @Override
    public void setNodeReRegistrationTimeout(Integer nodeReRegistrationTimeout) {
        super.setNodeReRegistrationTimeout(nodeReRegistrationTimeout);
        touch(NODE_RE_REGISTRATION_TIMEOUT);
    }

    @Override
    public void setWebOrigins(List<String> webOrigins) {
        super.setWebOrigins(webOrigins);
        touch(WEB_ORIGINS);
    }

    @Override
    public void setFullScopeAllowed(Boolean fullScopeAllowed) {
        super.setFullScopeAllowed(fullScopeAllowed);
        touch(FULL_SCOPE_ALLOWED);
    }

    @Override
    public void setConsentRequired(Boolean consentRequired) {
        super.setConsentRequired(consentRequired);
        touch(CONSENT_REQUIRED);
    }

    @Override
    public void setStandardFlowEnabled(Boolean standardFlowEnabled) {
        super.setStandardFlowEnabled(standardFlowEnabled);
        touch(STANDARD_FLOW_ENABLED);
    }

    @Override
    public void setImplicitFlowEnabled(Boolean implicitFlowEnabled) {
        super.setImplicitFlowEnabled(implicitFlowEnabled);
        touch(IMPLICIT_FLOW_ENABLED);
    }

    @Override
    public void setDirectAccessGrantsEnabled(Boolean directAccessGrantsEnabled) {
        super.setDirectAccessGrantsEnabled(directAccessGrantsEnabled);
        touch(DIRECT_ACCESS_GRANTS_ENABLED);
    }

    @Override
    public void setFrontchannelLogout(Boolean frontchannelLogout) {
        super.setFrontchannelLogout(frontchannelLogout);
        touch(FRONTCHANNEL_LOGOUT);
    }

    @Override
    public void setClientAuthenticatorType(String clientAuthenticatorType) {
        super.setClientAuthenticatorType(clientAuthenticatorType);
        touch(CLIENT_AUTHENTICATOR_TYPE);
    }

    @Override
    public void setRedirectUris(List<String> redirectUris) {
        super.setRedirectUris(redirectUris);
        touch(REDIRECT_URIS);
    }

    // the setters below are not supported, writing any of them is rejected by unsupportedChanges()

    @Override
    public void setId(String id) {
        super.setId(id);
        unsupportedWrite("id");
    }

    @Override
    public void setClientId(String clientId) {
        super.setClientId(clientId);
        unsupportedWrite("clientId");
    }

    @Override
    public void setType(String type) {
        super.setType(type);
        unsupportedWrite("type");
    }

    @Override
    @SuppressWarnings("deprecation")
    public void setSurrogateAuthRequired(Boolean surrogateAuthRequired) {
        super.setSurrogateAuthRequired(surrogateAuthRequired);
        unsupportedWrite("surrogateAuthRequired");
    }

    @Override
    public void setSecret(String secret) {
        super.setSecret(secret);
        unsupportedWrite("secret");
    }

    @Override
    public void setRegistrationAccessToken(String registrationAccessToken) {
        super.setRegistrationAccessToken(registrationAccessToken);
        unsupportedWrite("registrationAccessToken");
    }

    @Override
    @SuppressWarnings("deprecation")
    public void setDefaultRoles(String[] defaultRoles) {
        super.setDefaultRoles(defaultRoles);
        unsupportedWrite("defaultRoles");
    }

    @Override
    public void setBearerOnly(Boolean bearerOnly) {
        super.setBearerOnly(bearerOnly);
        unsupportedWrite("bearerOnly");
    }

    @Override
    public void setServiceAccountsEnabled(Boolean serviceAccountsEnabled) {
        super.setServiceAccountsEnabled(serviceAccountsEnabled);
        unsupportedWrite("serviceAccountsEnabled");
    }

    @Override
    public void setServiceAccountUserId(String serviceAccountUserId) {
        super.setServiceAccountUserId(serviceAccountUserId);
        unsupportedWrite("serviceAccountUserId");
    }

    @Override
    public void setAuthorizationServicesEnabled(Boolean authorizationServicesEnabled) {
        super.setAuthorizationServicesEnabled(authorizationServicesEnabled);
        unsupportedWrite("authorizationServicesEnabled");
    }

    @Override
    @SuppressWarnings("deprecation")
    public void setDirectGrantsOnly(Boolean directGrantsOnly) {
        super.setDirectGrantsOnly(directGrantsOnly);
        unsupportedWrite("directGrantsOnly");
    }

    @Override
    public void setPublicClient(Boolean publicClient) {
        super.setPublicClient(publicClient);
        unsupportedWrite("publicClient");
    }

    @Override
    public void setProtocol(String protocol) {
        super.setProtocol(protocol);
        unsupportedWrite("protocol");
    }

    @Override
    public void setAuthenticationFlowBindingOverrides(Map<String, String> authenticationFlowBindingOverrides) {
        super.setAuthenticationFlowBindingOverrides(authenticationFlowBindingOverrides);
        unsupportedWrite("authenticationFlowBindingOverrides");
    }

    @Override
    public void setRegisteredNodes(Map<String, Integer> registeredNodes) {
        super.setRegisteredNodes(registeredNodes);
        unsupportedWrite("registeredNodes");
    }

    @Override
    public void setProtocolMappers(List<ProtocolMapperRepresentation> protocolMappers) {
        super.setProtocolMappers(protocolMappers);
        unsupportedWrite("protocolMappers");
    }

    @Override
    public void setDefaultClientScopes(List<String> defaultClientScopes) {
        super.setDefaultClientScopes(defaultClientScopes);
        unsupportedWrite("defaultClientScopes");
    }

    @Override
    public void setOptionalClientScopes(List<String> optionalClientScopes) {
        super.setOptionalClientScopes(optionalClientScopes);
        unsupportedWrite("optionalClientScopes");
    }

    @Override
    public void setAuthorizationSettings(ResourceServerRepresentation authorizationSettings) {
        super.setAuthorizationSettings(authorizationSettings);
        unsupportedWrite("authorizationSettings");
    }

    @Override
    public void setAccess(Map<String, Boolean> access) {
        super.setAccess(access);
        unsupportedWrite("access");
    }

    @Override
    public void setOrigin(String origin) {
        super.setOrigin(origin);
        unsupportedWrite("origin");
    }
}
