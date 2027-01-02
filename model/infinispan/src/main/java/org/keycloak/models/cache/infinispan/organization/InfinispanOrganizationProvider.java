/*
 * Copyright 2024 Red Hat, Inc. and/or its affiliates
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
package org.keycloak.models.cache.infinispan.organization;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Stream;

import org.keycloak.authorization.fgap.AdminPermissionsSchema;
import org.keycloak.models.GroupModel;
import org.keycloak.models.IdentityProviderModel;
import org.keycloak.models.IdentityProviderStorageProvider.FetchMode;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.OrganizationIdentityProviderLinkModel;
import org.keycloak.models.OrganizationModel;
import org.keycloak.models.RealmModel;
import org.keycloak.models.UserModel;
import org.keycloak.models.cache.CacheRealmProvider;
import org.keycloak.models.cache.UserCache;
import org.keycloak.models.cache.infinispan.CachedCount;
import org.keycloak.models.cache.infinispan.CachedExists;
import org.keycloak.models.cache.infinispan.RealmCacheSession;
import org.keycloak.models.cache.infinispan.UserCacheSession;
import org.keycloak.organization.InvitationManager;
import org.keycloak.organization.OrganizationProvider;
import org.keycloak.representations.idm.MembershipType;

import static org.keycloak.models.cache.infinispan.idp.InfinispanIdentityProviderStorageProvider.cacheKeyForLogin;
import static org.keycloak.models.cache.infinispan.idp.InfinispanIdentityProviderStorageProvider.cacheKeyIdpAlias;
import static org.keycloak.models.cache.infinispan.idp.InfinispanIdentityProviderStorageProvider.cacheKeyOrgId;

public class InfinispanOrganizationProvider implements OrganizationProvider {

    private static final String ORG_COUNT_KEY_SUFFIX = ".org.count";
    private static final String ORG_EXISTS_KEY_SUFFIX = ".org.exists";
    private static final String ORG_DISABLED_EXISTS_KEY_SUFFIX = ".org.disabled.exists";
    private static final String ORG_MEMBERS_COUNT_KEY_SUFFIX = ".members.count";

    private final KeycloakSession session;
    private final UserCacheSession userCache;
    private final InfinispanInvitationManager invitationManager;
    private OrganizationProvider orgDelegate;
    private final RealmCacheSession realmCache;
    private final Map<String, OrganizationAdapter> managedOrganizations = new HashMap<>();

    public InfinispanOrganizationProvider(KeycloakSession session) {
        this.session = session;
        this.realmCache = (RealmCacheSession) session.getProvider(CacheRealmProvider.class);
        this.userCache = (UserCacheSession) session.getProvider(UserCache.class);
        this.invitationManager = new InfinispanInvitationManager(getDelegate().getInvitationManager());
    }

    private static String cacheKeyOrgCount(RealmModel realm) {
        return realm.getId() + ORG_COUNT_KEY_SUFFIX;
    }

    private static String cacheKeyOrgExists(RealmModel realm) {
        return realm.getId() + ORG_EXISTS_KEY_SUFFIX;
    }

    public static String cacheKeyOrgDisabledExists(RealmModel realm) {
        return realm.getId() + ORG_DISABLED_EXISTS_KEY_SUFFIX;
    }

    public static String cacheKeyOrgMemberCount(RealmModel realm, OrganizationModel organization) {
        return realm.getId() + ".org." + organization.getId() + ORG_MEMBERS_COUNT_KEY_SUFFIX;
    }

    @Override
    public OrganizationModel create(String id, String name, String alias) {
        registerCountInvalidation();
        return getById(getDelegate().create(id, name, alias).getId());
    }

    OrganizationProvider getDelegate() {
        if (orgDelegate == null) {
            // use lazy initialization to avoid touching the entity manager
            orgDelegate = session.getProvider(OrganizationProvider.class, "jpa");
        }
        return orgDelegate;
    }

    @Override
    public boolean remove(OrganizationModel organization) {
        // capture IdPs before deletion so we can invalidate their cache entries
        java.util.List<IdentityProviderModel> idps = organization.getIdentityProviders().toList();
        registerOrganizationInvalidation(organization);
        registerCountInvalidation();
        boolean removed = getDelegate().remove(organization);
        if (removed) {
            idps.forEach(this::registerIdentityProviderInvalidation);
        }
        return removed;
    }

    @Override
    public OrganizationModel getById(String id) {
        if (realmCache == null) {
            return getDelegate().getById(id);
        }

        CachedOrganization cached = realmCache.getCache().get(id, CachedOrganization.class);
        String realmId = getRealm().getId();
        if (cached != null && !cached.getRealm().equals(realmId)) {
            cached = null;
        }

        if (cached == null) {
            Long loaded = realmCache.getCache().getCurrentRevision(id);
            OrganizationModel model = getDelegate().getById(id);
            if (model == null) return null;
            if (isRealmCacheKeyInvalid(id)) return model;
            Map<String, OrganizationIdentityProviderLinkModel> links = new HashMap<>();
            model.getIdentityProviders().forEach(idp -> {
                OrganizationIdentityProviderLinkModel link = getDelegate().getIdentityProviderLink(model, idp);
                if (link != null) links.put(link.getIdentityProviderId(), link);
            });
            cached = new CachedOrganization(loaded, getRealm(), model, links, d -> realmCache.registerInvalidation(cacheKeyByDomain(d)));
            realmCache.getCache().addRevisioned(cached, realmCache.getStartupRevision());
        } else if (isRealmCacheKeyInvalid(id)) {
            return getDelegate().getById(id);
        } else if (managedOrganizations.containsKey(id)) {
            return managedOrganizations.get(id);
        }
        OrganizationAdapter adapter = new OrganizationAdapter(session, cached, this::getDelegate, this);
        managedOrganizations.put(id, adapter);
        return adapter;
    }

    @Override
    public OrganizationModel getByAlias(String alias) {
        if (alias == null) {
            return null;
        }

        if (realmCache == null) {
            return getDelegate().getByAlias(alias);
        }

        String cacheKey = cacheKeyByAlias(alias);
        if (isRealmCacheKeyInvalid(cacheKey)) {
            return getDelegate().getByAlias(alias);
        }

        CachedOrganizationIds cached = realmCache.getCache().get(cacheKey, CachedOrganizationIds.class);

        if (cached == null) {
            Long loaded = realmCache.getCache().getCurrentRevision(cacheKey);
            OrganizationModel model = getDelegate().getByAlias(alias);
            if (model == null) {
                return null;
            }
            cached = new CachedOrganizationIds(loaded, cacheKey, getRealm(), Stream.of(model));
            realmCache.getCache().addRevisioned(cached, realmCache.getStartupRevision());
        }

        return cached.getOrgIds().stream().map(this::getById).filter(Objects::nonNull).findAny().orElse(null);
    }

    @Override
    public OrganizationModel getByDomainName(String domainName) {
        if (domainName == null) {
            return null;
        }

        if (realmCache == null) {
            return getDelegate().getByDomainName(domainName);
        }

        String cacheKey = cacheKeyByDomain(domainName);
        if (isRealmCacheKeyInvalid(cacheKey)) {
            return getDelegate().getByDomainName(domainName);
        }

        CachedOrganizationIds cached = realmCache.getCache().get(cacheKey, CachedOrganizationIds.class);

        if (cached == null) {
            Long loaded = realmCache.getCache().getCurrentRevision(cacheKey);
            OrganizationModel model = getDelegate().getByDomainName(domainName);
            if (model == null) {
                return null;
            }
            cached = new CachedOrganizationIds(loaded, cacheKey, getRealm(), Stream.ofNullable(model));
            realmCache.getCache().addRevisioned(cached, realmCache.getStartupRevision());
            model = getById(model.getId());
            if (model instanceof OrganizationAdapter ma) {
                ma.getCached().addDomainName(domainName);
            }
        }

        return cached.getOrgIds().stream().map(this::getById).filter(Objects::nonNull).findAny().orElse(null);
    }

    @Override
    public Stream<OrganizationModel> getAllStream(String search, Boolean exact, Integer first, Integer max) {
        // Return cache delegates to ensure cache invalidation during write operations
        return getCacheDelegates(getDelegate().getAllStream(search, exact, first, max));
    }

    @Override
    public Stream<OrganizationModel> getAllStream(Map<String, String> attributes, Integer first, Integer max) {
        // Return cache delegates to ensure cache invalidation during write operations
        return getCacheDelegates(getDelegate().getAllStream(attributes, first, max));
    }

    @Override
    public long count(String search, Boolean exact) {
        return getDelegate().count(search, exact);
    }

    @Override
    public long count(Map<String, String> attributes) {
        return getDelegate().count(attributes);
    }

    @Override
    public Stream<OrganizationModel> getByIdentityProvider(IdentityProviderModel identityProvider, String search, Boolean exact, Integer first, Integer max) {
        // Return cache delegates to ensure cache invalidation during write operations
        return getCacheDelegates(getDelegate().getByIdentityProvider(identityProvider, search, exact, first, max));
    }

    @Override
    public long countByIdentityProvider(IdentityProviderModel identityProvider, String search, Boolean exact) {
        return getDelegate().countByIdentityProvider(identityProvider, search, exact);
    }

    @Override
    public void removeAll() {
        //TODO: won't scale, requires a better mechanism for bulk deleting organizations within a realm
        //this way, all organizations in the realm will be invalidated ... or should it be invalidated whole realm instead?
        getAllStream().forEach(this::remove);
    }

    @Override
    public boolean addManagedMember(OrganizationModel organization, UserModel user) {
        registerMemberInvalidation(organization, user);
        return getDelegate().addManagedMember(organization, user);
    }

    @Override
    public boolean addMember(OrganizationModel organization, UserModel user) {
        registerMemberInvalidation(organization, user);
        return getDelegate().addMember(organization, user);
    }

    @Override
    public boolean removeMember(OrganizationModel organization, UserModel member) {
        registerMemberInvalidation(organization, member);
        return getDelegate().removeMember(organization, member);
    }

    @Override
    public boolean updateMembershipType(OrganizationModel organization, UserModel member, MembershipType membershipType) {
        registerMemberInvalidation(organization, member);
        return getDelegate().updateMembershipType(organization, member, membershipType);
    }

    @Override
    public Stream<UserModel> getMembersStream(OrganizationModel organization, String search, Boolean exact, Integer first, Integer max) {
        Map<String, String> filters = Optional.ofNullable(search)
                .map(value -> Map.of(UserModel.SEARCH, value))
                .orElse(Map.of());
        return getMembersStream(organization, filters, exact, first, max);
    }

    @Override
    public Stream<UserModel> getMembersStream(OrganizationModel organization, Map<String, String> filters, Boolean exact, Integer first, Integer max) {
        return getDelegate().getMembersStream(organization, filters, exact, first, max);
    }

    @Override
    public long getMembersCount(OrganizationModel organization) {
        if (realmCache == null) {
            return getDelegate().getMembersCount(organization);
        }

        String cacheKey = cacheKeyOrgMemberCount(getRealm(), organization);
        CachedCount cached = realmCache.getCache().get(cacheKey, CachedCount.class);

        // cached and not invalidated
        if (cached != null && !isRealmCacheKeyInvalid(cacheKey)) {
            return cached.getCount();
        }

        Long loaded = realmCache.getCache().getCurrentRevision(cacheKey);
        long membersCount = getDelegate().getMembersCount(organization);
        cached = new CachedCount(loaded, getRealm(), cacheKey, membersCount);
        realmCache.getCache().addRevisioned(cached, realmCache.getStartupRevision());

        return membersCount;
    }

    @Override
    public UserModel getMemberById(OrganizationModel organization, String id) {
        if (userCache == null) {
            return getDelegate().getMemberById(organization, id);
        }

        RealmModel realm = getRealm();
        UserModel user = session.users().getUserById(realm, id);

        if (user == null) {
            return null;
        }

        String cacheKey = cacheKeyMembership(realm, organization, user);

        if (isUserCacheKeyInvalid(cacheKey)) {
            return getDelegate().getMemberById(organization, user.getId());
        }

        CachedMembership cached = userCache.getCache().get(cacheKey, CachedMembership.class);

        if (cached == null) {
            boolean isManaged = getDelegate().isManagedMember(organization, user);
            Long loaded = userCache.getCache().getCurrentRevision(cacheKey);
            UserModel member = getDelegate().getMemberById(organization, user.getId());
            cached = new CachedMembership(loaded, cacheKey, realm, isManaged, member != null);
            userCache.getCache().addRevisioned(cached, userCache.getStartupRevision());
        }

        return cached.isMember() ? user : null;
    }

    @Override
    public Stream<OrganizationModel> getByMember(UserModel member) {
        if (AdminPermissionsSchema.SCHEMA.isAdminPermissionsEnabled(getRealm())) {
            return getCacheDelegates(getDelegate().getByMember(member));
        }

        if (userCache == null) {
            return getDelegate().getByMember(member);
        }

        String cacheKey = cacheKeyByMember(member);

        if (isUserCacheKeyInvalid(cacheKey)) {
            return getDelegate().getByMember(member);
        }

        CachedOrganizationIds cached = userCache.getCache().get(cacheKey, CachedOrganizationIds.class);

        if (cached == null) {
            Long loaded = userCache.getCache().getCurrentRevision(cacheKey);
            Stream<OrganizationModel> model = getDelegate().getByMember(member);
            cached = new CachedOrganizationIds(loaded, cacheKey, getRealm(), model);
            userCache.getCache().addRevisioned(cached, userCache.getStartupRevision());
        }

        return cached.getOrgIds().stream().map(this::getById).filter(Objects::nonNull);
    }

    @Override
    public boolean isManagedMember(OrganizationModel organization, UserModel user) {
        if (userCache == null) {
            return getDelegate().isManagedMember(organization, user);
        }

        if (user == null) {
            return false;
        }

        String cacheKey = cacheKeyMembership(getRealm(), organization, user);
        CachedMembership cached = userCache.getCache().get(cacheKey, CachedMembership.class);

        if (cached == null || isUserCacheKeyInvalid(cacheKey)) {
            // this will not cache the result as calling getMemberById() to have a full caching entry would lead to a recursion
            return getDelegate().isManagedMember(organization, user);
        }

        return cached.isManaged();

    }

    @Override
    public GroupModel createGroup(OrganizationModel organization, String id, String name, GroupModel toParent) {
        return getDelegate().createGroup(organization, id, name, toParent);
    }

    @Override
    public Stream<GroupModel> getTopLevelGroups(OrganizationModel organization, Integer firstResult, Integer maxResults) {
        // Don't cache top-level groups - delegate directly to DB
        // This follows the same pattern as search queries to avoid unbounded cache growth
        return getDelegate().getTopLevelGroups(organization, firstResult, maxResults);
    }

    @Override
    public Stream<GroupModel> searchGroupsByName(OrganizationModel organization, String search, Boolean exact, Integer firstResult, Integer maxResults) {
        // Don't cache search queries with pagination - delegate directly to DB
        // This follows the same pattern as RealmCacheSession.searchForGroupByNameStream
        return getDelegate().searchGroupsByName(organization, search, exact, firstResult, maxResults);
    }

    @Override
    public Stream<GroupModel> searchGroupsByAttributes(OrganizationModel organization, Map<String, String> attributes, Integer firstResult, Integer maxResults) {
        // Don't cache search queries with pagination - delegate directly to DB
        // This follows the same pattern as RealmCacheSession.searchGroupsByAttributes
        return getDelegate().searchGroupsByAttributes(organization, attributes, firstResult, maxResults);
    }

    @Override
    public Stream<GroupModel> getOrganizationGroupsByMember(OrganizationModel organization, UserModel member, String search, Integer first, Integer max) {
        // Don't cache paginated queries - delegate directly to DB
        // This follows the same pattern as searchGroupsByName to avoid caching partial results
        return getDelegate().getOrganizationGroupsByMember(organization, member, search, first, max);
    }

    @Override
    public Stream<GroupModel> getOrganizationGroupsByMember(OrganizationModel organization, UserModel member) {
        if (userCache == null) {
            return getDelegate().getOrganizationGroupsByMember(organization, member);
        }

        String cacheKey = cacheKeyOrgGroupsByMember(organization, member);

        if (isUserCacheKeyInvalid(cacheKey)) {
            return getDelegate().getOrganizationGroupsByMember(organization, member);
        }

        CachedOrgGroupIds cached = userCache.getCache().get(cacheKey, CachedOrgGroupIds.class);

        if (cached == null) {
            Long loaded = userCache.getCache().getCurrentRevision(cacheKey);
            Stream<GroupModel> groups = getDelegate().getOrganizationGroupsByMember(organization, member);
            cached = new CachedOrgGroupIds(loaded, cacheKey, getRealm(), groups);
            userCache.getCache().addRevisioned(cached, userCache.getStartupRevision());
        }

        RealmModel realm = getRealm();
        return cached.getGroupIds().stream()
                .map(realm::getGroupById)
                .filter(Objects::nonNull);
    }

    @Override
    public GroupModel getOrganizationGroup(OrganizationModel organization) {
        return getDelegate().getOrganizationGroup(organization);
    }

    @Override
    public boolean addIdentityProvider(OrganizationModel organization, IdentityProviderModel identityProvider,
                                       boolean autoMembership, MembershipType membershipType) {
        boolean added = getDelegate().addIdentityProvider(organization, identityProvider, autoMembership, membershipType);
        if (added) {
            registerOrganizationInvalidation(organization);
            registerIdentityProviderInvalidation(identityProvider);
        }
        return added;
    }

    @Override
    public OrganizationIdentityProviderLinkModel getIdentityProviderLink(OrganizationModel organization, IdentityProviderModel identityProvider) {
        if (realmCache == null) {
            return getDelegate().getIdentityProviderLink(organization, identityProvider);
        }
        OrganizationModel org = getById(organization.getId());
        if (org instanceof OrganizationAdapter adapter) {
            return adapter.getIdentityProviderLink(identityProvider);
        }
        return getDelegate().getIdentityProviderLink(organization, identityProvider);
    }

    @Override
    public void updateIdentityProviderLink(OrganizationModel organization, IdentityProviderModel identityProvider,
                                           boolean autoMembership, MembershipType membershipType) {
        getDelegate().updateIdentityProviderLink(organization, identityProvider, autoMembership, membershipType);
        registerOrganizationInvalidation(organization);
        registerIdentityProviderInvalidation(identityProvider);
    }

    @Override
    public Stream<IdentityProviderModel> getIdentityProviders(OrganizationModel organization) {
        if (realmCache == null) {
            return getDelegate().getIdentityProviders(organization);
        }
        OrganizationModel org = getById(organization.getId());
        return org != null ? org.getIdentityProviders() : Stream.empty();
    }

    @Override
    public boolean removeIdentityProvider(OrganizationModel organization, IdentityProviderModel identityProvider) {
        boolean removed = getDelegate().removeIdentityProvider(organization, identityProvider);
        if (removed) {
            registerOrganizationInvalidation(organization);
            registerIdentityProviderInvalidation(identityProvider);
        }
        return removed;
    }

    @Override
    public boolean isEnabled() {
        return getRealm().isOrganizationsEnabled();
    }

    @Override
    public long count() {
        if (realmCache == null) {
            return getDelegate().count();
        }

        String cacheKey = cacheKeyOrgCount(getRealm());
        CachedCount cached = realmCache.getCache().get(cacheKey, CachedCount.class);

        // cached and not invalidated
        if (cached != null && !isRealmCacheKeyInvalid(cacheKey)) {
            return cached.getCount();
        }

        Long loaded = realmCache.getCache().getCurrentRevision(cacheKey);
        long count = getDelegate().count();
        cached = new CachedCount(loaded, getRealm(), cacheKey, count);
        realmCache.getCache().addRevisioned(cached, realmCache.getStartupRevision());

        return count;
    }

    @Override
    public InvitationManager getInvitationManager() {
        return invitationManager;
    }

    @Override
    public void close() {
        if (orgDelegate != null) {
            getDelegate().close();
        }
    }

    void registerOrganizationInvalidation(OrganizationModel organization) {
        String id = organization.getId();

        if (realmCache != null) {
            realmCache.registerInvalidation(cacheKeyOrgId(getRealm(), id));
            // the organization may have been enabled or disabled
            realmCache.registerInvalidation(cacheKeyOrgDisabledExists(getRealm()));
            realmCache.registerInvalidation(id);
            CachedOrganization cachedOrg = realmCache.getCache().get(id, CachedOrganization.class);

            if (cachedOrg != null) {
                cachedOrg.getDomainNames().stream()
                        .map(this::cacheKeyByDomain)
                        .forEach(realmCache::registerInvalidation);
                registerAliasInvalidation(cachedOrg.getAlias());
            }

            // the model still holds the alias as it was before the update is applied, so this also covers a rename.
            // there is no negative caching, so the new alias can not have a stale entry
            registerAliasInvalidation(organization.getAlias());
        }

        OrganizationAdapter adapter = managedOrganizations.get(id);

        if (adapter != null) {
            adapter.invalidate();
        }
    }

    private void registerAliasInvalidation(String alias) {
        if (alias != null) {
            realmCache.registerInvalidation(cacheKeyByAlias(alias));
        }
    }

    private void registerIdentityProviderInvalidation(IdentityProviderModel idp) {
        if (realmCache != null) {
            realmCache.registerInvalidation(idp.getInternalId());
            realmCache.registerInvalidation(cacheKeyIdpAlias(getRealm(), idp.getAlias()));
            for (FetchMode mode : FetchMode.values()) {
                realmCache.registerInvalidation(cacheKeyForLogin(getRealm(), mode));
            }
        }
    }

    private void registerCountInvalidation() {
        if (realmCache != null) {
            realmCache.registerInvalidation(cacheKeyOrgCount(getRealm()));
            realmCache.registerInvalidation(cacheKeyOrgExists(getRealm()));
            realmCache.registerInvalidation(cacheKeyOrgDisabledExists(getRealm()));
        }
    }

    private RealmModel getRealm() {
        RealmModel realm = session.getContext().getRealm();
        if (realm == null) {
            throw new IllegalArgumentException("Session not bound to a realm");
        }
        return realm;
    }

    private Stream<OrganizationModel> getCacheDelegates(Stream<OrganizationModel> backendOrganizations) {
        return backendOrganizations.map(OrganizationModel::getId).map(this::getById).filter(Objects::nonNull);
    }

    public static String cacheKeyByDomain(RealmModel realm, String domainName) {
        if (domainName == null) {
            throw new IllegalArgumentException("domainName must not be null");
        }
        return realm.getId() + ".org.domain.name." + domainName.toLowerCase();
    }


    private String cacheKeyByDomain(String domainName) {
        return cacheKeyByDomain(getRealm(), domainName);
    }

    public static String cacheKeyByAlias(RealmModel realm, String alias) {
        if (alias == null) {
            throw new IllegalArgumentException("alias must not be null");
        }
        return realm.getId() + ".org.alias." + alias;
    }

    private String cacheKeyByAlias(String alias) {
        return cacheKeyByAlias(getRealm(), alias);
    }

    private String cacheKeyByMember(UserModel user) {
        return getRealm().getId() + ".org.member." + user.getId() + ".orgs";
    }

    private String cacheKeyMembership(RealmModel realm, OrganizationModel organization, UserModel user) {
        return realm.getId() + ".org." + organization.getId() + ".member." + user.getId() + ".membership";
    }

    private String cacheKeyOrgGroupsByMember(OrganizationModel organization, UserModel member) {
        return getRealm().getId() + ".org." + organization.getId() + ".member." + member.getId() + ".groups";
    }

    void registerMemberInvalidation(OrganizationModel organization, UserModel member) {
        if (userCache != null) {
            userCache.registerInvalidation(cacheKeyByMember(member));
            userCache.registerInvalidation(cacheKeyMembership(getRealm(), organization, member));
            registerOrgGroupsMembershipInvalidation(organization, member);
        }
        if (realmCache != null) {
            realmCache.registerInvalidation(cacheKeyOrgMemberCount(getRealm(), organization));
        }
    }

    void registerOrgGroupsMembershipInvalidation(OrganizationModel organization, UserModel member) {
        if (userCache != null) {
            userCache.registerInvalidation(cacheKeyOrgGroupsByMember(organization, member));
        }
    }

    private boolean isRealmCacheKeyInvalid(String cacheKey) {
        return realmCache.isInvalid(cacheKey);
    }

    private boolean isUserCacheKeyInvalid(String cacheKey) {
        return userCache.isInvalid(cacheKey);
    }

    @Override
    public boolean hasOrganizations() {
        if (realmCache == null) {
            return getDelegate().hasOrganizations();
        }

        String cacheKey = cacheKeyOrgExists(getRealm());
        CachedExists cached = realmCache.getCache().get(cacheKey, CachedExists.class);

        // cached and not invalidated
        if (cached != null && !isRealmCacheKeyInvalid(cacheKey)) {
            return cached.isExists();
        }

        Long loaded = realmCache.getCache().getCurrentRevision(cacheKey);
        boolean hasOrganizations = getDelegate().hasOrganizations();
        cached = new CachedExists(loaded, getRealm(), cacheKey, hasOrganizations);
        realmCache.getCache().addRevisioned(cached, realmCache.getStartupRevision());
        return hasOrganizations;
    }

    @Override
    public boolean hasDisabledOrganizations() {
        if (realmCache == null) {
            return getDelegate().hasDisabledOrganizations();
        }

        String cacheKey = cacheKeyOrgDisabledExists(getRealm());

        // an organization was created, updated or removed in this transaction. The result reflects uncommitted
        // changes and must not be visible to other transactions, so it is not cached
        if (isRealmCacheKeyInvalid(cacheKey)) {
            return getDelegate().hasDisabledOrganizations();
        }

        CachedExists cached = realmCache.getCache().get(cacheKey, CachedExists.class);

        if (cached != null) {
            return cached.isExists();
        }

        Long loaded = realmCache.getCache().getCurrentRevision(cacheKey);
        boolean hasDisabledOrganizations = getDelegate().hasDisabledOrganizations();
        cached = new CachedExists(loaded, getRealm(), cacheKey, hasDisabledOrganizations);
        realmCache.getCache().addRevisioned(cached, realmCache.getStartupRevision());
        return hasDisabledOrganizations;
    }
}
