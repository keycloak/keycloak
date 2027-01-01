package org.keycloak.storage;

import java.util.Map;
import java.util.Set;

import org.keycloak.models.RealmModel;

/**
 * An optional capability of the local user storage to stop counting users when a limit is reached.
 * <p>
 * Counting all the users of a realm is expensive. When paging through multiple storages, it is enough to know if a
 * storage has more users than the ones to skip.
 * <p>
 * A negative {@code limit} means no limit.
 */
public interface LimitedUserCountProvider {

    /**
     * @return the number of users matching the {@code params}, or {@code limit} if there are more.
     * @see org.keycloak.storage.user.UserCountMethodsProvider#getUsersCount(RealmModel, Map)
     */
    int getLimitedUsersCount(RealmModel realm, Map<String, String> params, int limit);

    /**
     * @return the number of users that belong to the groups, or {@code limit} if there are more.
     * @see org.keycloak.storage.user.UserCountMethodsProvider#getUsersCount(RealmModel, Set)
     */
    int getLimitedUsersCount(RealmModel realm, Set<String> groupIds, int limit);
}
