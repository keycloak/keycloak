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

import org.keycloak.validate.ValidationResult;
import org.keycloak.validate.ValidatorConfig;

import org.junit.Assert;
import org.junit.Test;

public class DoubleValidatorTest {

    private static final ValidatorConfig RANGE = ValidatorConfig.builder()
            .config(DoubleValidator.KEY_MIN, 0)
            .config(DoubleValidator.KEY_MAX, 10)
            .build();

    @Test
    public void testNonFiniteValuesAreInvalidNumbers() {
        DoubleValidator validator = DoubleValidator.INSTANCE;

        for (Object value : new Object[] { "NaN", "Infinity", "-Infinity", Double.NaN, Double.POSITIVE_INFINITY, Float.NaN }) {
            assertInvalidNumber(validator.validate(value, "name", ValidatorConfig.EMPTY).toResult(), value);
            assertInvalidNumber(validator.validate(value, "name", RANGE).toResult(), value);
        }
    }

    @Test
    public void testFiniteValuesInRangeAreValid() {
        DoubleValidator validator = DoubleValidator.INSTANCE;

        Assert.assertTrue(validator.validate("0", "name", RANGE).isValid());
        Assert.assertTrue(validator.validate("5.5", "name", RANGE).isValid());
        Assert.assertTrue(validator.validate(10, "name", RANGE).isValid());
        Assert.assertFalse(validator.validate("10.1", "name", RANGE).isValid());
    }

    private static void assertInvalidNumber(ValidationResult result, Object value) {
        Assert.assertFalse("value " + value + " should be rejected", result.isValid());
        Assert.assertEquals(DoubleValidator.MESSAGE_INVALID_NUMBER, result.getErrors().iterator().next().getMessage());
    }
}
