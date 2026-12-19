package org.keycloak.authorization.authorization;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.keycloak.authorization.AuthorizationProvider;
import org.keycloak.authorization.Decision;
import org.keycloak.authorization.authorization.AuthorizationTokenService.KeycloakAuthorizationRequest;
import org.keycloak.authorization.model.ResourceServer;
import org.keycloak.authorization.permission.ResourcePermission;
import org.keycloak.authorization.policy.evaluation.DecisionPermissionCollector;
import org.keycloak.authorization.policy.evaluation.Evaluation;
import org.keycloak.representations.idm.authorization.Permission;

class GrantAllDecisionCollector implements Decision<Evaluation> {

    private Map<String, List<RequestedPermission>> outstandingPermissions;
    private final DecisionPermissionCollector delegate;
    private boolean granted;

    GrantAllDecisionCollector(AuthorizationProvider authorization, ResourceServer resourceServer,
                              KeycloakAuthorizationRequest request) {
        delegate = new DecisionPermissionCollector(authorization, resourceServer, request) {
            @Override
            protected void onGrant(Permission permission) {
                GrantAllDecisionCollector.this.onGrant(permission);
            }
        };
    }

    private void onGrant(Permission permission) {
        if (outstandingPermissions == null) {
            throw new IllegalStateException("Expected permissions must be registered before processing grants");
        }

        List<RequestedPermission> expectedPermissions = outstandingPermissions.get(permission.getResourceId());

        if (expectedPermissions != null) {
            expectedPermissions.removeIf(expectedPermission -> expectedPermission.grant(permission));

            if (expectedPermissions.isEmpty()) {
                outstandingPermissions.remove(permission.getResourceId());
            }
        }
    }

    @Override
    public void onDecision(Evaluation evaluation) {
        delegate.onDecision(evaluation);
    }

    @Override
    public void onComplete(ResourcePermission permission) {
        delegate.onComplete(permission);
    }

    @Override
    public void onComplete() {
        delegate.onComplete();
        granted = outstandingPermissions != null && outstandingPermissions.isEmpty();
    }

    @Override
    public void onError(Throwable cause) {
        delegate.onError(cause);
    }

    @Override
    public boolean isEvaluated(String scope) {
        return delegate.isEvaluated(scope);
    }

    boolean isGranted() {
        return granted;
    }

    void addExpectedPermission(String resourceId, RequestedPermission requestedPermission) {
        if (outstandingPermissions == null) {
            outstandingPermissions = new HashMap<>();
        }

        outstandingPermissions.computeIfAbsent(resourceId, ignored -> new ArrayList<>()).add(requestedPermission);
    }
}
