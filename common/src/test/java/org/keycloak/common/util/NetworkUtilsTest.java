/*
 * Copyright 2027 Red Hat, Inc. and/or its affiliates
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

package org.keycloak.common.util;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

public class NetworkUtilsTest {

    @Test
    public void canonizeCompressesTrailingZeroGroups() {
        // Addresses whose "::" sits at the very end used to come back with a
        // dangling single colon because the expansion step was skipped.
        Assertions.assertEquals("2001:db8::", NetworkUtils.canonize("2001:db8::"));
        Assertions.assertEquals("fe80::", NetworkUtils.canonize("fe80::"));
        Assertions.assertEquals("1::", NetworkUtils.canonize("1::"));
    }

    @Test
    public void canonizeKeepsAlreadyCanonicalForms() {
        Assertions.assertEquals("::", NetworkUtils.canonize("::"));
        Assertions.assertEquals("::1", NetworkUtils.canonize("::1"));
        Assertions.assertEquals("2001:db8::1", NetworkUtils.canonize("2001:db8::1"));
        Assertions.assertEquals("1:2:3:4:5:6:7:8", NetworkUtils.canonize("1:2:3:4:5:6:7:8"));
        Assertions.assertEquals("1::8", NetworkUtils.canonize("1:0:0:0:0:0:0:8"));
        Assertions.assertEquals("2001:db8::1", NetworkUtils.canonize("2001:0db8:0000:0000:0000:0000:0000:0001"));
    }

    @Test
    public void canonizeHandlesIPv4InIPv6AndZoneId() {
        Assertions.assertEquals("::ffff:127.0.0.1", NetworkUtils.canonize("0:0:0:0:0:ffff:127.0.0.1"));
        Assertions.assertEquals("::ffff:127.0.0.1", NetworkUtils.canonize("::ffff:127.0.0.1"));
        Assertions.assertEquals("fe80::f0f0:c0c0:1919:1234%4", NetworkUtils.canonize("fe80:0:0:0:f0f0:c0c0:1919:1234%4"));
    }

    @Test
    public void canonizeLeavesNonIPv6InputUntouched() {
        Assertions.assertEquals("example.com", NetworkUtils.canonize("example.com"));
        Assertions.assertEquals("192.168.1.1", NetworkUtils.canonize("192.168.1.1"));
        Assertions.assertNull(NetworkUtils.canonize(null));
    }
}
