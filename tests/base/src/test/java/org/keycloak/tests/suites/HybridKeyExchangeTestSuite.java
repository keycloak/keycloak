package org.keycloak.tests.suites;

import org.keycloak.tests.federation.ldap.LDAPHybridKeyExchangeTest;

import org.junit.platform.suite.api.SelectClasses;
import org.junit.platform.suite.api.Suite;

/**
 * Run on a PQC-capable JDK with {@code jdk.tls.namedGroups} pinned to a single hybrid group, so a missing group fails
 * rather than skips. Kept separate from {@link JDKTestSuite}, as that pin constrains every TLS connection in the
 * fork, which the other tests sharing that suite do not expect.
 */
@Suite
@SelectClasses({
        LDAPHybridKeyExchangeTest.class,
})
public class HybridKeyExchangeTestSuite {
}
