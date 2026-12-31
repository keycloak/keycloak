package org.keycloak.email;

import java.util.HashMap;
import java.util.Map;
import java.util.Properties;

import org.keycloak.utils.ScopeUtil;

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
        DefaultEmailSenderProvider defaultEmailSenderProvider = new DefaultEmailSenderProvider(null, null);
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
        DefaultEmailSenderProvider defaultEmailSenderProvider = new DefaultEmailSenderProvider(null, null);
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
        DefaultEmailSenderProvider provider = new DefaultEmailSenderProvider(null, null);
        Map<String, String> config = Map.of("from", "invalid-email");

        // when
        EmailException exception = assertThrows(EmailException.class, () -> provider.validate(config));

        // then
        assertThat(exception.getMessage(), containsString("Invalid sender address"));
    }

    @Test
    void testValidateWithInvalidReplyToAddressThrowsException() {
        // given
        DefaultEmailSenderProvider provider = new DefaultEmailSenderProvider(null, null);
        Map<String, String> config = Map.of("from", "valid@example.com", "replyTo", "invalid-replyto");

        // when
        EmailException exception = assertThrows(EmailException.class, () -> provider.validate(config));

        // then
        assertThat(exception.getMessage(), containsString("Invalid reply-to address"));
    }

    @Test
    void testValidateRejectsUnicodeLocalPartByDefault() {
        DefaultEmailSenderProvider provider = new DefaultEmailSenderProvider(null, null);
        Map<String, String> config = Map.of("from", "sënder@example.com");

        EmailException exception = assertThrows(EmailException.class, () -> provider.validate(config));

        assertThat(exception.getMessage(), containsString("UTF-8 characters in the local part"));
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
    void testLegacyOptionCannotEnableDomainConversion() {
        DefaultEmailSenderProviderFactory factory = new DefaultEmailSenderProviderFactory();
        factory.init(ScopeUtil.createScope(Map.of("allowLegacyIdnConversion", "true")));
        EmailSenderProvider provider = factory.create(null);

        EmailException exception = assertThrows(EmailException.class, () -> provider.validate(Map.of("from", "sender@bücher.de")));

        assertThat(exception.getMessage(), containsString("contains non-ASCII characters"));
    }

    @Test
    void testUtf8EnvelopeSenderPreservesUnicodeDomain() throws EmailException {
        DefaultEmailSenderProvider provider = new DefaultEmailSenderProvider(null, null);
        String envelopeFrom = "sender@straße.de";
        Map<String, String> config = Map.of("envelopeFrom", envelopeFrom, CONFIG_ALLOW_UTF8, "true");

        Properties properties = provider.buildEmailProperties(config, "sender@example.com");

        assertThat(properties.getProperty("mail.smtp.from"), is(envelopeFrom));
    }

    @Test
    void testValidateAllowsAsciiPunycodeDomainByDefault() {
        DefaultEmailSenderProvider provider = new DefaultEmailSenderProvider(null, null);
        Map<String, String> config = Map.of("from", "sender@xn--bcher-kva.de");

        assertDoesNotThrow(() -> provider.validate(config));
    }
}
