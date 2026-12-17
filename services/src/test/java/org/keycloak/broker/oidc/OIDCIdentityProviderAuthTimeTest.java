package org.keycloak.broker.oidc;

import java.math.BigInteger;

import org.junit.Test;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.nullValue;

public class OIDCIdentityProviderAuthTimeTest {

    private static final long LATEST = 1797407010L;

    @Test
    public void testNumber() {
        assertThat(OIDCIdentityProvider.parseAuthTime(1797407010, LATEST), is(1797407010L));
        assertThat(OIDCIdentityProvider.parseAuthTime(1797407010L, LATEST), is(1797407010L));
        assertThat(OIDCIdentityProvider.parseAuthTime(1797407009.7d, LATEST), is(1797407009L));
        assertThat(OIDCIdentityProvider.parseAuthTime(0, LATEST), is(0L));
    }

    @Test
    public void testNotANumber() {
        assertThat(OIDCIdentityProvider.parseAuthTime("1797407010", LATEST), nullValue());
        assertThat(OIDCIdentityProvider.parseAuthTime(true, LATEST), nullValue());
        assertThat(OIDCIdentityProvider.parseAuthTime(null, LATEST), nullValue());
        assertThat(OIDCIdentityProvider.parseAuthTime(Double.NaN, LATEST), nullValue());
    }

    @Test
    public void testOutOfRange() {
        assertThat(OIDCIdentityProvider.parseAuthTime(-1, LATEST), nullValue());
        assertThat(OIDCIdentityProvider.parseAuthTime(LATEST + 1, LATEST), nullValue());
        assertThat(OIDCIdentityProvider.parseAuthTime(LATEST * 1000, LATEST), nullValue());
        assertThat(OIDCIdentityProvider.parseAuthTime(BigInteger.TWO.pow(64), Integer.MAX_VALUE), nullValue());
        assertThat(OIDCIdentityProvider.parseAuthTime(Double.POSITIVE_INFINITY, Integer.MAX_VALUE), nullValue());
    }
}
