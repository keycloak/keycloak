package org.keycloak.services.client.scim;

import java.util.Set;
import java.util.function.Predicate;

import org.keycloak.client.clienttype.ClientTypeException;
import org.keycloak.models.ClientModel;
import org.keycloak.models.delegate.ClientModelLazyDelegate;

/**
 * A view of a client that is populated from the v2 payload, which does not fail when a payload value conflicts with a
 * client type constraint and a client policy executor writes the field as well. The executor's value wins over the
 * payload, and it is written afterwards, where a conflict with the client type is still rejected. The payload value
 * must not be written first, as the typed client would reject it before the executor's value is applied.
 * <p>
 * Only the setters that the typed client validates, that the population from the v2 payload calls and that client
 * policy executors can write are covered, as a conflict of any other write is not overridden by an executor: the
 * fields that are not populated cannot conflict, and an executor write of a field that is not recorded is rejected.
 */
class PolicyAwareClientModel extends ClientModelLazyDelegate {

    private final Predicate<String> fieldOverriddenByPolicy;
    private final Predicate<String> attributeOverriddenByPolicy;

    /**
     * @param fieldOverriddenByPolicy     tells whether a client policy executor supplies the value of the field, by the
     *                                    name used by {@link RecordingClientRepresentation}
     * @param attributeOverriddenByPolicy tells whether a client policy executor supplies the value of the attribute
     */
    PolicyAwareClientModel(ClientModel delegate, Predicate<String> fieldOverriddenByPolicy,
            Predicate<String> attributeOverriddenByPolicy) {
        super(() -> delegate);
        this.fieldOverriddenByPolicy = fieldOverriddenByPolicy;
        this.attributeOverriddenByPolicy = attributeOverriddenByPolicy;
    }

    private void setUnlessOverridden(String field, Runnable setter) {
        setUnlessOverridden(fieldOverriddenByPolicy.test(field), setter);
    }

    private void setUnlessOverridden(boolean overridden, Runnable setter) {
        try {
            setter.run();
        } catch (ClientTypeException e) {
            if (!overridden) {
                throw e;
            }
        }
    }

    @Override
    public void setAttribute(String name, String value) {
        setUnlessOverridden(attributeOverriddenByPolicy.test(name), () -> super.setAttribute(name, value));
    }

    @Override
    public void removeAttribute(String name) {
        setUnlessOverridden(attributeOverriddenByPolicy.test(name), () -> super.removeAttribute(name));
    }

    @Override
    public void setStandardFlowEnabled(boolean standardFlowEnabled) {
        setUnlessOverridden(RecordingClientRepresentation.STANDARD_FLOW_ENABLED,
                () -> super.setStandardFlowEnabled(standardFlowEnabled));
    }

    @Override
    public void setImplicitFlowEnabled(boolean implicitFlowEnabled) {
        setUnlessOverridden(RecordingClientRepresentation.IMPLICIT_FLOW_ENABLED,
                () -> super.setImplicitFlowEnabled(implicitFlowEnabled));
    }

    @Override
    public void setDirectAccessGrantsEnabled(boolean directAccessGrantsEnabled) {
        setUnlessOverridden(RecordingClientRepresentation.DIRECT_ACCESS_GRANTS_ENABLED,
                () -> super.setDirectAccessGrantsEnabled(directAccessGrantsEnabled));
    }

    @Override
    public void setFrontchannelLogout(boolean frontchannelLogout) {
        setUnlessOverridden(RecordingClientRepresentation.FRONTCHANNEL_LOGOUT,
                () -> super.setFrontchannelLogout(frontchannelLogout));
    }

    @Override
    public void setWebOrigins(Set<String> webOrigins) {
        setUnlessOverridden(RecordingClientRepresentation.WEB_ORIGINS, () -> super.setWebOrigins(webOrigins));
    }

    @Override
    public void setRedirectUris(Set<String> redirectUris) {
        setUnlessOverridden(RecordingClientRepresentation.REDIRECT_URIS, () -> super.setRedirectUris(redirectUris));
    }
}
