package org.keycloak.authentication.authenticators.client;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;

import org.keycloak.common.util.Time;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.SingleUseObjectProvider;
import org.keycloak.representations.JsonWebToken;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The key of a token in the single-use table has to fit in its column, so an oversized jti is rejected before the
 * database is used. How a database reports a value that is too long differs, for example Oracle does not use a SQLSTATE
 * of class 22.
 */
class AbstractBaseJWTValidatorTest {

    // The key is the lower-cased class name of the validator, a colon and the jti
    private static final int PREFIX_LENGTH = (TestValidator.class.getSimpleName() + ":").length();

    @Test
    void jtiThatFitsInTheColumnIsStored() {
        List<String> keys = new ArrayList<>();
        List<String> errors = new ArrayList<>();

        boolean valid = validate(jtiOfKeyLength(AbstractBaseJWTValidator.MAX_JTI_CACHE_KEY_LENGTH), keys, errors);

        assertTrue(valid);
        assertEquals(1, keys.size());
        assertEquals(AbstractBaseJWTValidator.MAX_JTI_CACHE_KEY_LENGTH, keys.get(0).length());
        assertTrue(errors.isEmpty());
    }

    @Test
    void jtiThatDoesNotFitInTheColumnIsRejectedWithoutUsingTheDatabase() {
        List<String> keys = new ArrayList<>();
        List<String> errors = new ArrayList<>();

        boolean valid = validate(jtiOfKeyLength(AbstractBaseJWTValidator.MAX_JTI_CACHE_KEY_LENGTH + 1), keys, errors);

        assertFalse(valid);
        assertTrue(keys.isEmpty());
        assertEquals(List.of("Token jti claim is too long"), errors);
    }

    private static String jtiOfKeyLength(int keyLength) {
        return "x".repeat(keyLength - PREFIX_LENGTH);
    }

    private static boolean validate(String jti, List<String> storedKeys, List<String> errors) {
        SingleUseObjectProvider singleUse = proxy(SingleUseObjectProvider.class, (p, m, a) -> {
            if (m.getName().equals("putIfAbsent")) {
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

    /** Named so that the length of the key prefix is known. */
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
