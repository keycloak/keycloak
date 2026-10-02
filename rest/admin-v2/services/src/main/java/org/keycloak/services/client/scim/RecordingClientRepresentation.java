package org.keycloak.services.client.scim;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.keycloak.representations.idm.ClientRepresentation;
import org.keycloak.util.JsonSerialization;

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
 */
class RecordingClientRepresentation extends ClientRepresentation {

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
    private Map<String, String> attributesBeforeEvent;
    private boolean recording;

    static RecordingClientRepresentation copyOf(ClientRepresentation source) {
        return JsonSerialization.mapper.convertValue(source, RecordingClientRepresentation.class);
    }

    void startRecording() {
        attributesBeforeEvent = getAttributes() == null ? null : new LinkedHashMap<>(getAttributes());
        recording = true;
    }

    boolean isTouched(String field) {
        return touchedFields.contains(field);
    }

    Map<String, String> attributesBeforeEvent() {
        return attributesBeforeEvent;
    }

    private void touch(String field) {
        if (recording) {
            touchedFields.add(field);
        }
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
}
