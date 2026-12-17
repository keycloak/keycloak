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

package org.keycloak.validate.validators;

import java.lang.reflect.Proxy;
import java.util.Locale;

import org.keycloak.models.KeycloakContext;
import org.keycloak.models.KeycloakSession;
import org.keycloak.validate.ValidationContext;
import org.keycloak.validate.ValidationResult;

import org.junit.Assert;
import org.junit.Test;

public class LocalDateValidatorTest {

    @Test
    public void testCompleteDatesAreValid() {
        Assert.assertTrue(validate("12/13/21", Locale.ENGLISH).isValid());
        Assert.assertTrue(validate("12/13/2021", Locale.ENGLISH).isValid());
        Assert.assertTrue(validate("13/12/2021", Locale.FRANCE).isValid());
    }

    @Test
    public void testInvalidDatesAreRejected() {
        assertInvalidDate(validate("13/12/2021", Locale.ENGLISH));
        assertInvalidDate(validate("not a date", Locale.ENGLISH));
    }

    @Test
    public void testTrailingTextIsRejected() {
        assertInvalidDate(validate("12/13/2021abc", Locale.ENGLISH));
        assertInvalidDate(validate("12/13/21 extra", Locale.ENGLISH));
        assertInvalidDate(validate("13/12/2021 00:00", Locale.FRANCE));
    }

    private static ValidationResult validate(String value, Locale locale) {
        return LocalDateValidator.INSTANCE.validate(value, "date", new ValidationContext(session(locale))).toResult();
    }

    private static void assertInvalidDate(ValidationResult result) {
        Assert.assertFalse(result.isValid());
        Assert.assertEquals(LocalDateValidator.MESSAGE_INVALID_DATE, result.getErrors().iterator().next().getMessage());
    }

    private static KeycloakSession session(Locale locale) {
        KeycloakContext context = (KeycloakContext) Proxy.newProxyInstance(LocalDateValidatorTest.class.getClassLoader(), new Class<?>[]{KeycloakContext.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "resolveLocale" -> locale;
                    default -> throw new UnsupportedOperationException(method.getName());
                });
        return (KeycloakSession) Proxy.newProxyInstance(LocalDateValidatorTest.class.getClassLoader(), new Class<?>[]{KeycloakSession.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getContext" -> context;
                    default -> throw new UnsupportedOperationException(method.getName());
                });
    }
}
