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

package org.keycloak.models.jpa;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

import org.keycloak.models.credential.OTPCredentialModel;
import org.keycloak.models.credential.PasswordCredentialModel;
import org.keycloak.models.credential.RecoveryAuthnCodesCredentialModel;

import org.junit.Assert;
import org.junit.Test;

import static org.keycloak.models.jpa.JpaUserCredentialStore.PRIORITY_DIFFERENCE;
import static org.keycloak.models.jpa.JpaUserCredentialStore.priorityForNewCredential;

/**
 * Tests the rule which decides where a new credential is placed in the credential list of a user.
 */
public class JpaUserCredentialStorePriorityTest {

    private static final String PASSWORD = PasswordCredentialModel.TYPE;
    private static final String OTP = OTPCredentialModel.TYPE;
    private static final String RECOVERY = RecoveryAuthnCodesCredentialModel.TYPE;

    /** A minimal stand-in for a credential entity: type and priority. */
    private static class Cred {
        final String type;
        int priority;

        Cred(String type, int priority) {
            this.type = type;
            this.priority = priority;
        }
    }

    private static List<Cred> list(String... types) {
        List<Cred> list = new ArrayList<>();
        for (int i = 0; i < types.length; i++) {
            list.add(new Cred(types[i], (i + 1) * PRIORITY_DIFFERENCE));
        }
        return list;
    }

    /** Adds a credential of the given type and returns the resulting list of types, ordered by priority. */
    private static List<String> add(List<Cred> list, String type) {
        int priority = priorityForNewCredential(list, type, c -> c.type, c -> c.priority, (c, p) -> c.priority = p);
        List<Cred> result = new ArrayList<>(list);
        result.add(new Cred(type, priority));
        result.sort((a, b) -> Integer.compare(a.priority, b.priority));
        Assert.assertEquals("priorities must stay distinct", result.size(), result.stream().map(c -> c.priority).distinct().count());
        return result.stream().map(c -> c.type).collect(Collectors.toList());
    }

    @Test
    public void emptyListGetsFirstPriority() {
        Assert.assertEquals(PRIORITY_DIFFERENCE, priorityForNewCredential(new ArrayList<Cred>(), OTP, c -> c.type, c -> c.priority, (c, p) -> c.priority = p));
    }

    @Test
    public void appendsWithoutRecoveryCodes() {
        Assert.assertEquals(List.of(PASSWORD, OTP, OTP), add(list(PASSWORD, OTP), OTP));
    }

    @Test
    public void recoveryCodesAreAppended() {
        Assert.assertEquals(List.of(PASSWORD, OTP, RECOVERY), add(list(PASSWORD, OTP), RECOVERY));
    }

    @Test
    public void insertsBeforeTrailingRecoveryCodes() {
        List<Cred> list = list(PASSWORD, RECOVERY);
        Assert.assertEquals(List.of(PASSWORD, OTP, RECOVERY), add(list, OTP));
        // the recovery codes were shifted down by one position
        Assert.assertEquals(3 * PRIORITY_DIFFERENCE, list.get(1).priority);
    }

    @Test
    public void insertsBeforeLeadingRecoveryCodes() {
        Assert.assertEquals(List.of(OTP, RECOVERY, PASSWORD), add(list(RECOVERY, PASSWORD), OTP));
    }

    @Test
    public void insertsBeforeRecoveryCodesInTheMiddle() {
        List<Cred> list = list(PASSWORD, RECOVERY, OTP);
        Assert.assertEquals(List.of(PASSWORD, OTP, RECOVERY, OTP), add(list, OTP));
        // everything from the recovery codes on was shifted down by one position
        Assert.assertEquals(3 * PRIORITY_DIFFERENCE, list.get(1).priority);
        Assert.assertEquals(4 * PRIORITY_DIFFERENCE, list.get(2).priority);
    }

    @Test
    public void moveInOrderComputesTheRequestedOrder() {
        List<String> ids = List.of("a", "b", "c");
        Assert.assertEquals(List.of("c", "a", "b"), JpaUserCredentialStore.moveInOrder(ids, "c", null));
        Assert.assertEquals(List.of("a", "c", "b"), JpaUserCredentialStore.moveInOrder(ids, "c", "a"));
        Assert.assertEquals(List.of("b", "a", "c"), JpaUserCredentialStore.moveInOrder(ids, "a", "b"));
        Assert.assertEquals(ids, JpaUserCredentialStore.moveInOrder(ids, "b", "a"));
        Assert.assertNull(JpaUserCredentialStore.moveInOrder(ids, "x", "a"));
        Assert.assertNull(JpaUserCredentialStore.moveInOrder(ids, "a", "x"));
        Assert.assertNull(JpaUserCredentialStore.moveInOrder(ids, "a", "a"));
    }

    @Test
    public void detectsConsecutivePriorities() {
        Assert.assertTrue(JpaUserCredentialStore.hasConsecutivePriorities(rows()));
        Assert.assertTrue(JpaUserCredentialStore.hasConsecutivePriorities(rows(10, 20)));
        Assert.assertFalse(JpaUserCredentialStore.hasConsecutivePriorities(rows(10, 10)));
        Assert.assertFalse(JpaUserCredentialStore.hasConsecutivePriorities(rows(20)));
    }

    private static List<Object[]> rows(int... priorities) {
        List<Object[]> rows = new ArrayList<>();
        for (int i = 0; i < priorities.length; i++) {
            rows.add(new Object[] {"id" + i, priorities[i]});
        }
        return rows;
    }

    @Test
    public void secondRecoveryCodesCredentialIsAppended() {
        Assert.assertEquals(List.of(PASSWORD, RECOVERY, RECOVERY), add(list(PASSWORD, RECOVERY), RECOVERY));
    }
}
