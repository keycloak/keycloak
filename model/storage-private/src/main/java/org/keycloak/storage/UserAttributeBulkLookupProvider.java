package org.keycloak.storage;

import java.util.Collection;
import java.util.List;
import java.util.Map;

import org.keycloak.models.RealmModel;
import org.keycloak.models.UserModel;

/**
 * An optional capability of the local user storage to find the users of several values of an attribute at once.
 */
public interface UserAttributeBulkLookupProvider {

    /**
     * @return the users that have the attribute with one of the {@code values}, by the value in the storage. A value
     * that is missing in the result may still have users, so callers have to look it up on its own.
     */
    Map<String, List<UserModel>> findUsersByAttributeValues(RealmModel realm, String name, Collection<String> values);
}
