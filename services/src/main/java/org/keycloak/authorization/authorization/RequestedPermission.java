package org.keycloak.authorization.authorization;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import org.keycloak.authorization.model.Scope;
import org.keycloak.representations.idm.authorization.Permission;

class RequestedPermission {

    private final Map<String, Set<String>> remainingScopes = new HashMap<>();
    private final Set<String> scopes;
    private final boolean allScopes;
    private boolean incomplete;

    RequestedPermission(Set<String> scopes, boolean allScopes) {
        this.scopes = new HashSet<>(scopes);
        this.allScopes = allScopes;
    }

    boolean isAllScopes() {
        return allScopes;
    }

    void addResource(String resourceId) {
        addResource(resourceId, Set.of());
    }

    void addResource(String resourceId, Set<Scope> resolvedScopes) {
        Set<String> expectedScopes = new HashSet<>(scopes);

        if (allScopes) {
            resolvedScopes.forEach(scope -> expectedScopes.add(scope.getName()));
        }

        remainingScopes.putIfAbsent(resourceId, expectedScopes);
    }

    void markIncomplete() {
        incomplete = true;
    }

    boolean grant(Permission grant) {
        Set<String> remaining = remainingScopes.get(grant.getResourceId());

        if (remaining == null) {
            return false;
        }

        remaining.removeAll(grant.getScopes());
        if (remaining.isEmpty()) {
            remainingScopes.remove(grant.getResourceId());
        }

        return !incomplete && remainingScopes.isEmpty();
    }
}
