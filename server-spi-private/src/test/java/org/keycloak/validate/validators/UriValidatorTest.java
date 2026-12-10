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

import java.net.URI;
import java.util.List;
import java.util.Set;

import org.keycloak.validate.ValidationResult;
import org.keycloak.validate.ValidatorConfig;

import org.junit.Assert;
import org.junit.Test;

public class UriValidatorTest {

    @Test
    public void testSchemeIsMatchedCaseInsensitively() {
        UriValidator validator = UriValidator.INSTANCE;

        Assert.assertTrue(validator.validate("HTTPS://localhost:3000/", "url").isValid());
        Assert.assertTrue(validator.validate("Http://localhost:3000/", "url").isValid());
        Assert.assertTrue(validator.validateUri(URI.create("HTTPS://customurl"), Set.of("https"), true, true));

        ValidatorConfig upperCaseSchemes = ValidatorConfig.builder()
                .config(UriValidator.KEY_ALLOWED_SCHEMES, List.of("HTTPS"))
                .build();
        Assert.assertTrue(validator.validate("https://localhost:3000/", "url", upperCaseSchemes).isValid());
    }

    @Test
    public void testSchemeNotAllowed() {
        UriValidator validator = UriValidator.INSTANCE;

        ValidationResult result = validator.validate("FILE:///somefile.txt", "url").toResult();
        Assert.assertFalse(result.isValid());
        Assert.assertEquals(UriValidator.MESSAGE_INVALID_SCHEME, result.getErrors().iterator().next().getMessage());
        Assert.assertFalse(validator.validateUri(URI.create("HTTP://customurl"), Set.of("https"), true, true));
    }
}
