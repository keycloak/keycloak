package org.keycloak.email;

import java.util.HashMap;
import java.util.Map;
import java.util.Properties;

import org.junit.jupiter.api.Test;

import static org.hamcrest.CoreMatchers.containsString;
import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

class DefaultEmailSenderProviderTest {

    @Test
    void testValidateWithInvalidFromAddressThrowsException() {
        // given
        DefaultEmailSenderProvider provider = new DefaultEmailSenderProvider(null, null);
        Map<String, String> config = new HashMap<>();
        config.put("from", "invalid-email");

        // when
        EmailException exception = assertThrows(EmailException.class, () -> provider.validate(config));

        // then
        assertThat(exception.getMessage(), containsString("Invalid sender address"));
    }

    @Test
    void testValidateWithInvalidReplyToAddressThrowsException() {
        // given
        DefaultEmailSenderProvider provider = new DefaultEmailSenderProvider(null, null);
        Map<String, String> config = new HashMap<>();
        config.put("from", "valid@example.com");
        config.put("replyTo", "invalid-replyto");

        // when
        EmailException exception = assertThrows(EmailException.class, () -> provider.validate(config));

        // then
        assertThat(exception.getMessage(), containsString("Invalid reply-to address"));
    }
}
