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
package org.keycloak.models.utils;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;

import org.keycloak.models.UserModel;
import org.keycloak.storage.ReadOnlyException;

import org.junit.Assert;
import org.junit.Test;

public class ReadOnlyUserModelDelegateTest {

    @Test
    public void setLastSuccessfulAuthenticationIsRejectedAndNotForwarded() {
        List<String> calls = new ArrayList<>();
        UserModel delegate = (UserModel) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[] { UserModel.class },
                (proxy, method, args) -> {
                    calls.add(method.getName());
                    return null;
                });

        ReadOnlyUserModelDelegate readOnly = new ReadOnlyUserModelDelegate(delegate);

        Assert.assertThrows(ReadOnlyException.class, () -> readOnly.setLastSuccessfulAuthentication(1234L));
        Assert.assertFalse("a rejected write must not reach the wrapped user", calls.contains("setLastSuccessfulAuthentication"));
    }
}
