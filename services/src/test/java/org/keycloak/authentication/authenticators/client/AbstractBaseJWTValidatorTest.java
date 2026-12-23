package org.keycloak.authentication.authenticators.client;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;

import org.keycloak.common.util.Time;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.ModelValidationException;
import org.keycloak.models.SingleUseObjectProvider;
import org.keycloak.representations.JsonWebToken;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A single-use store that cannot hold the key of a token, such as the database one when the key does not fit in its
 * column, rejects it with a {@link ModelValidationException}. It is a problem of the token, so it is reported as an
 * invalid one. Stores without such a limit keep accepting any key.
 */
class AbstractBaseJWTValidatorTest {

    private static final int LIMIT = 255;

    // The key is the prefix of the validator, a colon and the jti
    private static final int PREFIX_LENGTH = (TestValidator.class.getSimpleName() + ":").length();

    @Test
    void jtiThatTheStoreAcceptsIsStored() {
        List<String> keys = new ArrayList<>();
        List<String> errors = new ArrayList<>();

        boolean valid = validate(jtiOfKeyLength(LIMIT), LIMIT, keys, errors);

        assertTrue(valid);
        assertEquals(1, keys.size());
        assertTrue(errors.isEmpty());
    }

    @Test
    void jtiThatTheStoreRejectsAsInvalidFailsValidation() {
        List<String> keys = new ArrayList<>();
        List<String> errors = new ArrayList<>();

        boolean valid = validate(jtiOfKeyLength(LIMIT + 1), LIMIT, keys, errors);

        assertFalse(valid);
        assertTrue(keys.isEmpty());
        assertEquals(List.of("Token jti claim is too long"), errors);
    }

    @Test
    void longJtiIsStoredWhenTheStoreHasNoLimit() {
        List<String> keys = new ArrayList<>();
        List<String> errors = new ArrayList<>();

        boolean valid = validate("x".repeat(LIMIT * 4), Integer.MAX_VALUE, keys, errors);

        assertTrue(valid);
        assertEquals(1, keys.size());
        assertTrue(errors.isEmpty());
    }

    private static String jtiOfKeyLength(int keyLength) {
        return "x".repeat(keyLength - PREFIX_LENGTH);
    }

    private static boolean validate(String jti, int storeLimit, List<String> storedKeys, List<String> errors) {
        SingleUseObjectProvider singleUse = proxy(SingleUseObjectProvider.class, (p, m, a) -> {
            if (m.getName().equals("putIfAbsent")) {
                if (((String) a[0]).length() > storeLimit) {
                    throw new ModelValidationException("Key too long");
                }
                storedKeys.add((String) a[0]);
                return true;
            }
            return null;
        });
        KeycloakSession session = proxy(KeycloakSession.class, (p, m, a) ->
                m.getName().equals("singleUseObjects") ? singleUse : null);

        JsonWebToken token = new JsonWebToken();
        token.id(jti);
        token.iat((long) Time.currentTime());
        token.exp((long) Time.currentTime() + 60);

        TestValidator validator = new TestValidator(session, new ClientAssertionState(null, null, null, token), errors);
        return validator.validateTokenActive(15, 300, false);
    }

    private static class TestValidator extends AbstractBaseJWTValidator {

        private final List<String> errors;

        TestValidator(KeycloakSession session, ClientAssertionState state, List<String> errors) {
            super(session, state);
            this.errors = errors;
        }

        @Override
        protected String getJtiCacheKeyPrefix() {
            return TestValidator.class.getSimpleName();
        }

        @Override
        protected void failureCallback(String errorDescription) {
            errors.add(errorDescription);
        }
    }

    @SuppressWarnings("unchecked")
    private static <T> T proxy(Class<T> type, InvocationHandler handler) {
        return (T) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, handler);
    }
}
