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

package org.keycloak.quarkus.runtime.services.metrics;

import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.Tag;
import io.micrometer.core.instrument.Tags;
import org.junit.Test;

import static org.junit.Assert.assertEquals;

public class UriLengthMeterFilterTest {

    private final UriLengthMeterFilter filter = new UriLengthMeterFilter();

    @Test
    public void shortUriIsUnchanged() {
        Meter.Id id = new Meter.Id("http.server.requests", Tags.of(
                Tag.of("method", "GET"),
                Tag.of("uri", "/realms/master")), null, null, Meter.Type.TIMER);

        Meter.Id result = filter.map(id);
        assertEquals("/realms/master", result.getTag("uri"));
    }

    @Test
    public void longUriIsTruncated() {
        String longUri = "/realms/" + "a".repeat(2000);
        Meter.Id id = new Meter.Id("http.server.requests", Tags.of(
                Tag.of("method", "GET"),
                Tag.of("uri", longUri)), null, null, Meter.Type.TIMER);

        Meter.Id result = filter.map(id);
        assertEquals(UriLengthMeterFilter.MAX_URI_TAG_LENGTH + 3, result.getTag("uri").length());
        assertEquals(longUri.substring(0, UriLengthMeterFilter.MAX_URI_TAG_LENGTH) + "...", result.getTag("uri"));
    }

    @Test
    public void nonHttpMeterIsUnchanged() {
        String longUri = "/realms/" + "a".repeat(2000);
        Meter.Id id = new Meter.Id("other.meter", Tags.of(
                Tag.of("uri", longUri)), null, null, Meter.Type.TIMER);

        Meter.Id result = filter.map(id);
        assertEquals(longUri, result.getTag("uri"));
    }

    @Test
    public void otherTagsArePreserved() {
        String longUri = "/realms/" + "a".repeat(2000);
        Meter.Id id = new Meter.Id("http.server.requests", Tags.of(
                Tag.of("method", "GET"),
                Tag.of("status", "400"),
                Tag.of("uri", longUri)), null, null, Meter.Type.TIMER);

        Meter.Id result = filter.map(id);
        assertEquals("GET", result.getTag("method"));
        assertEquals("400", result.getTag("status"));
    }

    @Test
    public void exactlyMaxLengthIsUnchanged() {
        String exactUri = "/" + "a".repeat(UriLengthMeterFilter.MAX_URI_TAG_LENGTH - 1);
        Meter.Id id = new Meter.Id("http.server.requests", Tags.of(
                Tag.of("uri", exactUri)), null, null, Meter.Type.TIMER);

        Meter.Id result = filter.map(id);
        assertEquals(exactUri, result.getTag("uri"));
    }
}
