package org.keycloak.email;

import java.util.HashMap;
import java.util.Map;
import java.util.Properties;

import org.junit.jupiter.api.Test;

import static org.keycloak.email.EmailSenderProvider.CONFIG_ALLOW_UTF8;

import static org.hamcrest.CoreMatchers.containsString;
import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

class DefaultEmailSenderProviderTest {

    @Test
    void testEmailTimeoutPropertiesDefaults() throws EmailException {
        // given
        DefaultEmailSenderProvider defaultEmailSenderProvider = new DefaultEmailSenderProvider(null, null, false);
        String from = "test@keycloak.com";

        Map<String, String> config = new HashMap<>();

        // when
        Properties properties = defaultEmailSenderProvider.buildEmailProperties(config, from);

        // then
        assertThat(properties.getProperty("mail.smtp.timeout"), is("10000"));
        assertThat(properties.getProperty("mail.smtp.connectiontimeout"), is("10000"));
        assertThat(properties.getProperty("mail.smtp.writetimeout"), is("10000"));
    }

    @Test
    void testEmailTimeoutPropertiesFromConfig() throws EmailException {
        // given
        DefaultEmailSenderProvider defaultEmailSenderProvider = new DefaultEmailSenderProvider(null, null, false);
        String from = "test@keycloak.com";

        Map<String, String> config = Map.of("timeout", "20000", "connectionTimeout", "30000", "writeTimeout", "40000");

        // when
        Properties properties = defaultEmailSenderProvider.buildEmailProperties(config, from);

        // then
        assertThat(properties.getProperty("mail.smtp.timeout"), is("20000"));
        assertThat(properties.getProperty("mail.smtp.connectiontimeout"), is("30000"));
        assertThat(properties.getProperty("mail.smtp.writetimeout"), is("40000"));
    }

    @Test
    void testValidateWithInvalidFromAddressThrowsException() {
        // given
        DefaultEmailSenderProvider provider = new DefaultEmailSenderProvider(null, null, false);
        Map<String, String> config = Map.of("from", "invalid-email");

        // when
        EmailException exception = assertThrows(EmailException.class, () -> provider.validate(config));

        // then
        assertThat(exception.getMessage(), containsString("Invalid sender address"));
    }

    @Test
    void testValidateWithInvalidReplyToAddressThrowsException() {
        // given
        DefaultEmailSenderProvider provider = new DefaultEmailSenderProvider(null, null, false);
        Map<String, String> config = Map.of("from", "valid@example.com", "replyTo", "invalid-replyto");

        // when
        EmailException exception = assertThrows(EmailException.class, () -> provider.validate(config));

        // then
        assertThat(exception.getMessage(), containsString("Invalid reply-to address"));
    }

    @Test
    void testValidateWithLossyDomainConversionExplainsRemedy() {
        DefaultEmailSenderProvider provider = new DefaultEmailSenderProvider(null, null, true);
        Map<String, String> config = Map.of("from", "sender@straße.de");

        EmailException exception = assertThrows(EmailException.class, () -> provider.validate(config));

        assertThat(exception.getMessage(), containsString("cannot be safely converted to ASCII"));
        assertThat(exception.getMessage(), containsString("SMTPUTF8-capable server"));
    }

    @Test
    void testValidateRejectsUnicodeDomainByDefault() {
        DefaultEmailSenderProvider provider = new DefaultEmailSenderProvider(null, null);
        Map<String, String> config = Map.of("from", "sender@bücher.de");

        EmailException exception = assertThrows(EmailException.class, () -> provider.validate(config));

        assertThat(exception.getMessage(), containsString("contains non-ASCII characters"));
        assertThat(exception.getMessage(), containsString("SMTPUTF8-capable server"));
    }

    @Test
    void testValidateAllowsUnicodeDomainWhenUTF8Enabled() {
        DefaultEmailSenderProvider provider = new DefaultEmailSenderProvider(null, null);
        Map<String, String> config = Map.of("from", "sender@bücher.de", CONFIG_ALLOW_UTF8, "true");

        assertDoesNotThrow(() -> provider.validate(config));
    }

    @Test
    void testValidateAllowsLegacyDomainConversionWhenEnabled() {
        DefaultEmailSenderProvider provider = new DefaultEmailSenderProvider(null, null, true);
        Map<String, String> config = Map.of("from", "sender@Bücher.de");

        assertDoesNotThrow(() -> provider.validate(config));
    }

    @Test
    void testValidateAllowsAsciiPunycodeDomainByDefault() {
        DefaultEmailSenderProvider provider = new DefaultEmailSenderProvider(null, null);
        Map<String, String> config = Map.of("from", "sender@xn--bcher-kva.de");

        assertDoesNotThrow(() -> provider.validate(config));
    }
}
