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

package org.keycloak.theme.beans;

import java.util.Arrays;
import java.util.Locale;
import java.util.Properties;

import freemarker.template.SimpleScalar;
import org.junit.Assert;
import org.junit.Test;

public class AdvancedMessageFormatterMethodTest {

    @Test
    public void resolvesMessageWithParameter() throws Exception {
        Properties properties = new Properties();
        properties.setProperty("cimdClientHostname", "The client''s hostname is {0}");

        AdvancedMessageFormatterMethod method = new AdvancedMessageFormatterMethod(Locale.ENGLISH, properties);

        String text = (String) method.exec(Arrays.asList(new SimpleScalar("${cimdClientHostname}"), new SimpleScalar("localhost")));

        Assert.assertEquals("The client's hostname is localhost", text);
    }
}
