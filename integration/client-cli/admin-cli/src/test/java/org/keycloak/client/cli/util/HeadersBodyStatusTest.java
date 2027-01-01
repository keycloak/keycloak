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
package org.keycloak.client.cli.util;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;

import org.junit.Assert;
import org.junit.Test;

public class HeadersBodyStatusTest {

    private static HttpResponseException failure(int status, String contentType, String body, boolean violations) {
        Headers headers = new Headers();
        headers.add("Content-Type", contentType);
        HeadersBodyStatus response = new HeadersBodyStatus("HTTP/1.1 " + status + " Error", headers,
                new ByteArrayInputStream(body.getBytes(StandardCharsets.UTF_8)), violations);
        try {
            response.checkSuccess();
        } catch (HttpResponseException e) {
            return e;
        }
        throw new AssertionError("expected a failure");
    }

    @Test
    public void successDoesNotThrow() {
        new HeadersBodyStatus("HTTP/1.1 200 OK", new Headers(), new ByteArrayInputStream(new byte[0])).checkSuccess();
    }

    @Test
    public void problemDetailsUseTheDetail() {
        HttpResponseException e = failure(404, "application/problem+json",
                "{\"type\":\"urn:keycloak:admin-api:v2:problem:not-found\",\"title\":\"Not found\",\"status\":404,"
                        + "\"detail\":\"Cannot find the specified client\"}", true);

        Assert.assertEquals("Cannot find the specified client", e.getMessage());
    }

    @Test
    public void problemDetailsListTheViolationsWithTheirField() {
        HttpResponseException e = failure(400, "application/problem+json",
                "{\"type\":\"urn:keycloak:admin-api:v2:problem:validation-failed\",\"title\":\"Validation failed\","
                        + "\"status\":400,\"detail\":\"Provided data is invalid\",\"violations\":["
                        + "{\"field\":\"clientId\",\"message\":\"must not be blank\"},{\"message\":\"request is invalid\"}]}", true);

        Assert.assertEquals("Provided data is invalid:\n\t- clientId: must not be blank\n\t- request is invalid", e.getMessage());
    }

    @Test
    public void violationsAreIgnoredUnlessAllowed() {
        HttpResponseException e = failure(400, "application/problem+json",
                "{\"detail\":\"Provided data is invalid\",\"violations\":[{\"field\":\"clientId\",\"message\":\"must not be blank\"}]}",
                false);

        Assert.assertEquals("Provided data is invalid", e.getMessage());
    }

    @Test
    public void oauthErrorsKeepTheirMessage() {
        HttpResponseException e = failure(400, "application/json",
                "{\"error\":\"invalid_request\",\"error_description\":\"Missing parameter\"}", true);

        Assert.assertEquals("Missing parameter [invalid_request]", e.getMessage());
    }

    @Test
    public void errorMessageIsUsedWhenThereIsNoDetail() {
        HttpResponseException e = failure(409, "application/json", "{\"errorMessage\":\"Client already exists\"}", false);

        Assert.assertEquals("Client already exists", e.getMessage());
    }
}
