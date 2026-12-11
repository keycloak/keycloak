/*
 * Copyright 2026 Red Hat, Inc. and/or its affiliates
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

package org.keycloak.storage.ldap;

import org.keycloak.component.ComponentValidationException;

import org.junit.Assert;
import org.junit.Test;

public class LDAPUtilsFilterValidationTest {

    @Test
    public void testValidFilters() {
        String[] filters = {
            "(objectClass=person)",
            "(&(objectClass=person)(mail=*))",
            "(|(uid=a)(uid=b))",
            "(!(disabled=true))",
            "(&(objectClass=user)(!(userAccountControl:1.2.840.113556.1.4.803:=2)))",
            "(memberOf:1.2.840.113556.1.4.1941:=cn=Group,dc=example,dc=org)",
            "(&(a=b) (c=d))",
            "(cn=a\\28b\\29)",
            "(cn=*foo*)",
            "(age>=18)",
            "(sn~=smith)",
            "(age<=65)",
            "(cn:dn:=x)",
            "(:caseExactMatch:=x)",
            "(uid;lang-en=x)",
            "(2.5.4.3=x)",
            "(cn= x )",
            "(&(a=b)\t(c=d)\n)",
            "(& (a=b))",
            "(uid;lang-en;x-1=x)",
            "  (uid=a)  ",
            "(cn=)",
            "(&)",
            "(|)"
        };
        for (String filter : filters) {
            LDAPUtils.validateCustomLdapFilter(filter);
        }
    }

    @Test
    public void testBlankFiltersAreAccepted() {
        LDAPUtils.validateCustomLdapFilter(null);
        LDAPUtils.validateCustomLdapFilter("");
        LDAPUtils.validateCustomLdapFilter("   ");
    }

    @Test
    public void testFilterWithoutParenthesesIsRejected() {
        assertInvalid("uid=a", "ldapErrorInvalidCustomFilter");
        assertInvalid("(uid=a", "ldapErrorInvalidCustomFilter");
        assertInvalid("uid=a)", "ldapErrorInvalidCustomFilter");
    }

    @Test
    public void testMalformedFiltersAreRejected() {
        String[] filters = {
            "(invalidFilter)",
            "(!)",
            "(!(a=b)(c=d))",
            "(&(a=b)",
            "(a=b)(c=d)",
            "(=value)",
            "((a=b))",
            "(&(a=b)garbage)",
            "(&(a=b)(c))",
            "(a b=c)",
            "(a=b))",
            "()",
            "(&())",
            "(cn = x)",
            "( cn=x)",
            "(cn =x)",
            "(cn\t=x)"
        };
        for (String filter : filters) {
            assertInvalid(filter, "ldapErrorInvalidCustomFilterSyntax");
        }
    }

    @Test
    public void testInvalidAttributeDescriptionsAreRejected() {
        String[] filters = {
            "(1a=x)",
            "(1.=x)",
            "(1..2=x)",
            "(.1=x)",
            "(cn;=x)",
            "(cn;;en=x)",
            "(-cn=x)",
            "(c_n=x)",
            "(:=x)",
            "(:dn:=x)",
            "(cn:dn:a:b:=x)",
            "(cn::=x)"
        };
        for (String filter : filters) {
            assertInvalid(filter, "ldapErrorInvalidCustomFilterSyntax");
        }
    }

    @Test
    public void testTabsAndNewlinesAfterOperatorAreRejected() {
        for (String op : new String[] {"&", "|", "!"}) {
            assertInvalid("(" + op + "\t(a=b))", "ldapErrorInvalidCustomFilterSyntax");
            assertInvalid("(" + op + "\n(a=b))", "ldapErrorInvalidCustomFilterSyntax");
            LDAPUtils.validateCustomLdapFilter("(" + op + " (a=b))");
        }
    }

    @Test
    public void testDeeplyNestedFilterIsRejectedWithoutStackOverflow() {
        String filter = "(&".repeat(10_000) + "(uid=a)" + ")".repeat(10_000);
        assertInvalid(filter, "ldapErrorInvalidCustomFilterSyntax");
    }

    @Test
    public void testVeryLongFilterPartsDoNotOverflowTheStack() {
        LDAPUtils.validateCustomLdapFilter("(" + "a".repeat(100_000) + "=x)");
        LDAPUtils.validateCustomLdapFilter("(" + "1.".repeat(50_000) + "1=x)");
        LDAPUtils.validateCustomLdapFilter("(uid=" + "x".repeat(100_000) + ")");
        LDAPUtils.validateCustomLdapFilter("(&" + "(uid=a)".repeat(10_000) + ")");
    }

    private static void assertInvalid(String filter, String expectedMessage) {
        ComponentValidationException e = Assert.assertThrows("Filter should be rejected: " + filter,
                ComponentValidationException.class, () -> LDAPUtils.validateCustomLdapFilter(filter));
        Assert.assertEquals(expectedMessage, e.getMessage());
    }
}
