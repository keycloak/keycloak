package org.keycloak.tests.suites;

import org.junit.platform.suite.api.SelectPackages;
import org.junit.platform.suite.api.Suite;

@Suite
@SelectPackages({
        "org.keycloak.tests.account",
        "org.keycloak.tests.authz",
        "org.keycloak.tests.broker",
        "org.keycloak.tests.client",
        "org.keycloak.tests.common",
        "org.keycloak.tests.cors",
        "org.keycloak.tests.db",
        "org.keycloak.tests.events",
        "org.keycloak.tests.federation",
        "org.keycloak.tests.forms",
        "org.keycloak.tests.i18n",
        "org.keycloak.tests.infinispan",
        "org.keycloak.tests.keys",
        "org.keycloak.tests.login",
        "org.keycloak.tests.model",
        "org.keycloak.tests.oauth",
        "org.keycloak.tests.organization",
        "org.keycloak.tests.oid4vc",
        "org.keycloak.tests.securityprofile",
        "org.keycloak.tests.sessions",
        "org.keycloak.tests.theme",
        "org.keycloak.tests.tracing",
        "org.keycloak.tests.transactions",
        "org.keycloak.tests.vault",
        "org.keycloak.tests.welcomepage",
        "org.keycloak.tests.workflow",
        "org.keycloak.tests.x509"
})
public class Base2TestSuite {
}
