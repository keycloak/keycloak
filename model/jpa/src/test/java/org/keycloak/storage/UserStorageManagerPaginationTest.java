package org.keycloak.storage;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import org.keycloak.models.GroupModel;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.RealmModel;
import org.keycloak.models.UserModel;
import org.keycloak.models.UserProvider;
import org.keycloak.storage.federated.UserFederatedStorageProvider;
import org.keycloak.storage.user.UserCountMethodsProvider;
import org.keycloak.storage.user.UserQueryMethodsProvider;

import org.junit.Test;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;

/**
 * Tests how {@link UserStorageManager} pages through the local storage and the external user storages.
 */
public class UserStorageManagerPaginationTest {

    @Test
    public void searchCountsLocalUsersOnlyUpToTheFirstUserOfThePage() {
        InMemoryUsers local = new InMemoryUsers("local", 50);
        InMemoryUsers external = new InMemoryUsers("external", 10);
        UserStorageManager manager = managerFor(local, external.asExternalStorage(true));

        assertThat(usernames(manager.searchForUserStream(null, Map.of(), 20, 10)), is(local.usernames.subList(20, 30)));
        assertThat(local.fullCounts.get(), is(0));
        assertThat(local.limits, is(List.of(21)));
    }

    @Test
    public void groupMembersCountsLocalUsersOnlyUpToTheFirstUserOfThePage() {
        InMemoryUsers local = new InMemoryUsers("local", 50);
        InMemoryUsers external = new InMemoryUsers("external", 10);
        UserFederatedStorageProvider federatedStorage = stub(UserFederatedStorageProvider.class, unexpectedCall());
        UserStorageManager manager = managerFor(sessionWith(federatedStorage), local, external.asExternalStorage(true));
        GroupModel group = stub(GroupModel.class, (proxy, method, args) -> "group");

        assertThat(usernames(manager.getGroupMembersStream(null, group, 20, 10)), is(local.usernames.subList(20, 30)));
        assertThat(local.fullCounts.get(), is(0));
        assertThat(local.limits, is(List.of(21)));
    }

    @Test
    public void searchCountsAllLocalUsersWhenTheLocalStorageDoesNotSupportLimits() {
        InMemoryUsers local = new InMemoryUsers("local", 25);
        InMemoryUsers external = new InMemoryUsers("external", 10);
        UserStorageManager manager = managerFor(null, stub(UserProvider.class, local), external.asExternalStorage(true));

        assertThat(usernames(manager.searchForUserStream(null, Map.of(), 28, 10)), is(external.usernames.subList(3, 10)));
        assertThat(local.fullCounts.get(), is(1));
        assertThat(local.limits, is(List.of()));
    }

    @Test
    public void pagesMatchTheConcatenationOfAllStorages() {
        for (int localSize : new int[] { 0, 1, 3, 5 }) {
            for (int firstExternalSize : new int[] { 0, 1, 3 }) {
                for (int secondExternalSize : new int[] { 0, 2 }) {
                    for (boolean countable : new boolean[] { true, false }) {
                        for (boolean includeFederated : new boolean[] { true, false }) {
                            assertPagesMatchConcatenation(localSize, firstExternalSize, secondExternalSize, countable, includeFederated);
                        }
                    }
                }
            }
        }
    }

    private static void assertPagesMatchConcatenation(int localSize, int firstExternalSize, int secondExternalSize,
                                                      boolean countable, boolean includeFederated) {
        InMemoryUsers local = new InMemoryUsers("local", localSize);
        InMemoryUsers first = new InMemoryUsers("first", firstExternalSize);
        InMemoryUsers second = new InMemoryUsers("second", secondExternalSize);
        InMemoryUsers federated = new InMemoryUsers("federated", 2);

        List<String> all = new ArrayList<>(local.usernames);
        all.addAll(first.usernames);
        all.addAll(second.usernames);
        if (includeFederated) {
            all.addAll(federated.usernames);
        }

        UserFederatedStorageProvider federatedStorage = stub(UserFederatedStorageProvider.class, unexpectedCall());
        UserStorageManager manager = managerFor(sessionWith(federatedStorage), local, first.asExternalStorage(countable), second.asExternalStorage(true));
        UserStorageManager.PaginatedQuery query = (provider, firstResult, maxResults) -> provider == federatedStorage
                ? federated.query(firstResult, maxResults)
                : ((UserQueryMethodsProvider) provider).searchForUserStream(null, Map.of(), firstResult, maxResults);
        UserStorageManager.CountQuery count = (provider, firstResult, maxResults) -> {
            if (provider instanceof LimitedUserCountProvider p) {
                return p.getLimitedUsersCount(null, Map.of(), maxResults);
            }
            return provider instanceof UserCountMethodsProvider p ? p.getUsersCount(null, Map.of()) : 0;
        };

        for (Integer firstResult : new Integer[] { null, -1, 0, 1, 2, 3, 4, 5, 6, 8, 11, 13, Integer.MAX_VALUE }) {
            for (Integer maxResults : new Integer[] { null, -1, 0, 1, 2, 4, 20 }) {
                int from = firstResult == null ? 0 : Math.min(Math.max(firstResult, 0), all.size());
                int to = maxResults == null || maxResults < 0 ? all.size() : Math.min(from + maxResults, all.size());

                assertThat("local=" + localSize + " first=" + firstExternalSize + " second=" + secondExternalSize
                                + " countable=" + countable + " federated=" + includeFederated
                                + " firstResult=" + firstResult + " maxResults=" + maxResults,
                        usernames(manager.query(query, count, null, firstResult, maxResults, includeFederated)),
                        is(all.subList(from, to)));
            }
        }
    }

    private static List<String> usernames(Stream<UserModel> users) {
        return users.map(UserModel::getUsername).toList();
    }

    private static UserStorageManager managerFor(InMemoryUsers local, UserStorageProvider... externalStorages) {
        return managerFor(null, local, externalStorages);
    }

    private static UserStorageManager managerFor(KeycloakSession session, InMemoryUsers local, UserStorageProvider... externalStorages) {
        return managerFor(session, stub(UserProvider.class, local, LimitedUserCountProvider.class), externalStorages);
    }

    private static UserStorageManager managerFor(KeycloakSession session, UserProvider localStorage, UserStorageProvider... externalStorages) {
        return new UserStorageManager(session) {
            @Override
            protected UserProvider localStorage() {
                return localStorage;
            }

            @Override
            protected <T> Stream<T> getEnabledStorageProviders(RealmModel realm, Class<T> capabilityInterface) {
                return Stream.of(externalStorages).filter(capabilityInterface::isInstance).map(capabilityInterface::cast);
            }

            @Override
            protected Stream<UserModel> importValidation(RealmModel realm, Stream<UserModel> users) {
                return users;
            }
        };
    }

    private static KeycloakSession sessionWith(UserFederatedStorageProvider federatedStorage) {
        return stub(KeycloakSession.class, (proxy, method, args) -> switch (method.getName()) {
            case "getAttribute" -> null;
            case "getProvider" -> federatedStorage;
            default -> throw new AssertionError("Unexpected session call: " + method);
        });
    }

    private static InvocationHandler unexpectedCall() {
        return (proxy, method, args) -> {
            throw new AssertionError("Unexpected call: " + method);
        };
    }

    private static <T> T stub(Class<T> type, InvocationHandler handler, Class<?>... otherTypes) {
        Class<?>[] types = Stream.concat(Stream.of(type), Stream.of(otherTypes)).toArray(Class<?>[]::new);
        return type.cast(Proxy.newProxyInstance(UserStorageManagerPaginationTest.class.getClassLoader(), types, handler));
    }

    /**
     * A user storage with a fixed list of users that records how it is accessed.
     */
    private static class InMemoryUsers implements InvocationHandler {

        final List<String> usernames;
        final AtomicInteger fullCounts = new AtomicInteger();
        final List<Integer> limits = new ArrayList<>();

        InMemoryUsers(String prefix, int size) {
            usernames = IntStream.range(0, size).mapToObj(i -> prefix + i).toList();
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) {
            return switch (method.getName()) {
                case "searchForUserStream", "getGroupMembersStream" -> query((Integer) args[2], (Integer) args[3]);
                case "getUsersCount" -> {
                    fullCounts.incrementAndGet();
                    yield usernames.size();
                }
                case "getLimitedUsersCount" -> {
                    int limit = (Integer) args[2];
                    limits.add(limit);
                    yield limit < 0 ? usernames.size() : Math.min(usernames.size(), limit);
                }
                default -> throw new AssertionError("Unexpected storage call: " + method);
            };
        }

        Stream<UserModel> query(Integer firstResult, Integer maxResults) {
            Stream<String> page = usernames.stream().skip(firstResult == null ? 0 : Math.max(firstResult, 0));
            if (maxResults != null && maxResults >= 0) {
                page = page.limit(maxResults);
            }
            return page.map(InMemoryUsers::toUser);
        }

        private static UserModel toUser(String username) {
            return stub(UserModel.class, (proxy, method, args) -> {
                assertThat(method.getName(), is("getUsername"));
                return username;
            });
        }

        UserStorageProvider asExternalStorage(boolean countable) {
            Class<?>[] types = countable
                    ? new Class<?>[] { UserStorageProvider.class, UserQueryMethodsProvider.class, UserCountMethodsProvider.class }
                    : new Class<?>[] { UserStorageProvider.class, UserQueryMethodsProvider.class };
            return (UserStorageProvider) Proxy.newProxyInstance(UserStorageManagerPaginationTest.class.getClassLoader(), types, this);
        }
    }
}
