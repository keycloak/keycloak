/*
 * Copyright 2016 Red Hat, Inc. and/or its affiliates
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

package org.keycloak.storage;

import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.Spliterator;
import java.util.Spliterators;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;

import org.keycloak.authorization.fgap.AdminPermissionsSchema;
import org.keycloak.authorization.fgap.evaluation.partial.PartialEvaluationContext;
import org.keycloak.authorization.fgap.evaluation.partial.PartialEvaluationStorageProvider;
import org.keycloak.common.Profile;
import org.keycloak.common.constants.ServiceAccountConstants;
import org.keycloak.common.util.reflections.Types;
import org.keycloak.component.ComponentFactory;
import org.keycloak.component.ComponentModel;
import org.keycloak.credential.CredentialAuthentication;
import org.keycloak.credential.CredentialInput;
import org.keycloak.credential.CredentialProvider;
import org.keycloak.credential.CredentialProviderFactory;
import org.keycloak.models.AbstractKeycloakTransaction;
import org.keycloak.models.ClientModel;
import org.keycloak.models.ClientScopeModel;
import org.keycloak.models.CredentialValidationOutput;
import org.keycloak.models.FederatedIdentityModel;
import org.keycloak.models.GroupModel;
import org.keycloak.models.IdentityProviderModel;
import org.keycloak.models.IssuedVerifiableCredentialModel;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.ModelException;
import org.keycloak.models.Permissions;
import org.keycloak.models.ProtocolMapperModel;
import org.keycloak.models.RealmModel;
import org.keycloak.models.RoleModel;
import org.keycloak.models.UserConsentModel;
import org.keycloak.models.UserCredentialManager;
import org.keycloak.models.UserManager;
import org.keycloak.models.UserModel;
import org.keycloak.models.UserProvider;
import org.keycloak.models.UserVerifiableCredentialModel;
import org.keycloak.models.cache.CachedUserModel;
import org.keycloak.models.cache.OnUserCache;
import org.keycloak.models.cache.UserCache;
import org.keycloak.models.utils.ComponentUtil;
import org.keycloak.models.utils.ReadOnlyUserModelDelegate;
import org.keycloak.models.utils.StorageUnavailableUserModelDelegate;
import org.keycloak.organization.OrganizationProvider;
import org.keycloak.storage.client.ClientStorageProvider;
import org.keycloak.storage.datastore.DefaultDatastoreProvider;
import org.keycloak.storage.federated.UserFederatedStorageProvider;
import org.keycloak.storage.user.ImportedUserValidation;
import org.keycloak.storage.user.UserBulkUpdateProvider;
import org.keycloak.storage.user.UserCountMethodsProvider;
import org.keycloak.storage.user.UserLookupProvider;
import org.keycloak.storage.user.UserQueryMethodsProvider;
import org.keycloak.storage.user.UserQueryProvider;
import org.keycloak.storage.user.UserRegistrationProvider;
import org.keycloak.tracing.TracingProvider;
import org.keycloak.userprofile.AttributeMetadata;
import org.keycloak.userprofile.UserProfileDecorator;
import org.keycloak.userprofile.UserProfileMetadata;
import org.keycloak.utils.StreamsUtil;
import org.keycloak.utils.StringUtil;

import io.opentelemetry.api.trace.StatusCode;
import org.jboss.logging.Logger;

import static org.keycloak.authorization.fgap.AdminPermissionsSchema.runWithoutAuthorization;
import static org.keycloak.models.utils.KeycloakModelUtils.runJobInTransaction;
import static org.keycloak.utils.StreamsUtil.distinctByKey;
import static org.keycloak.utils.StreamsUtil.paginatedStream;

/**
 * @author <a href="mailto:bill@burkecentral.com">Bill Burke</a>
 * @version $Revision: 1 $
 */
public class UserStorageManager extends AbstractStorageManager<UserStorageProvider, UserStorageProviderModel>
        implements UserProvider, OnUserCache, OnCreateComponent, OnUpdateComponent, UserProfileDecorator {

    private static final Logger logger = Logger.getLogger(UserStorageManager.class);


    public UserStorageManager(KeycloakSession session) {
        super(session, UserStorageProviderFactory.class, UserStorageProvider.class,
                UserStorageProviderModel::new, "user");
    }

    protected UserProvider localStorage() {
        return ((DefaultDatastoreProvider) session.getProvider(DatastoreProvider.class)).userLocalStorage();
    }

    private UserFederatedStorageProvider getFederatedStorage() {
        return UserStorageUtil.userFederatedStorage(session);
    }

    /**
     * Allows a UserStorageProvider to proxy and/or synchronize an imported user.
     */
    protected UserModel validateUser(RealmModel realm, UserModel user) {
        if (user == null) {
            return null;
        }

        if (user.isFederated()) {
            user = validateFederatedUser(realm, user);
        }

        if (isReadOnlyOrganizationMember(user)) {
            if (user instanceof CachedUserModel cachedUserModel) {
                cachedUserModel.invalidate();
            }
            return new ReadOnlyUserModelDelegate(user, false);
        }

        return user;
    }

    private UserModel validateFederatedUser(RealmModel realm, UserModel user) {
        if (!user.isFederated()) {
            return user;
        }

        UserStorageProviderModel model = getUserStorageProviderModel(realm, user);

        if (model == null) {
            return null;
        }

        if (!model.isEnabled()) {
            if (user instanceof CachedUserModel cachedUserModel) {
                cachedUserModel.invalidate();
            }
            return new ReadOnlyUserModelDelegate(user, false);
        }

        if (user instanceof CachedUserModel) {
            // if the user is cached do not validate import for the cached configured time
            return user;
        }

        ImportedUserValidation validator = getStorageProviderInstance(model, ImportedUserValidation.class, true);

        if (validator == null) {
            return user;
        }

        try {
            UserModel validated = validator.validate(realm, user);

            if (validated == null) {
                return deleteFederatedUser(realm, user);
            }

            return validated;
        } catch (Exception e) {
            logger.warnf(e, "User storage provider %s failed during federated user validation", model.getName());
            return new StorageUnavailableUserModelDelegate(user, ignore -> new ReadOnlyException("The user is read-only. The user storage provider '" + model.getName() + "' is currently unavailable. Check the server logs for more details."));
        }
    }

    private ReadOnlyUserModelDelegate deleteFederatedUser(RealmModel realm, UserModel user) {
        if (!user.isFederated()) {
            return null;
        }

        UserStorageProviderModel model = getUserStorageProviderModel(realm, user);

        if (model == null) {
            return null;
        }

        deleteInvalidUserCache(realm, user);

        if (model.isRemoveInvalidUsersEnabled()) {
            deleteInvalidUser(realm, user);
            return null;
        }

        return new ReadOnlyUserModelDelegate(user, false);
    }

    private UserStorageProviderModel getUserStorageProviderModel(RealmModel realm, UserModel user) {
        if (user.isFederated()) {
            UserStorageProviderModel model = getStorageProviderModel(realm, user.getFederationLink());

            if (model == null) {
                // remove linked user with unknown storage provider.
                logger.debugf("Removed user with federation link of unknown storage provider '%s'", user.getUsername());
                deleteInvalidUserCache(realm, user);
                deleteInvalidUser(realm, user);
            }

            return model;
        }

        return null;
    }

    private static <T> Stream<T> getCredentialProviders(KeycloakSession session, Class<T> type) {
        return session.getKeycloakSessionFactory().getProviderFactoriesStream(CredentialProvider.class)
                .filter(f -> Types.supports(type, f, CredentialProviderFactory.class))
                .map(f -> session.getProvider(CredentialProvider.class, f.getId()))
                .map(type::cast);
    }

    @Override
    public CredentialValidationOutput getUserByCredential(RealmModel realm, CredentialInput input) {
        Stream<CredentialAuthentication> credentialAuthenticationStream = getEnabledStorageProviders(realm, CredentialAuthentication.class);

        credentialAuthenticationStream = Stream.concat(credentialAuthenticationStream,
                getCredentialProviders(session, CredentialAuthentication.class));

        CredentialValidationOutput result = null;
        for (CredentialAuthentication credentialAuthentication : credentialAuthenticationStream
                .filter(credentialAuthentication -> credentialAuthentication.supportsCredentialAuthenticationFor(input.getType()))
                .toList()) {
            CredentialValidationOutput validationOutput = session.getProvider(TracingProvider.class).trace(credentialAuthentication.getClass(), "authenticate",
                    span -> {
                        CredentialValidationOutput output = credentialAuthentication.authenticate(realm, input);
                        if (span.isRecording()) {
                            if (output != null) {
                                CredentialValidationOutput.Status status = output.getAuthStatus();
                                span.setAttribute("kc.validationStatus", status.name());
                                if (status == CredentialValidationOutput.Status.FAILED) {
                                    span.setStatus(StatusCode.ERROR);
                                }
                            }
                        }
                        return output;
                    }
            );
            if (Objects.nonNull(validationOutput)) {
                CredentialValidationOutput.Status status = validationOutput.getAuthStatus();
                if (status == CredentialValidationOutput.Status.AUTHENTICATED || status == CredentialValidationOutput.Status.CONTINUE || status == CredentialValidationOutput.Status.FAILED) {
                    logger.tracef("Attempt to authenticate credential '%s' with provider '%s' finished with '%s'.", input.getType(), credentialAuthentication, status);
                    if (status == CredentialValidationOutput.Status.AUTHENTICATED) {
                        logger.tracef("Authenticated user is '%s'", validationOutput.getAuthenticatedUser().getUsername());
                    }
                    result = validationOutput;
                    break;
                }
            }
            logger.tracef("Did not authenticate user by provider '%s' with the credential type '%s'. Will try to fallback to other user storage providers", credentialAuthentication, input.getType());
        }
        return result;
    }

    protected void deleteInvalidUserCache(final RealmModel realm, final UserModel user) {
        UserCache userCache = UserStorageUtil.userCache(session);
        if (userCache != null) {
            userCache.evict(realm, user);
        }
    }

    protected void deleteInvalidUser(final RealmModel realm, final UserModel user) {
        String userId = user.getId();
        String userName = user.getUsername();
        // This needs to be running in separate transaction because removing the user may end up with throwing
        // PessimisticLockException which also rollbacks Jpa transaction, hence when it is running in current transaction
        // it will become not usable for all consequent jpa calls. It will end up with Transaction is in rolled back
        // state error
        runJobInTransaction(session.getKeycloakSessionFactory(), session -> {
            RealmModel realmModel = session.realms().getRealm(realm.getId());
            if (realmModel == null) return;
            session.getContext().setRealm(realm);
            UserModel deletedUser = UserStoragePrivateUtil.userLocalStorage(session).getUserById(realmModel, userId);
            if (deletedUser != null) {
                try {
                    new UserManager(session).removeUser(realmModel, deletedUser, UserStoragePrivateUtil.userLocalStorage(session));
                    logger.debugf("Removed invalid user '%s'", userName);
                } catch (ModelException ex) {
                    // Ignore exception, possible cause may be concurrent deleteInvalidUser calls which means
                    // ModelException exception may be ignored because users will be removed with next call or is
                    // already removed
                    logger.debugf(ex, "ModelException thrown during deleteInvalidUser with username '%s'", userName);
                }
            }
        });
    }

    protected Stream<UserModel> importValidation(RealmModel realm, Stream<UserModel> users) {
        return users.map(user -> validateUser(realm, user)).filter(Objects::nonNull);
    }

    @FunctionalInterface
    protected interface PaginatedQuery {
        Stream<UserModel> query(Object provider, Integer firstResult, Integer maxResults);
    }

    @FunctionalInterface
    protected interface CountQuery {
        int query(Object provider, Integer firstResult, Integer maxResult);
    }

    protected Stream<UserModel> query(PaginatedQuery pagedQuery, RealmModel realm, Integer firstResult, Integer maxResults) {
        return query(pagedQuery, ((provider, first, max) -> (int) pagedQuery.query(provider, first, max).count()), realm, firstResult, maxResults, true);
    }

    protected Stream<UserModel> query(PaginatedQuery pagedQuery, CountQuery countQuery, RealmModel realm, Integer firstResult, Integer maxResults, boolean requiresFederatedStorage) {
        if (maxResults != null && maxResults == 0) {
            return Stream.empty();
        }

        var storageProviders = getEnabledStorageProviders(realm, UserQueryMethodsProvider.class).toList();

        boolean partialEvaluationActive = AdminPermissionsSchema.SCHEMA.isPartialEvaluationActive(session, AdminPermissionsSchema.USERS);

        if (partialEvaluationActive) {
            FilteredQueries queries = createFilteredQueries(pagedQuery, countQuery, storageProviders);
            pagedQuery = queries.pagedQuery();
            countQuery = queries.countQuery();
        }

        if (firstResult == null || firstResult <= 0) {
            // we don't have a first result set, so we start from the beginning and go through all providers.
            var providers = Stream.concat(Stream.of(localStorage()), concatExternalWithFederated(storageProviders, 0, requiresFederatedStorage));
            return queryProviders(providers, pagedQuery, 0, maxResults, false);
        }

        if (storageProviders.isEmpty()) {
            if (requiresFederatedStorage) {
                // we need to count the database.
                return queryLocalAndFederatedStorage(pagedQuery, countQuery, firstResult, maxResults);
            }
            // fast path, stream from the database only without counting anything.
            return queryLocalStorage(pagedQuery, firstResult, maxResults);
        }

        var localStorage = localStorage();
        var count = countQueryWithGracefulDegradation(localStorage, countQuery, 0, firstResult + 1);

        if (count > firstResult) {
            // we need some users from the database
            var providers = Stream.concat(Stream.of(localStorage()), concatExternalWithFederated(storageProviders, 0, requiresFederatedStorage));
            return queryProviders(providers, pagedQuery, firstResult, maxResults, false);
        }

        if (count == firstResult) {
            // we have the exact users in the database
            // we don't need to count anything else, and we start from the first external storage provider.
            var providers = concatExternalWithFederated(storageProviders, 0, requiresFederatedStorage);
            return queryProviders(providers, pagedQuery, 0, maxResults, false);
        }

        // we need to count the external providers
        firstResult -= count;
        int lastProviderToCount = requiresFederatedStorage ?
                storageProviders.size():
                storageProviders.size() - 1;
        int startIdx = 0;

        for (; startIdx < lastProviderToCount; ++startIdx) {
            var provider = storageProviders.get(startIdx);
            if (!(provider instanceof UserCountMethodsProvider)
                    || (partialEvaluationActive && !(provider instanceof PartialEvaluationStorageProvider))) {
                assert firstResult > 0;
                Stream<?> providers = concatExternalWithFederated(storageProviders, startIdx, requiresFederatedStorage);
                return queryProviders(providers, pagedQuery, firstResult, maxResults, true);
            }
            count = countQueryWithGracefulDegradation(storageProviders.get(startIdx), countQuery, 0, firstResult + 1);
            if (count > firstResult) {
                // we start on this provider as we need some users from it.
                break;
            }
            if (count == firstResult) {
                // exact users required to offset, start querying the next provider.
                startIdx++;
                firstResult = 0;
                break;
            }
            firstResult -= count;
        }

        var providers = concatExternalWithFederated(storageProviders, startIdx, requiresFederatedStorage);
        return queryProviders(providers, pagedQuery, firstResult, maxResults, false);
    }

    private FilteredQueries createFilteredQueries(PaginatedQuery pagedQuery, CountQuery countQuery,
                                                  List<UserQueryMethodsProvider> federatedStorageProviders) {
        if (federatedStorageProviders.isEmpty()) {
            // Rely fully on partial evaluation when only local storage supports user queries.
            return new FilteredQueries(pagedQuery, countQuery);
        }

        PaginatedQuery filteredQuery = createFilteredStream(pagedQuery);
        CountQuery filteredCountQuery = createCountQuery(filteredQuery);

        return new FilteredQueries(filteredQuery, filteredCountQuery);
    }

    private record FilteredQueries(PaginatedQuery pagedQuery, CountQuery countQuery) {

    }

    private PaginatedQuery createFilteredStream(PaginatedQuery query) {
        Permissions permissions = session.getContext().getPermissions();

        return (provider, firstResult, maxResults) -> {
            Predicate<UserModel> filter;

            if (provider instanceof PartialEvaluationStorageProvider) {
                filter = user -> !user.isFederated()
                        || permissions.hasPermission(user, AdminPermissionsSchema.USERS_RESOURCE_TYPE, AdminPermissionsSchema.VIEW);
            } else {
                filter = user -> permissions.hasPermission(user, AdminPermissionsSchema.USERS_RESOURCE_TYPE, AdminPermissionsSchema.VIEW);
            }

            if (maxResults != null && maxResults == 0) {
                return Stream.empty();
            }

            if (maxResults == null || maxResults < 0) {
                Supplier<Stream<UserModel>> queryStream = () -> queryWithPermissionCheckCandidates(provider, query, 0, null);
                Stream<UserModel> users = provider instanceof PartialEvaluationStorageProvider
                        ? queryStream.get()
                        : withoutAuthorizationDuringIteration(runWithoutAuthorization(session, queryStream));
                return paginatedStream(users.filter(filter), firstResult, null);
            }

            Stream<UserModel> authorizedUsers = new FilteredUserQueryBatchIterator((offset, batchSize) -> {
                Supplier<List<UserModel>> fetchBatch = () -> {
                    try (Stream<UserModel> batch = queryWithPermissionCheckCandidates(provider, query, offset, batchSize)) {
                        return batch.toList();
                    }
                };
                return provider instanceof PartialEvaluationStorageProvider
                        ? fetchBatch.get()
                        : runWithoutAuthorization(session, fetchBatch);
            }, filter, firstResult, maxResults).stream();

            return paginatedStream(authorizedUsers, firstResult, maxResults);
        };
    }

    private Stream<UserModel> queryWithPermissionCheckCandidates(Object provider, PaginatedQuery query,
                                                                  Integer firstResult, Integer maxResults) {
        Supplier<Stream<UserModel>> queryStream = () -> queryWithGracefulDegradation(provider, query, firstResult, maxResults);
        return provider instanceof PartialEvaluationStorageProvider
                ? PartialEvaluationContext.runWithFederatedUsersPermissionCheck(session, queryStream)
                : queryStream.get();
    }

    private CountQuery createCountQuery(PaginatedQuery query) {
        return (provider, firstResult, maxResults) -> {
            try (Stream<UserModel> authorizedUsers = query.query(provider, firstResult, maxResults)) {
                return (int) authorizedUsers.count();
            }
        };
    }

    private Stream<UserModel> withoutAuthorizationDuringIteration(Stream<UserModel> users) {
        Iterator<UserModel> source = runWithoutAuthorization(session, users::iterator);
        Iterator<UserModel> iterator = new Iterator<>() {
            @Override
            public boolean hasNext() {
                return runWithoutAuthorization(session, source::hasNext);
            }

            @Override
            public UserModel next() {
                return runWithoutAuthorization(session, source::next);
            }
        };
        return StreamSupport.stream(Spliterators.spliteratorUnknownSize(iterator, Spliterator.ORDERED), false)
                .onClose(users::close);
    }

    private Stream<UserModel> queryLocalAndFederatedStorage(PaginatedQuery pagedQuery, CountQuery countQuery, int firstResult, Integer maxResults) {
        assert firstResult > 0;
        var localStorage = localStorage();
        // check how many users we can obtain from the local provider
        var count = countQueryWithGracefulDegradation(localStorage, countQuery, 0, firstResult + 1);

        if (count <= firstResult) {
            // local provider does not have enough user to skip the first users, querying the federated provider only.
            return queryProviders(Stream.of(getFederatedStorage()), pagedQuery, firstResult - count, maxResults, false);
        }

        return queryProviders(Stream.of(localStorage, getFederatedStorage()), pagedQuery, firstResult, maxResults, false);
    }

    private Stream<UserModel> queryLocalStorage(PaginatedQuery pagedQuery, int firstResult, Integer maxResults) {
        assert firstResult > 0;
        return queryWithGracefulDegradation(localStorage(), pagedQuery, firstResult, maxResults);
    }

    private static Stream<UserModel> queryProviders(Stream<?> providersStream, PaginatedQuery pagedQuery, int offset, Integer maxResults, boolean useStreamSkip) {
        var firstResults = useStreamSkip ? new AtomicInteger(0) : new AtomicInteger(offset);
        if (maxResults == null || maxResults < 0) {
            var users = providersStream
                    .flatMap(provider -> queryWithGracefulDegradation(provider, pagedQuery, firstResults.getAndSet(0), null));
            return useStreamSkip ? users.skip(offset) : users;
        }

        var currentMax = useStreamSkip ?
                new AtomicInteger(offset + maxResults) :
                new AtomicInteger(maxResults);

        // Query users with currentMax variable counting how many users we return
        var users = providersStream
                .filter(provider -> currentMax.get() != 0) // If we reach currentMax == 0, we can skip querying all following providers
                .flatMap(provider -> queryWithGracefulDegradation(provider, pagedQuery, firstResults.getAndSet(0), currentMax.get()))
                .peek(userModel -> currentMax.updateAndGet(i -> i > 0 ? i - 1 : i));
        return useStreamSkip ? users.skip(offset).limit(maxResults) : users.limit(maxResults);
    }

    private Stream<?> concatExternalWithFederated(List<?> externalStorage, int startIdx, boolean requiresFederatedStorage) {
        Stream<?> providers = externalStorage.subList(startIdx, externalStorage.size()).stream();
        return requiresFederatedStorage ?
                Stream.concat(providers, Stream.of(getFederatedStorage())) :
                providers;
    }

    /**
     * Executes a query against a user storage provider with graceful degradation.
     * If the provider throws an exception, logs the error and returns an empty stream
     * to allow other providers to continue functioning.
     *
     * Graceful degradation only applies to genuine external {@link UserStorageProvider}
     * components (e.g. LDAP). Local and federated storage share the realm's database, so a
     * failure there is not a "provider is unreachable" situation but a general outage, and
     * must propagate rather than silently look like "no results".
     */
    static Stream<UserModel> queryWithGracefulDegradation(Object provider, PaginatedQuery pagedQuery,
                                                          Integer firstResult, Integer maxResults) {
        if (!(provider instanceof UserStorageProvider)) {
            return pagedQuery.query(provider, firstResult, maxResults);
        }
        try {
            return pagedQuery.query(provider, firstResult, maxResults);
        } catch (Exception e) {
            // Log the failure but continue with other providers for graceful degradation
            logger.warnf(e, "User storage provider %s failed during query operation. " +
                         "Continuing with other providers for graceful degradation. " +
                         "This may indicate an issue with external user store connectivity (e.g., LDAP server down).",
                         provider.getClass().getSimpleName());
            return Stream.empty();
        }
    }

    /**
     * Executes a count query against a user storage provider with graceful degradation.
     * If the provider throws an exception, logs the error and returns 0
     * to allow other providers to continue functioning.
     *
     * See {@link #queryWithGracefulDegradation} for why local/federated storage is excluded.
     */
    int countQueryWithGracefulDegradation(Object provider, CountQuery countQuery,
                                                 Integer firstResult, Integer maxResults) {
        if (!(provider instanceof UserStorageProvider)) {
            return countQuery.query(provider, firstResult, maxResults);
        }
        try {
            return countQuery.query(provider, firstResult, maxResults);
        } catch (Exception e) {
            // Log the failure but continue with other providers for graceful degradation
            logger.warnf(e, "User storage provider %s failed during count operation. " +
                         "Continuing with other providers for graceful degradation. " +
                         "This may indicate an issue with external user store connectivity (e.g., LDAP server down).",
                         provider.getClass().getSimpleName());
            return 0;
        }
    }

    /**
     * Helper method to get total user count from local storage plus all federated storage providers
     * with graceful degradation.
     */
    private int getTotalUserCountWithGracefulDegradation(RealmModel realm,
                                                        java.util.function.Function<Object, Integer> countFunction,
                                                        PaginatedQuery query) {
        boolean partialEvaluationActive = AdminPermissionsSchema.SCHEMA.isPartialEvaluationActive(session, AdminPermissionsSchema.USERS);
        Object localStorage = localStorage();
        CountQuery filteredCountQuery = createCountQuery(createFilteredStream(query));
        int localCount = partialEvaluationActive && localStorage instanceof UserQueryMethodsProvider
                ? countQueryWithGracefulDegradation(localStorage, filteredCountQuery, null, null)
                : countFunction.apply(localStorage);

        // Count users from all enabled storage providers with graceful degradation
        Stream<Object> providers = getEnabledStorageProviders(realm, Object.class);

        int federatedCount = providers
            .mapToInt(provider -> {
                if (partialEvaluationActive && (!(provider instanceof PartialEvaluationStorageProvider)
                        || provider instanceof UserQueryMethodsProvider)) {
                    return countQueryWithGracefulDegradation(provider, filteredCountQuery, null, null);
                }
                return countQueryWithGracefulDegradation(provider,
                        (p, firstResult, maxResults) -> countFunction.apply(p), null, null);
            })
            .sum();

        return localCount + federatedCount;
    }

    private static Stream<UserModel> queryUsersInGroups(Supplier<Stream<UserModel>> query, Set<String> groupIds,
                                                        Integer firstResult, Integer maxResults) {
        if (groupIds == null || groupIds.isEmpty()) {
            return Stream.empty();
        }

        Stream<UserModel> usersInGroups = query.get()
                .filter(Objects::nonNull)
                .filter(user -> user.getGroupsStream().map(GroupModel::getId).anyMatch(groupIds::contains));
        return paginatedStream(usersInGroups, firstResult, maxResults);
    }

    // removeDuplicates method may cause concurrent issues, it should not be used on parallel streams
    private static Stream<UserModel> removeDuplicates(Stream<UserModel> withDuplicates) {
        return withDuplicates.filter(distinctByKey(UserModel::getId));
    }

    /** {@link UserRegistrationProvider} methods implementations start here */

    @Override
    public UserModel addUser(RealmModel realm, String username) {
        if (username.startsWith(ServiceAccountConstants.SERVICE_ACCOUNT_USER_PREFIX)) {
            // Don't use federation for service account user
            return localStorage().addUser(realm, username);
        }

        return getEnabledStorageProviders(realm, UserRegistrationProvider.class)
                .map(provider -> provider.addUser(realm, username))
                .filter(Objects::nonNull)
                .findFirst()
                .orElseGet(() -> localStorage().addUser(realm, username.toLowerCase()));
    }

    @Override
    public boolean removeUser(RealmModel realm, UserModel user) {
        // Published before any removal work, including the federated pre-removal
        // below. That call deletes the user's federated attributes, so a listener
        // running after it would observe a user that has already lost part of its
        // state -- which the "pre removed" contract does not lead anyone to expect.
        publishUserPreRemovedEvent(realm, user);

        if (getFederatedStorage() != null && user.getServiceAccountClientLink() == null) {
            getFederatedStorage().preRemove(realm, user);
        }

        StorageId storageId = new StorageId(user.getId());

        if (storageId.getProviderId() == null) {
            boolean linkRemoved = !user.isFederated() || Optional.ofNullable(
                    getStorageProviderInstance(realm, user.getFederationLink(), UserRegistrationProvider.class))
                    .map(provider -> provider.removeUser(realm, user))
                    .orElse(false);

            return localStorage().removeUser(realm, user) && linkRemoved;
        }

        UserRegistrationProvider registry = getStorageProviderInstance(realm, storageId.getProviderId(), UserRegistrationProvider.class);
        if (registry == null) {
            throw new ModelException("Could not resolve UserRegistrationProvider: " + storageId.getProviderId());
        }

        return registry.removeUser(realm, user);
    }

    /** {@link UserRegistrationProvider} methods implementations end here
        {@link UserLookupProvider} methods implementations start here */

    @Override
    public UserModel getUserById(RealmModel realm, String id) {
        StorageId storageId = new StorageId(id);
        if (storageId.getProviderId() == null) {
            UserModel user = localStorage().getUserById(realm, id);
            return validateUser(realm, user);
        }

        UserLookupProvider provider = getStorageProviderInstance(realm, storageId.getProviderId(), UserLookupProvider.class);
        if (provider == null) return null;

        return provider.getUserById(realm, id);
    }

    @Override
    public UserModel getUserByUsername(RealmModel realm, String username) {
        return getUserByAttribute(realm,
                provider -> provider.getUserByUsername(realm, username),
                u -> username.equalsIgnoreCase(u.getUsername()));
    }

    @Override
    public UserModel getUserByEmail(RealmModel realm, String email) {
        return getUserByAttribute(realm,
                provider -> provider.getUserByEmail(realm, email),
                u -> email.equalsIgnoreCase(u.getEmail()));
    }

    /** {@link UserLookupProvider} methods implementations end here
        {@link UserQueryProvider} methods implementation start here */

    @Override
    public Stream<UserModel> getGroupMembersStream(final RealmModel realm, final GroupModel group, Integer firstResult, Integer maxResults) {
        Stream<UserModel> results = query((provider, firstResultInQuery, maxResultsInQuery) -> {
                    if (provider instanceof UserQueryMethodsProvider) {
                        return ((UserQueryMethodsProvider) provider).getGroupMembersStream(realm, group, firstResultInQuery, maxResultsInQuery);

                    } else if (provider instanceof UserFederatedStorageProvider) {
                        return ((UserFederatedStorageProvider) provider).getMembershipStream(realm, group, firstResultInQuery, maxResultsInQuery).
                                map(id -> getUserById(realm, id));
                    }
                    return Stream.empty();
                },
                (provider, firstResultInQuery, maxResultsInQuery) -> {
                    if (provider instanceof UserCountMethodsProvider) {
                        return ((UserCountMethodsProvider) provider).getUsersCount(realm, Set.of(group.getId()));
                    }
                    return 0;
                },
                realm, firstResult, maxResults, true);

        return importValidation(realm, results);
    }

    @Override
    public Stream<UserModel> getGroupMembersStream(final RealmModel realm, final GroupModel group, final String search,
                                                   final Boolean exact, final Integer firstResult, final Integer maxResults) {
        Stream<UserModel> results = query((provider, firstResultInQuery, maxResultsInQuery) -> {
            if (provider instanceof UserQueryMethodsProvider) {
                return ((UserQueryMethodsProvider)provider).getGroupMembersStream(realm, group, search, exact, firstResultInQuery, maxResultsInQuery);

            } else if (provider instanceof UserFederatedStorageProvider) {
                // modify this if UserGroupMembershipFederatedStorage adds a getMembershipStream variant with search option.
                return StreamsUtil.paginatedStream(((UserFederatedStorageProvider)provider).getMembershipStream(realm, group, null, null)
                        .map(id -> getUserById(realm, id))
                        .filter(Objects::nonNull)
                        .filter(user -> {
                            if (StringUtil.isBlank(search)) return true;
                            if (Boolean.TRUE.equals(exact)) {
                                return search.equals(user.getUsername()) || search.equals(user.getEmail())
                                        || search.equals(user.getFirstName()) || search.equals(user.getLastName());
                            } else {
                                return Optional.ofNullable(user.getUsername()).orElse("").toLowerCase().contains(search.toLowerCase()) ||
                                        Optional.ofNullable(user.getEmail()).orElse("").toLowerCase().contains(search.toLowerCase()) ||
                                        Optional.ofNullable(user.getFirstName()).orElse("").toLowerCase().contains(search.toLowerCase()) ||
                                        Optional.ofNullable(user.getLastName()).orElse("").toLowerCase().contains(search.toLowerCase());
                            }
                        }), firstResultInQuery, maxResultsInQuery);
            }
            return Stream.empty();
        }, realm, firstResult, maxResults);

        return importValidation(realm, results);
    }

    @Override
    public Stream<UserModel> getRoleMembersStream(final RealmModel realm, final RoleModel role, Integer firstResult, Integer maxResults) {
        Stream<UserModel> results = query((provider, firstResultInQuery, maxResultsInQuery) -> {
            if (provider instanceof UserQueryMethodsProvider) {
                return ((UserQueryMethodsProvider)provider).getRoleMembersStream(realm, role, firstResultInQuery, maxResultsInQuery);
            }
            else if (provider instanceof UserFederatedStorageProvider) {
                return ((UserFederatedStorageProvider)provider).getRoleMembersStream(realm, role, firstResultInQuery, maxResultsInQuery).
                        map(id -> getUserById(realm, id));
            }
            return Stream.empty();
        }, realm, firstResult, maxResults);
        return importValidation(realm, results);
    }

    @Override
    public int getUsersCount(RealmModel realm, boolean includeServiceAccount) {
        int localStorageUsersCount = localStorage().getUsersCount(realm, includeServiceAccount);

        if (AdminPermissionsSchema.SCHEMA.isPartialEvaluationActive(session, AdminPermissionsSchema.USERS)) {
            return localStorageUsersCount;
        }

        int storageProvidersUsersCount = mapEnabledStorageProvidersWithTimeout(realm, UserCountMethodsProvider.class,
                userQueryProvider -> userQueryProvider.getUsersCount(realm))
                .reduce(0, Integer::sum);

        return localStorageUsersCount + storageProvidersUsersCount;
    }

    @Override
    public int getUsersCount(RealmModel realm) {
        return getUsersCount(realm, false);
    }

    @Override
    public int getUsersCount(RealmModel realm, Set<String> groupIds) {
        return getTotalUserCountWithGracefulDegradation(realm, provider -> {
            if (provider instanceof UserCountMethodsProvider p) {
                return p.getUsersCount(realm, groupIds);
            }
            return 0;
        }, (provider, firstResult, maxResults) -> provider instanceof UserQueryMethodsProvider queryProvider
                ? queryUsersInGroups(() -> queryProvider.searchForUserStream(realm, Collections.emptyMap()), groupIds,
                        firstResult, maxResults)
                : Stream.empty());
    }

    @Override
    public int getUsersCount(RealmModel realm, String search) {
        return getTotalUserCountWithGracefulDegradation(realm, provider -> {
            if (provider instanceof UserCountMethodsProvider p) {
                return p.getUsersCount(realm, search);
            }
            return 0;
        }, (provider, firstResult, maxResults) -> provider instanceof UserQueryMethodsProvider queryProvider
                ? queryProvider.searchForUserStream(realm, search, firstResult, maxResults)
                : Stream.empty());
    }

    @Override
    public int getUsersCount(RealmModel realm, String search, Set<String> groupIds) {
        return getTotalUserCountWithGracefulDegradation(realm, provider -> {
            if (provider instanceof UserCountMethodsProvider p) {
                return p.getUsersCount(realm, search, groupIds);
            }
            return 0;
        }, (provider, firstResult, maxResults) -> provider instanceof UserQueryMethodsProvider queryProvider
                ? queryUsersInGroups(() -> queryProvider.searchForUserStream(realm, search), groupIds,
                        firstResult, maxResults)
                : Stream.empty());
    }

    @Override
    public int getUsersCount(RealmModel realm, Map<String, String> params) {
        return getTotalUserCountWithGracefulDegradation(realm, provider -> {
            if (provider instanceof UserCountMethodsProvider p) {
                return p.getUsersCount(realm, params);
            }
            return 0;
        }, (provider, firstResult, maxResults) -> provider instanceof UserQueryMethodsProvider queryProvider
                ? queryProvider.searchForUserStream(realm, params, firstResult, maxResults)
                : Stream.empty());
    }

    @Override
    public int getUsersCount(RealmModel realm, Map<String, String> params, Set<String> groupIds) {
        return getTotalUserCountWithGracefulDegradation(realm, provider -> {
            if (provider instanceof UserCountMethodsProvider p) {
                return p.getUsersCount(realm, params, groupIds);
            }
            return 0;
        }, (provider, firstResult, maxResults) -> provider instanceof UserQueryMethodsProvider queryProvider
                ? queryUsersInGroups(() -> queryProvider.searchForUserStream(realm, params), groupIds,
                        firstResult, maxResults)
                : Stream.empty());
    }

    @Override
    public Stream<UserModel> searchForUserStream(RealmModel realm, Map<String, String> attributes, Integer firstResult, Integer maxResults) {
        Stream<UserModel> results = query((provider, firstResultInQuery, maxResultsInQuery) -> {
            if (provider instanceof UserQueryMethodsProvider p) {
                return p.searchForUserStream(realm, attributes, firstResultInQuery, maxResultsInQuery);
            }
            return Stream.empty();
        },
        (provider, firstResultInQuery, maxResultsInQuery) -> {
            if (provider instanceof UserCountMethodsProvider p) {
                return p.getUsersCount(realm, attributes);
            }
            return 0;
        }
                , realm, firstResult, maxResults, false);
        return importValidation(realm, results);
    }

    @Override
    public Stream<UserModel> searchForUserByUserAttributeStream(RealmModel realm, String attrName, String attrValue) {
        Stream<UserModel> results = query((provider, firstResultInQuery, maxResultsInQuery) -> {
            if (provider instanceof UserQueryMethodsProvider p) {
                return paginatedStream(p.searchForUserByUserAttributeStream(realm, attrName, attrValue), firstResultInQuery, maxResultsInQuery);
            } else if (provider instanceof UserFederatedStorageProvider p) {
                return  paginatedStream(p.getUsersByUserAttributeStream(realm, attrName, attrValue)
                        .map(id -> getUserById(realm, id))
                        .filter(Objects::nonNull), firstResultInQuery, maxResultsInQuery);

            }
            return Stream.empty();
        }, realm, null, null);

        // removeDuplicates method may cause concurrent issues, it should not be used on parallel streams
        results = removeDuplicates(results);

        return importValidation(realm, results);
    }

    /** {@link UserQueryProvider} methods implementation end here
        {@link UserBulkUpdateProvider} methods implementation start here */

    @Override
    public void grantToAllUsers(RealmModel realm, RoleModel role) {
        localStorage().grantToAllUsers(realm, role);
        consumeEnabledStorageProvidersWithTimeout(realm, UserBulkUpdateProvider.class,
                provider -> provider.grantToAllUsers(realm, role));
    }

    /** {@link UserBulkUpdateProvider} methods implementation end here
        {@link UserStorageProvider} methods implementations start here -> no StorageProviders involved */

    @Override
    public void preRemove(RealmModel realm) {
        localStorage().preRemove(realm);

        if (getFederatedStorage() != null) {
            getFederatedStorage().preRemove(realm);
        }

        consumeEnabledStorageProvidersWithTimeout(realm, UserStorageProvider.class,
                provider -> provider.preRemove(realm));

        realm.getComponentsStream(realm.getId(), UserStorageProvider.class.getName())
                .forEach(component -> notifyStorageProviderRemoved(realm, component));
    }

    @Override
    public void preRemove(RealmModel realm, GroupModel group) {
        localStorage().preRemove(realm, group);

        if (getFederatedStorage() != null) {
            getFederatedStorage().preRemove(realm, group);
        }

        consumeEnabledStorageProvidersWithTimeout(realm, UserStorageProvider.class,
                provider -> provider.preRemove(realm, group));
    }

    @Override
    public void preRemove(RealmModel realm, RoleModel role) {
        localStorage().preRemove(realm, role);

        if (getFederatedStorage() != null) {
            getFederatedStorage().preRemove(realm, role);
        }

        consumeEnabledStorageProvidersWithTimeout(realm, UserStorageProvider.class, provider -> provider.preRemove(realm, role));
    }

    /** {@link UserStorageProvider} methods implementation end here
     {@link UserProvider} methods implementations start here -> no StorageProviders involved */

    @Override
    public UserModel addUser(RealmModel realm, String id, String username, boolean addDefaultRoles, boolean addDefaultRequiredActions) {
        return localStorage().addUser(realm, id, username.toLowerCase(), addDefaultRoles, addDefaultRequiredActions);
    }

    @Override
    public void addFederatedIdentity(RealmModel realm, UserModel user, FederatedIdentityModel socialLink) {
        if (StorageId.isLocalStorage(user.getId())) {
            localStorage().addFederatedIdentity(realm, user, socialLink);
        } else {
            getFederatedStorage().addFederatedIdentity(realm, user.getId(), socialLink);
        }

        session.getKeycloakSessionFactory().publish(new FederatedIdentityModel.FederatedIdentityCreatedEvent() {
            @Override
            public KeycloakSession getKeycloakSession() {
                return session;
            }

            @Override
            public RealmModel getRealm() {
                return realm;
            }

            @Override
            public UserModel getUser() {
                return user;
            }

            @Override
            public FederatedIdentityModel getFederatedIdentity() {
                return socialLink;
            }
        });
    }

    @Override
    public void updateFederatedIdentity(RealmModel realm, UserModel federatedUser, FederatedIdentityModel federatedIdentityModel) {
        if (StorageId.isLocalStorage(federatedUser.getId())) {
            localStorage().updateFederatedIdentity(realm, federatedUser, federatedIdentityModel);
        } else {
            getFederatedStorage().updateFederatedIdentity(realm, federatedUser.getId(), federatedIdentityModel);
        }
    }

    @Override
    public boolean removeFederatedIdentity(RealmModel realm, UserModel user, String socialProvider) {
        FederatedIdentityModel federatedIdentityModel;
        if (StorageId.isLocalStorage(user.getId())) {
            UserProvider localStorage = localStorage();
            federatedIdentityModel = localStorage.getFederatedIdentity(realm, user, socialProvider);
            localStorage.removeFederatedIdentity(realm, user, socialProvider);
        } else {
            UserFederatedStorageProvider federatedStorage = getFederatedStorage();
            federatedIdentityModel = federatedStorage.getFederatedIdentity(user.getId(), socialProvider, realm);
            federatedStorage.removeFederatedIdentity(realm, user.getId(), socialProvider);
        }

        if (federatedIdentityModel == null) {
           return false;
        }

        session.getKeycloakSessionFactory().publish(new FederatedIdentityModel.FederatedIdentityRemovedEvent() {
            @Override
            public KeycloakSession getKeycloakSession() {
                return session;
            }

            @Override
            public RealmModel getRealm() {
                return realm;
            }

            @Override
            public UserModel getUser() {
                return user;
            }

            @Override
            public FederatedIdentityModel getFederatedIdentity() {
                return federatedIdentityModel;
            }
        });

        return true;
    }

    @Override
    public void preRemove(RealmModel realm, IdentityProviderModel provider) {
        localStorage().preRemove(realm, provider);
        getFederatedStorage().preRemove(realm, provider);
    }


    @Override
    public void addConsent(RealmModel realm, String userId, UserConsentModel consent) {
        if (StorageId.isLocalStorage(userId)) {
            localStorage().addConsent(realm, userId, consent);
        } else {
            getFederatedStorage().addConsent(realm, userId, consent);
        }

    }

    @Override
    public UserConsentModel getConsentByClient(RealmModel realm, String userId, String clientInternalId) {
        if (StorageId.isLocalStorage(userId)) {
            return localStorage().getConsentByClient(realm, userId, clientInternalId);
        } else {
            return getFederatedStorage().getConsentByClient(realm, userId, clientInternalId);
        }
    }

    @Override
    public Stream<UserConsentModel> getConsentsStream(RealmModel realm, String userId) {
        if (StorageId.isLocalStorage(userId)) {
            return localStorage().getConsentsStream(realm, userId);
        } else {
            return getFederatedStorage().getConsentsStream(realm, userId);
        }
    }

    @Override
    public void updateConsent(RealmModel realm, String userId, UserConsentModel consent) {
        if (StorageId.isLocalStorage(userId)) {
            localStorage().updateConsent(realm, userId, consent);
        } else {
            getFederatedStorage().updateConsent(realm, userId, consent);
        }

    }

    @Override
    public boolean revokeConsentForClient(RealmModel realm, String userId, String clientInternalId) {
        if (StorageId.isLocalStorage(userId)) {
            return localStorage().revokeConsentForClient(realm, userId, clientInternalId);
        } else {
            return getFederatedStorage().revokeConsentForClient(realm, userId, clientInternalId);
        }
    }

    @Override
    public UserVerifiableCredentialModel addVerifiableCredential(String userId, UserVerifiableCredentialModel credentialModel) {
        if (StorageId.isLocalStorage(userId)) {
            return localStorage().addVerifiableCredential(userId, credentialModel);
        } else {
            return getFederatedStorage().addVerifiableCredential(userId, credentialModel);
        }
    }

    @Override
    public UserVerifiableCredentialModel updateVerifiableCredential(String userId, String clientScopeId) {
        if (StorageId.isLocalStorage(userId)) {
            return localStorage().updateVerifiableCredential(userId, clientScopeId);
        } else {
            return getFederatedStorage().updateVerifiableCredential(userId, clientScopeId);
        }
    }

    @Override
    public boolean removeVerifiableCredential(String userId, String clientScopeId) {
        if (StorageId.isLocalStorage(userId)) {
            return localStorage().removeVerifiableCredential(userId, clientScopeId);
        } else {
            return getFederatedStorage().removeVerifiableCredential(userId, clientScopeId);
        }
    }

    @Override
    public Stream<UserVerifiableCredentialModel> getVerifiableCredentialsByUser(String userId) {
        if (StorageId.isLocalStorage(userId)) {
            return localStorage().getVerifiableCredentialsByUser(userId);
        } else {
            return getFederatedStorage().getVerifiableCredentialsByUser(userId);
        }
    }

    @Override
    public UserVerifiableCredentialModel getVerifiableCredentialById(String id) {
        UserVerifiableCredentialModel credentialModel = localStorage().getVerifiableCredentialById(id);
        if (credentialModel == null) {
            return getFederatedStorage().getVerifiableCredentialById(id);
        }
        return credentialModel;
    }

    @Override
    public UserVerifiableCredentialModel getVerifiableCredentialByClientScope(String userId, String clientScopeId) {
        if (StorageId.isLocalStorage(userId)) {
            return localStorage().getVerifiableCredentialByClientScope(userId, clientScopeId);
        } else {
            return getFederatedStorage().getVerifiableCredentialByClientScope(userId, clientScopeId);
        }
    }

    @Override
    public IssuedVerifiableCredentialModel addIssuedVerifiableCredential(IssuedVerifiableCredentialModel issuedVc) {
        if (StorageId.isLocalStorage(issuedVc.getUserId())) {
            return localStorage().addIssuedVerifiableCredential(issuedVc);
        } else {
            return getFederatedStorage().addIssuedVerifiableCredential(issuedVc);
        }
    }

    @Override
    public Stream<IssuedVerifiableCredentialModel> getIssuedVerifiableCredentialsStreamByUser(String userId) {
        if (StorageId.isLocalStorage(userId)) {
            return localStorage().getIssuedVerifiableCredentialsStreamByUser(userId);
        } else {
            return getFederatedStorage().getIssuedVerifiableCredentialsStreamByUser(userId);
        }
    }

    @Override
    public boolean removeIssuedVerifiableCredential(String credentialId) {
        if (localStorage().removeIssuedVerifiableCredential(credentialId)) {
            return true;
        }
        if (getFederatedStorage() != null) {
            return getFederatedStorage().removeIssuedVerifiableCredential(credentialId);
        }
        return false;
    }

    @Override
    public boolean removeIssuedVerifiableCredential(String userId, String credentialId) {
        if (StorageId.isLocalStorage(userId)) {
            return localStorage().removeIssuedVerifiableCredential(userId, credentialId);
        }
        return getFederatedStorage() != null && getFederatedStorage().removeIssuedVerifiableCredential(userId, credentialId);
    }

    @Override
    public void removeExpiredIssuedVerifiableCredentials() {
        localStorage().removeExpiredIssuedVerifiableCredentials();
        if (getFederatedStorage() != null) getFederatedStorage().removeExpiredIssuedVerifiableCredentials();
    }

    @Override
    public void setNotBeforeForUser(RealmModel realm, UserModel user, int notBefore) {
        if (StorageId.isLocalStorage(user.getId())) {
            localStorage().setNotBeforeForUser(realm, user, notBefore);
        } else {
            getFederatedStorage().setNotBeforeForUser(realm, user.getId(), notBefore);
        }
    }

    @Override
    public int getNotBeforeOfUser(RealmModel realm, UserModel user) {
        if (StorageId.isLocalStorage(user.getId())) {
            return localStorage().getNotBeforeOfUser(realm, user);
        } else {
            return getFederatedStorage().getNotBeforeOfUser(realm, user.getId());
        }
    }

    @Override
    public UserModel getUserByFederatedIdentity(RealmModel realm, FederatedIdentityModel socialLink) {
        UserModel user = localStorage().getUserByFederatedIdentity(realm, socialLink);
        if (user != null) {
            return validateUser(realm, user);
        }
        if (getFederatedStorage() == null) return null;
        String id = getFederatedStorage().getUserByFederatedIdentity(socialLink, realm);
        if (id != null) return getUserById(realm, id);
        return null;
    }

    @Override
    public UserModel getServiceAccount(ClientModel client) {
        return localStorage().getServiceAccount(client);
    }

    @Override
    public Stream<FederatedIdentityModel> getFederatedIdentitiesStream(RealmModel realm, UserModel user) {
        if (user == null) throw new IllegalStateException("Federated user no longer valid");
        Stream<FederatedIdentityModel> stream = StorageId.isLocalStorage(user.getId()) ?
                localStorage().getFederatedIdentitiesStream(realm, user) : Stream.empty();
        if (getFederatedStorage() != null)
            stream = Stream.concat(stream, getFederatedStorage().getFederatedIdentitiesStream(user.getId(), realm));
        return stream.distinct();
    }

    @Override
    public FederatedIdentityModel getFederatedIdentity(RealmModel realm, UserModel user, String socialProvider) {
        if (user == null) throw new IllegalStateException("Federated user no longer valid");
        if (StorageId.isLocalStorage(user.getId())) {
            FederatedIdentityModel model = localStorage().getFederatedIdentity(realm, user, socialProvider);
            if (model != null) return model;
        }
        if (getFederatedStorage() != null) return getFederatedStorage().getFederatedIdentity(user.getId(), socialProvider, realm);
        else return null;
    }

    @Override
    public void preRemove(RealmModel realm, ClientModel client) {
        localStorage().preRemove(realm, client);
        if (getFederatedStorage() != null) getFederatedStorage().preRemove(realm, client);

    }

    @Override
    public void preRemove(ProtocolMapperModel protocolMapper) {
        localStorage().preRemove(protocolMapper);
        if (getFederatedStorage() != null) getFederatedStorage().preRemove(protocolMapper);
    }

    @Override
    public void preRemove(ClientScopeModel clientScope) {
        localStorage().preRemove(clientScope);
        if (getFederatedStorage() != null) getFederatedStorage().preRemove(clientScope);
    }

    @Override
    public void preRemove(RealmModel realm, ComponentModel component) {
        if (component.getProviderType().equals(ClientStorageProvider.class.getName())) {
            localStorage().preRemove(realm, component);
            if (getFederatedStorage() != null) getFederatedStorage().preRemove(realm, component);
            return;
        }
        if (!component.getProviderType().equals(UserStorageProvider.class.getName())) return;
        localStorage().preRemove(realm, component);
        if (getFederatedStorage() != null) getFederatedStorage().preRemove(realm, component);

        notifyStorageProviderRemoved(realm, component);
    }

    private void notifyStorageProviderRemoved(RealmModel realm, ComponentModel component) {
        // enlistAfterCompletion(..) as we need to ensure that the realm is updated with the final settings
        session.getTransactionManager().enlistAfterCompletion(new AbstractKeycloakTransaction() {
            @Override
            protected void commitImpl() {
                StoreSyncEvent.fire(session, realm, component, true);
            }

            @Override
            protected void rollbackImpl() {
                // NOOP
            }
        });
    }

    @Override
    public void removeImportedUsers(RealmModel realm, String storageProviderId) {
        localStorage().removeImportedUsers(realm, storageProviderId);
    }

    @Override
    public void unlinkUsers(RealmModel realm, String storageProviderId) {
        localStorage().unlinkUsers(realm, storageProviderId);
    }

    /** {@link UserProvider} methods implementations end here */

    @Override
    public void close() {
    }

    @Override
    public void onCreate(KeycloakSession session, RealmModel realm, ComponentModel model) {
        ComponentFactory<?, ?> factory = ComponentUtil.getComponentFactory(session, model);
        if (!(factory instanceof UserStorageProviderFactory)) return;

        // enlistAfterCompletion(..) as we need to ensure that the realm is available in the system
        session.getTransactionManager().enlistAfterCompletion(new AbstractKeycloakTransaction() {
            @Override
            protected void commitImpl() {
                StoreSyncEvent.fire(session, realm, model, false);
            }

            @Override
            protected void rollbackImpl() {
                // NOOP
            }
        });
    }

    @Override
    public void onUpdate(KeycloakSession session, RealmModel realm, ComponentModel oldModel, ComponentModel newModel) {
        ComponentFactory<?, ?> factory = ComponentUtil.getComponentFactory(session, newModel);

        if (!(factory instanceof UserStorageProviderFactory)) {
            return;
        }

        UserStorageProviderModel previous = new UserStorageProviderModel(oldModel);
        UserStorageProviderModel actual= new UserStorageProviderModel(newModel);

        if (isSyncSettingsUpdated(previous, actual)) {
            // enlistAfterCompletion(..) as we need to ensure that the realm is updated with the final settings
            session.getTransactionManager().enlistAfterCompletion(new AbstractKeycloakTransaction() {
                @Override
                protected void commitImpl() {
                    StoreSyncEvent.fire(session, realm, actual, false);
                }

                @Override
                protected void rollbackImpl() {
                    // NOOP
                }
            });
        }
    }

    @Override
    public void onCache(RealmModel realm, CachedUserModel user, UserModel delegate) {
        if (StorageId.isLocalStorage(user.getId())) {
            if (UserStoragePrivateUtil.userLocalStorage(session) instanceof OnUserCache) {
                ((OnUserCache)UserStoragePrivateUtil.userLocalStorage(session)).onCache(realm, user, delegate);
            }
        } else {
            OnUserCache provider = getStorageProviderInstance(realm, StorageId.providerId(user.getId()), OnUserCache.class);
            if (provider != null ) {
                provider.onCache(realm, user, delegate);
            }
        }
    }

    @Override
    public List<AttributeMetadata> decorateUserProfile(String providerId, UserProfileMetadata metadata) {
        RealmModel realm = session.getContext().getRealm();
        UserStorageProviderModel providerModel = getStorageProviderModel(realm, providerId);

        if (providerModel != null) {
            UserProfileDecorator decorator = getStorageProviderInstance(providerModel, UserProfileDecorator.class);

            if (decorator != null) {
                return decorator.decorateUserProfile(providerId, metadata);
            }
        }

        return Collections.emptyList();
    }

    @Override
    public UserCredentialManager getUserCredentialManager(UserModel user) {
        return new org.keycloak.credential.UserCredentialManager(session, session.getContext().getRealm(), user);
    }

    private boolean isReadOnlyOrganizationMember(UserModel delegate) {
        if (delegate == null) {
            return false;
        }

        if (!Profile.isFeatureEnabled(Profile.Feature.ORGANIZATION)) {
            return false;
        }

        OrganizationProvider organizationProvider = session.getProvider(OrganizationProvider.class);

        if (!organizationProvider.hasOrganizations()) {
            return false;
        }

        // disable FGAP filtering for this system-level check to avoid infinite recursion:
        // getByMember -> applyAuthorizationFilters -> getPredicates -> getUser -> getUserById -> validateUser -> isReadOnlyOrganizationMember -> ...
        return runWithoutAuthorization(session, () ->
                organizationProvider.getByMember(delegate)
                        .anyMatch((org) -> (organizationProvider.isEnabled() && org.isManaged(delegate) && !org.isEnabled()) ||
                                (!organizationProvider.isEnabled() && org.isManaged(delegate))));
    }

    private void publishUserPreRemovedEvent(RealmModel realm, UserModel user) {
        session.getKeycloakSessionFactory().publish(new UserModel.UserPreRemovedEvent() {
            @Override
            public RealmModel getRealm() {
                return realm;
            }

            @Override
            public UserModel getUser() {
                return user;
            }

            @Override
            public KeycloakSession getKeycloakSession() {
                return session;
            }
        });
    }

    private UserModel getUserByAttribute(RealmModel realm, Function<UserLookupProvider, UserModel> loader, Predicate<UserModel> attributeValidator) {
        // first try the local storage
        UserModel user = loader.apply(localStorage());

        if (user != null) {
            // run global user validations
            UserModel validated = validateUser(realm, user);

            // make sure the attribute is valid
            if (validated != null && attributeValidator.test(validated)) {
                return validated;
            }

            // user or attribute not valid, invalidate cache
            deleteInvalidUserCache(realm, user);
        }

        // try to resolve the user from the external storage
        return tryResolveFederatedUser(realm, loader);
    }

    private UserModel tryResolveFederatedUser(RealmModel realm, Function<UserLookupProvider, UserModel> loader) {
        return mapEnabledStorageProvidersWithTimeout(realm, UserLookupProvider.class, provider -> {
            try {
                return loader.apply(provider);
            } catch (StorageUnavailableException e) {
                logger.warnf(e, "User storage provider %s is unavailable. " +
                             "Continuing with other providers for graceful degradation.",
                             provider.getClass().getSimpleName());
                return null;
            }
        })
        .findFirst()
        .orElse(null);
    }

    private boolean isSyncSettingsUpdated(UserStorageProviderModel previous, UserStorageProviderModel actual) {
        return previous.getChangedSyncPeriod() != actual.getChangedSyncPeriod()
                || previous.getFullSyncPeriod() != actual.getFullSyncPeriod()
                || previous.isImportEnabled() != actual.isImportEnabled()
                || previous.isEnabled() != actual.isEnabled();
    }
}
