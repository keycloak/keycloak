package org.keycloak.tests.webauthn;

import java.nio.charset.StandardCharsets;

import org.keycloak.WebAuthnConstants;
import org.keycloak.common.util.Base64Url;
import org.keycloak.common.util.SecretGenerator;
import org.keycloak.events.Errors;
import org.keycloak.models.RealmModel;
import org.keycloak.services.messages.Messages;
import org.keycloak.sessions.RootAuthenticationSessionModel;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.events.EventAssertion;
import org.keycloak.tests.utils.admin.AdminApiUtil;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.openqa.selenium.Cookie;
import org.openqa.selenium.JavascriptExecutor;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;

/**
 * Tests that some server side webauthn4j verification failures are reported with a specific,
 * localizable message key
 */
@KeycloakIntegrationTest
public class WebAuthnErrorMessagesTest extends AbstractWebAuthnVirtualTest {

    private static final String FOREIGN_ORIGIN = "https://not-the-right-origin.example.com";
    private static final String RANDOM_CHALLENGE = "opts.publicKey.challenge = new Uint8Array(32).fill(7);";

    // Registration

    @Test
    public void registrationBadChallenge() {
        registerAndExpectError("bad-challenge",
                tamperCreateOptions(RANDOM_CHALLENGE),
                Messages.WEBAUTHN_ERROR_BAD_CHALLENGE);

        assertThat(webAuthnErrorPage.getError(), containsString("Passkey challenge mismatch or expired."));
    }

    @Test
    public void registrationBadOrigin() {
        registerAndExpectError("bad-origin",
                tamperClientDataOrigin("register", FOREIGN_ORIGIN),
                Messages.WEBAUTHN_ERROR_BAD_ORIGIN);
    }

    @Test
    public void registrationUserNotVerified() {
        managedRealm.updateWithCleanup(r -> r.webAuthn(false, builder ->
                builder.userVerificationRequirement("required")
        ));

        registerAndExpectError("user-not-verified",
                tamperCreateOptions(
                        "opts.publicKey.authenticatorSelection = opts.publicKey.authenticatorSelection || {};" +
                                "opts.publicKey.authenticatorSelection.userVerification = 'discouraged';"),
                Messages.WEBAUTHN_ERROR_USER_NOT_VERIFIED);
    }

    @Test
    public void registrationUnmappedErrorFallsBackToGenericKey() {
        managedRealm.updateWithCleanup(r -> r.webAuthn(false, builder ->
                builder.attestationConveyancePreference("direct")
        ));

        registerAndExpectError("unmapped",
                tamperCreateOptions("opts.publicKey.attestation = 'none';"),
                Messages.WEBAUTHN_ERROR_REGISTRATION);
    }

    @Test
    public void registrationMissingChallengeNote() {
        String username = "error-missing-challenge-note";
        oAuthClient.openRegistrationForm();
        registerPage.assertCurrent();
        registerPage.register("firstName", "lastName", username + "@email", username, PASSWORD);

        webAuthnRegisterPage.assertCurrent();
        String userId = AdminApiUtil.findUserByUsername(managedRealm.admin(), username).getId();
        managedRealm.cleanup().add(r -> r.users().get(userId).remove());

        // Simulate a duplicate/concurrent submit that already consumed the challenge note
        removeChallengeNoteFromAuthenticationSession();

        events.clear();
        webAuthnRegisterPage.clickRegister();

        if (webAuthnRegisterPage.isRegisterAlertPresent()) {
            webAuthnRegisterPage.registerWebAuthnCredential(SecretGenerator.getInstance().randomString(24));
        }

        webAuthnErrorPage.assertCurrent();
        assertErrorEvent(WebAuthnConstants.REG_ERR_LABEL, Messages.WEBAUTHN_ERROR_REGISTRATION, Errors.INVALID_REGISTRATION);
        Assertions.assertTrue(managedRealm.admin().users().get(userId).credentials().stream()
                        .noneMatch(c -> getCredentialType().equals(c.getType())),
                "No credential should be created when the challenge note is missing");
    }

    // Authentication

    @Test
    public void authenticationBadChallenge() {
        String username = registerUserWithPasskey("auth-bad-challenge");

        loginAndExpectError(username,
                tamperGetOptions(RANDOM_CHALLENGE),
                Messages.WEBAUTHN_ERROR_BAD_CHALLENGE);
    }

    @Test
    public void authenticationBadOrigin() {
        String username = registerUserWithPasskey("auth-bad-origin");

        loginAndExpectError(username,
                tamperClientDataOrigin("webauth", FOREIGN_ORIGIN),
                Messages.WEBAUTHN_ERROR_BAD_ORIGIN);
    }

    @Test
    public void authenticationBadRpId() {
        String username = registerUserWithPasskey("auth-bad-rpid");

        loginAndExpectError(username,
                tamperBytes("authenticatorData", "bytes[0] ^= 0xFF;"),
                Messages.WEBAUTHN_ERROR_BAD_RPID);
    }

    @Test
    public void authenticationUserNotPresent() {
        String username = registerUserWithPasskey("auth-user-not-present");

        loginAndExpectError(username,
                tamperBytes("authenticatorData", "bytes[32] &= 0xFE;"),
                Messages.WEBAUTHN_ERROR_USER_NOT_PRESENT);
    }

    @Test
    public void authenticationUserNotVerified() {
        String username = registerUserWithPasskey("auth-user-not-verified");

        managedRealm.updateWithCleanup(r -> r.webAuthn(false, builder ->
                builder.userVerificationRequirement("required")
        ));

        loginAndExpectError(username,
                tamperGetOptions("opts.publicKey.userVerification = 'discouraged';"),
                Messages.WEBAUTHN_ERROR_USER_NOT_VERIFIED);
    }

    @Test
    public void authenticationBadSignature() {
        String username = registerUserWithPasskey("auth-bad-signature");

        loginAndExpectError(username,
                tamperBytes("signature", "bytes[bytes.length - 1] ^= 0xFF;"),
                Messages.WEBAUTHN_ERROR_BAD_SIGNATURE);

        assertThat(webAuthnErrorPage.getError(), containsString("Passkey signature verification failed."));
    }

    @Test
    public void authenticationMissingChallengeNote() {
        String username = registerUserWithPasskey("auth-missing-challenge-note");

        oAuthClient.openLoginForm();
        loginPage.assertCurrent();
        loginPage.fillLogin(username, PASSWORD);
        loginPage.submit();

        webAuthnLoginPage.assertCurrent();

        // Simulate a duplicate/concurrent submit that already consumed the challenge note
        removeChallengeNoteFromAuthenticationSession();

        events.clear();
        webAuthnLoginPage.clickAuthenticate();

        webAuthnErrorPage.assertCurrent();
        assertErrorEvent(WebAuthnConstants.AUTH_ERR_LABEL, Messages.WEBAUTHN_ERROR_API_GET, Errors.INVALID_USER_CREDENTIALS);
    }

    /**
     * Removes the WebAuthn challenge note from the browser's authentication session on the
     * server, as a duplicate/concurrent submit that already consumed it would.
     */
    private void removeChallengeNoteFromAuthenticationSession() {
        Cookie cookie = driver.driver().manage().getCookieNamed("AUTH_SESSION_ID");
        Assertions.assertNotNull(cookie, "AUTH_SESSION_ID cookie should be present");
        // Cookie value is the base64url-encoded signed root session id, optionally suffixed
        // with a cluster route after a dot
        String encoded = cookie.getValue().split("\\.")[0];
        String decoded = new String(Base64Url.decode(encoded), StandardCharsets.UTF_8);
        String rootSessionId = decoded.substring(0, decoded.lastIndexOf('.'));

        runOnServer.run(session -> {
            RealmModel realm = session.getContext().getRealm();
            RootAuthenticationSessionModel root = session.authenticationSessions()
                    .getRootAuthenticationSession(realm, rootSessionId);
            Assertions.assertNotNull(root, "Root authentication session should exist");
            root.getAuthenticationSessions().values()
                    .forEach(authSession -> authSession.removeAuthNote(WebAuthnConstants.AUTH_CHALLENGE_NOTE));
        });
    }

    private void registerAndExpectError(String testId, String tamperScript, String expectedMessageKey) {
        String username = "error-" + testId;
        String email = "error-" + testId + "@email";

        oAuthClient.openRegistrationForm();
        registerPage.assertCurrent();
        registerPage.register("firstName", "lastName", email, username, PASSWORD);

        webAuthnRegisterPage.assertCurrent();

        if (tamperScript != null) {
            ((JavascriptExecutor) driver.driver()).executeScript(tamperScript);
        }

        events.clear();
        webAuthnRegisterPage.clickRegister();

        if (webAuthnRegisterPage.isRegisterAlertPresent()) {
            webAuthnRegisterPage.registerWebAuthnCredential(SecretGenerator.getInstance().randomString(24));
        }

        webAuthnErrorPage.assertCurrent();
        assertErrorEvent(WebAuthnConstants.REG_ERR_LABEL, expectedMessageKey, Errors.INVALID_REGISTRATION);
    }

    private String registerUserWithPasskey(String username) {
        registerUser(username, PASSWORD, username + "@email",
                SecretGenerator.getInstance().randomString(24), true);

        Assertions.assertTrue(oAuthClient.parseLoginResponse().isSuccess());
        logout();

        return username;
    }

    private void loginAndExpectError(String username, String tamperScript, String expectedMessageKey) {
        oAuthClient.openLoginForm();
        loginPage.assertCurrent();
        loginPage.fillLogin(username, PASSWORD);
        loginPage.submit();

        webAuthnLoginPage.assertCurrent();

        if (tamperScript != null) {
            ((JavascriptExecutor) driver.driver()).executeScript(tamperScript);
        }

        events.clear();
        webAuthnLoginPage.clickAuthenticate();

        webAuthnErrorPage.assertCurrent();
        assertErrorEvent(WebAuthnConstants.AUTH_ERR_LABEL, expectedMessageKey, Errors.INVALID_USER_CREDENTIALS);
    }

    private void assertErrorEvent(String errorLabel, String expectedMessageKey, String expectedError) {
        EventAssertion.assertError(events.poll())
                .error(expectedError)
                .details(errorLabel, expectedMessageKey);
    }

    // JS tampering

    private static final String BASE64URL_HELPERS =
            "window.kcToBytes = function(value) {" +
                    "  const raw = atob(value.replace(/-/g, '+').replace(/_/g, '/'));" +
                    "  const bytes = new Uint8Array(raw.length);" +
                    "  for (let i = 0; i < raw.length; i++) bytes[i] = raw.charCodeAt(i);" +
                    "  return bytes;" +
                    "};" +
                    "window.kcToBase64Url = function(bytes) {" +
                    "  let raw = '';" +
                    "  for (let i = 0; i < bytes.length; i++) raw += String.fromCharCode(bytes[i]);" +
                    "  return btoa(raw).replace(/\\+/g, '-').replace(/\\//g, '_').replace(/=+$/, '');" +
                    "};";

    private static String tamperCreateOptions(String body) {
        return "const origCreate = navigator.credentials.create.bind(navigator.credentials);" +
                "navigator.credentials.create = function(opts) {" +
                "  " + body +
                "  return origCreate(opts);" +
                "};";
    }

    private static String tamperGetOptions(String body) {
        return "const origGet = navigator.credentials.get.bind(navigator.credentials);" +
                "navigator.credentials.get = function(opts) {" +
                "  " + body +
                "  return origGet(opts);" +
                "};";
    }

    /**
     * Rewrites a base64url encoded byte field just before the assertion form is submitted.
     */
    private static String tamperBytes(String fieldId, String mutation) {
        return BASE64URL_HELPERS +
                "document.getElementById('webauth').addEventListener('submit', function() {" +
                "  const field = document.getElementById('" + fieldId + "');" +
                "  const bytes = window.kcToBytes(field.value);" +
                "  " + mutation +
                "  field.value = window.kcToBase64Url(bytes);" +
                "});";
    }

    /**
     * Rewrites the origin inside clientDataJSON just before the given form is submitted.
     */
    private static String tamperClientDataOrigin(String formId, String origin) {
        return BASE64URL_HELPERS +
                "document.getElementById('" + formId + "').addEventListener('submit', function() {" +
                "  const field = document.getElementById('clientDataJSON');" +
                "  const clientData = JSON.parse(new TextDecoder().decode(window.kcToBytes(field.value)));" +
                "  clientData.origin = '" + origin + "';" +
                "  field.value = window.kcToBase64Url(new TextEncoder().encode(JSON.stringify(clientData)));" +
                "});";
    }
}
