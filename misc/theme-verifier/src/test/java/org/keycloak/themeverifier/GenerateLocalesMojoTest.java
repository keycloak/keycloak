/*
 * Copyright 2025 Red Hat, Inc. and/or its affiliates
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
package org.keycloak.themeverifier;

import org.junit.jupiter.api.Test;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;

public class GenerateLocalesMojoTest {

    @Test
    public void shouldKeepLegacyChineseCodesAndUseDashesForRegions() {
        assertThat(GenerateLocalesMojo.toLocale("de"), is("de"));
        assertThat(GenerateLocalesMojo.toLocale("pt_BR"), is("pt-BR"));
        assertThat(GenerateLocalesMojo.toLocale("zh_Hans"), is("zh-CN"));
        assertThat(GenerateLocalesMojo.toLocale("zh_Hant"), is("zh-TW"));
    }
}
