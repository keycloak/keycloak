package org.keycloak.tests.common;

import org.keycloak.testframework.realm.UserBuilder;
import org.keycloak.testframework.realm.UserConfig;

public class BasicUserConfig implements UserConfig {

    public static String USERNAME = "basic-user";
    public static String PASSWORD = "password";
    public static String EMAIL = "basic@localhost";

    @Override
    public UserBuilder configure(UserBuilder user) {
        return user.username(USERNAME).password(PASSWORD).email(EMAIL).name("First", "Last");
    }

}
