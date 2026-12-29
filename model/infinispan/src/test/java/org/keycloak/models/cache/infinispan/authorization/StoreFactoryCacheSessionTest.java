package org.keycloak.models.cache.infinispan.authorization;

import org.junit.Test;

import static org.keycloak.models.cache.infinispan.authorization.StoreFactoryCacheSession.getPermissionTicketByGranted;
import static org.keycloak.models.cache.infinispan.authorization.StoreFactoryCacheSession.getPermissionTicketByResourceNameAndGranted;
import static org.keycloak.models.cache.infinispan.authorization.StoreFactoryCacheSession.getPolicyByResource;
import static org.keycloak.models.cache.infinispan.authorization.StoreFactoryCacheSession.getPolicyByResourceType;
import static org.keycloak.models.cache.infinispan.authorization.StoreFactoryCacheSession.getResourceByTypeCacheKey;
import static org.keycloak.models.cache.infinispan.authorization.StoreFactoryCacheSession.getResourceByTypeInstanceCacheKey;

import static org.hamcrest.CoreMatchers.not;
import static org.hamcrest.MatcherAssert.assertThat;

public class StoreFactoryCacheSessionTest {

    @Test
    public void typeAndInstanceQueriesUseDistinctKeys() {
        assertThat(getResourceByTypeCacheKey("instance.document", "server"),
                not(getResourceByTypeInstanceCacheKey("document", "server")));
    }

    @Test
    public void typeAndOwnerFilteredQueriesUseDistinctKeys() {
        assertThat(getResourceByTypeCacheKey("document.owner.alice", "server"),
                not(getResourceByTypeCacheKey("document", "alice", "server")));
    }

    @Test
    public void resourceTypeAndOwnerRemainDistinct() {
        assertThat(getResourceByTypeCacheKey("document.owner.a", "b", "server"),
                not(getResourceByTypeCacheKey("document", "a.owner.b", "server")));
    }

    @Test
    public void anyOwnerIsDistinctFromLiteralNullAndEmptyOwners() {
        String anyOwner = getResourceByTypeCacheKey("document", null, "server");
        assertThat(anyOwner, not(getResourceByTypeCacheKey("document", "null", "server")));
        assertThat(anyOwner, not(getResourceByTypeCacheKey("document", "", "server")));
    }

    @Test
    public void policyQueriesDistinguishResourceIdsFromTypes() {
        assertThat(getPolicyByResource("type.document", "server"),
                not(getPolicyByResourceType("document", "server")));
    }

    @Test
    public void grantedTicketQueriesDistinguishResourceNamesFromUserIds() {
        assertThat(getPermissionTicketByGranted("document.alice", "server"),
                not(getPermissionTicketByResourceNameAndGranted("document", "alice", "server")));
    }
}
