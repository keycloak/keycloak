package org.keycloak.services.resources.admin;

import java.util.List;
import java.util.Map;

import jakarta.ws.rs.core.MediaType;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

public class AdminConsoleAcceptTest {

    @Test
    public void wildcardAcceptKeepsJson() {
        Assertions.assertFalse(AdminConsole.prefersHtmlOverJson(List.of(MediaType.WILDCARD_TYPE)));
        Assertions.assertFalse(AdminConsole.prefersHtmlOverJson(List.of()));
    }

    @Test
    public void applicationJsonKeepsJsonEvenWhenHtmlIsAlsoAccepted() {
        Assertions.assertFalse(AdminConsole.prefersHtmlOverJson(
                List.of(MediaType.APPLICATION_JSON_TYPE, MediaType.TEXT_HTML_TYPE)));
    }

    @Test
    public void textHtmlBeforeJsonServesSpa() {
        Assertions.assertTrue(AdminConsole.prefersHtmlOverJson(
                List.of(MediaType.TEXT_HTML_TYPE, MediaType.APPLICATION_JSON_TYPE)));
    }

    @Test
    public void skipsWildcardBeforeConcreteTypes() {
        Assertions.assertFalse(AdminConsole.prefersHtmlOverJson(
                List.of(MediaType.WILDCARD_TYPE, MediaType.APPLICATION_JSON_TYPE)));
        Assertions.assertTrue(AdminConsole.prefersHtmlOverJson(
                List.of(MediaType.WILDCARD_TYPE, MediaType.TEXT_HTML_TYPE)));
    }

    @Test
    public void zeroQualityHtmlIsIgnored() {
        MediaType rejectedHtml = new MediaType("text", "html", Map.of("q", "0"));
        Assertions.assertFalse(AdminConsole.prefersHtmlOverJson(
                List.of(MediaType.WILDCARD_TYPE, rejectedHtml)));
        Assertions.assertFalse(AdminConsole.prefersHtmlOverJson(
                List.of(rejectedHtml, MediaType.APPLICATION_JSON_TYPE)));
    }

    @Test
    public void textWildcardDoesNotOverrideRejectedHtml() {
        MediaType textWildcard = new MediaType("text", "*");
        MediaType rejectedHtml = new MediaType("text", "html", Map.of("q", "0"));
        Assertions.assertFalse(AdminConsole.prefersHtmlOverJson(
                List.of(textWildcard, MediaType.APPLICATION_JSON_TYPE, rejectedHtml)));
        Assertions.assertFalse(AdminConsole.prefersHtmlOverJson(
                List.of(textWildcard, MediaType.APPLICATION_JSON_TYPE)));
    }
}
