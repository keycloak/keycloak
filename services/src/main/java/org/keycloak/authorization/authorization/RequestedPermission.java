package org.keycloak.authorization.authorization;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import org.keycloak.representations.idm.authorization.Permission;

class RequestedPermission {

    private final Map<String, Set<String>> remainingScopes = new HashMap<>();
    private final Set<String> scopes;
    private boolean incomplete;

    RequestedPermission(Set<String> scopes) {
        this.scopes = new HashSet<>(scopes);
    }

    void addResource(String resourceId) {
        remainingScopes.putIfAbsent(resourceId, new HashSet<>(scopes));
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
