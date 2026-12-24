package org.keycloak.tests.forms;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.HashMap;
import java.util.Map;

import org.keycloak.representations.idm.RealmRepresentation;
import org.keycloak.testframework.annotations.InjectRealm;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.mail.MailServer;
import org.keycloak.testframework.mail.annotations.InjectMailServer;
import org.keycloak.testframework.oauth.OAuthClient;
import org.keycloak.testframework.oauth.annotations.InjectOAuthClient;
import org.keycloak.testframework.realm.ManagedRealm;
import org.keycloak.testframework.realm.RealmBuilder;
import org.keycloak.testframework.realm.RealmConfig;
import org.keycloak.testframework.ui.annotations.InjectPage;
import org.keycloak.testframework.ui.annotations.InjectWebDriver;
import org.keycloak.testframework.ui.page.LoginPage;
import org.keycloak.testframework.ui.page.RegisterPage;
import org.keycloak.testframework.ui.page.VerifyEmailPage;
import org.keycloak.testframework.ui.webdriver.BrowserType;
import org.keycloak.testframework.ui.webdriver.ManagedWebDriver;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.openqa.selenium.By;
import org.openqa.selenium.JavascriptExecutor;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.arrayWithSize;

/**
 * Double clicking the submit button of a login form must send the form once. A second POST carries the session code
 * that the first one already used, and ends on "Page has expired".
 */
@KeycloakIntegrationTest
public class RegisterDoubleSubmitTest {

    // The verification email is sent while the registration POST is processed. Delaying the SMTP server keeps that
    // POST in flight when the second submit lands, as in a real double click on a slow server.
    private static final long SMTP_DELAY_MILLIS = 2000;
    private static final long SECOND_SUBMIT_DELAY_MILLIS = 500;

    @InjectRealm(config = RegisterDoubleSubmitRealmConfig.class)
    ManagedRealm realm;

    @InjectMailServer
    MailServer mailServer;

    @InjectWebDriver
    ManagedWebDriver driver;

    @InjectOAuthClient
    OAuthClient oauth;

    @InjectPage
    LoginPage loginPage;

    @InjectPage
    RegisterPage registerPage;

    @InjectPage
    VerifyEmailPage verifyEmailPage;

    @Test
    public void doubleClickOnRegisterSubmitsOnce() throws IOException {
        Assumptions.assumeFalse(driver.getBrowserType().equals(BrowserType.HTML_UNIT)); // HtmlUnit does not run the JavaScript modules of the login theme

        Map<String, String> smtpServer = realm.admin().toRepresentation().getSmtpServer();

        try (SlowSmtpRelay relay = new SlowSmtpRelay(smtpServer.get("host"), Integer.parseInt(smtpServer.get("port")), SMTP_DELAY_MILLIS)) {
            realm.updateWithCleanup(r -> {
                RealmRepresentation rep = r.build();
                Map<String, String> slowSmtpServer = new HashMap<>(smtpServer);
                slowSmtpServer.put("host", relay.getHost());
                slowSmtpServer.put("port", Integer.toString(relay.getPort()));
                rep.setSmtpServer(slowSmtpServer);
                return RealmBuilder.update(rep);
            });

            oauth.openLoginForm();
            loginPage.clickRegister();
            registerPage.assertCurrent();

            driver.findElement(By.name("firstName")).sendKeys("firstName");
            driver.findElement(By.name("lastName")).sendKeys("lastName");
            driver.findElement(By.name("email")).sendKeys("double-submit@email");
            driver.findElement(By.name("username")).sendKeys("double-submit");

            // Both submits run in the page, so WebDriver does not wait for the first navigation before the second one.
            // The second one uses requestSubmit() because by then the button is disabled and a click would not submit,
            // so this exercises the cancellation of a repeated submit (a second Enter press, for example).
            ((JavascriptExecutor) driver.driver()).executeScript(
                    "const button = document.querySelector('[type=submit]');" +
                    "button.click();" +
                    "setTimeout(() => button.form.requestSubmit(), arguments[0]);", SECOND_SUBMIT_DELAY_MILLIS);

            // The first POST registers the user and asks to verify the email; a second POST would end on "Page has expired"
            verifyEmailPage.assertCurrent();
            assertThat(mailServer.getReceivedMessages(), arrayWithSize(1));
        }
    }

    public static class RegisterDoubleSubmitRealmConfig implements RealmConfig {

        @Override
        public RealmBuilder configure(RealmBuilder realm) {
            return realm.registrationAllowed(true).verifyEmail(true);
        }
    }

    /**
     * Relays SMTP connections to the test mail server, after a delay.
     */
    private static final class SlowSmtpRelay implements AutoCloseable {

        private final ServerSocket serverSocket;

        SlowSmtpRelay(String targetHost, int targetPort, long delayMillis) throws IOException {
            serverSocket = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
            Thread.startVirtualThread(() -> {
                try {
                    while (true) {
                        Socket client = serverSocket.accept();
                        Thread.startVirtualThread(() -> relay(client, targetHost, targetPort, delayMillis));
                    }
                } catch (IOException e) {
                    // closed
                }
            });
        }

        String getHost() {
            return serverSocket.getInetAddress().getHostAddress();
        }

        int getPort() {
            return serverSocket.getLocalPort();
        }

        private static void relay(Socket client, String targetHost, int targetPort, long delayMillis) {
            try (client) {
                Thread.sleep(delayMillis);
                try (Socket target = new Socket(targetHost, targetPort)) {
                    Thread.startVirtualThread(() -> transfer(client, target));
                    transfer(target, client);
                }
            } catch (IOException | InterruptedException e) {
                // connection closed
            }
        }

        private static void transfer(Socket from, Socket to) {
            try {
                from.getInputStream().transferTo(to.getOutputStream());
            } catch (IOException e) {
                // connection closed
            }
        }

        @Override
        public void close() throws IOException {
            serverSocket.close();
        }
    }
}
