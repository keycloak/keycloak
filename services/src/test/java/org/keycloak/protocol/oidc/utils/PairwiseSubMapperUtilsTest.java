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
package org.keycloak.protocol.oidc.utils;

import java.util.Set;

import org.junit.Assert;
import org.junit.Test;

public class PairwiseSubMapperUtilsTest {

    @Test
    public void testMatchesRedirectsSchemeCaseInsensitiveWildcard() {
        Assert.assertTrue(PairwiseSubMapperUtils.matchesRedirects(null,
                Set.of("MYAPP:/callback/x"), Set.of("myapp:/callback*")));
        Assert.assertTrue(PairwiseSubMapperUtils.matchesRedirects(null,
                Set.of("myapp:/callback/x"), Set.of("MYAPP:/callback*")));
    }

    @Test
    public void testMatchesRedirectsSchemeCaseInsensitiveExact() {
        Assert.assertTrue(PairwiseSubMapperUtils.matchesRedirects(null,
                Set.of("MYAPP:/callback"), Set.of("myapp:/callback")));
    }

    @Test
    public void testMatchesRedirectsUnicodeSchemeRejected() {
        // Long s (U+017F) is not an RFC 3986 scheme character and must not
        // case-fold onto the ASCII 's' in https, in either direction.
        Assert.assertFalse(PairwiseSubMapperUtils.matchesRedirects(null,
                Set.of("https:/callback"), Set.of("http\u017f:/callback")));
        Assert.assertFalse(PairwiseSubMapperUtils.matchesRedirects(null,
                Set.of("http\u017f:/callback"), Set.of("https:/callback")));
        Assert.assertFalse(PairwiseSubMapperUtils.matchesRedirects(null,
                Set.of("https:/callback/x"), Set.of("http\u017f:/callback*")));
    }

    @Test
    public void testMatchesRedirectsPathCaseSensitive() {
        Assert.assertFalse(PairwiseSubMapperUtils.matchesRedirects(null,
                Set.of("myapp:/CALLBACK/x"), Set.of("myapp:/callback*")));
        Assert.assertFalse(PairwiseSubMapperUtils.matchesRedirects(null,
                Set.of("MYAPP:/CALLBACK"), Set.of("myapp:/callback")));
    }
}
