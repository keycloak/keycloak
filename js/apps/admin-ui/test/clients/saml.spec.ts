import { expect, test } from "@playwright/test";
import { v4 as uuid } from "uuid";
import adminClient from "../utils/AdminClient.ts";
import { switchOff, switchOn } from "../utils/form.ts";
import { login } from "../utils/login.ts";
import { assertNotificationMessage } from "../utils/masthead.ts";
import { assertModalTitle, cancelModal, confirmModal } from "../utils/modal.ts";
import { goToClients, goToRealm } from "../utils/sidebar.ts";
import { clickTableRowItem } from "../utils/table.ts";
import { goToAdvancedTab, revertFineGrain, saveFineGrain } from "./advanced.ts";
import {
  assertCertificates,
  assertEncryptionAlgorithm,
  assertEncryptionKeyAlgorithm,
  assertEncryptionDigestMethod,
  assertEncryptionMaskGenerationFunction,
  assertEncryptionAlgorithmInputVisible,
  assertEncryptionKeyAlgorithmInputVisible,
  assertEncryptionDigestMethodInputVisible,
  assertEncryptionMaskGenerationFunctionInputVisible,
  assertNameIdFormatDropdown,
  assertSamlClientDetails,
  assertTermsOfServiceUrl,
  clickClientSignature,
  clickEncryptionAssertions,
  clickOffEncryptionAssertions,
  importCertificate,
  clickPostBinding,
  goToClientSettingsTab,
  goToKeysTab,
  saveSamlSettings,
  selectEncryptionAlgorithmInput,
  selectEncryptionKeyAlgorithmInput,
  selectEncryptionDigestMethodInput,
  selectEncryptionMaskGenerationFunctionInput,
  setTermsOfServiceUrl,
} from "./saml.ts";

test.describe.serial("Fine Grain SAML Endpoint Configuration", () => {
  const realmName = `saml-advanced-tab-${uuid()}`;
  const clientName = `saml-advanced-tab-${uuid()}`;

  test.beforeAll(async () => {
    await adminClient.createRealm(realmName);
    await adminClient.createClient({
      protocol: "saml",
      clientId: clientName,
      publicClient: false,
      realm: realmName,
    });
  });

  test.afterAll(() => adminClient.deleteRealm(realmName));

  test.beforeEach(async ({ page }) => {
    await login(page);
    await goToRealm(page, realmName);
    await goToClients(page);
    await clickTableRowItem(page, clientName);
    await goToAdvancedTab(page);
  });

  test("should set Terms of service URL", async ({ page }) => {
    const termsOfServiceUrl = "http://some.url/terms-of-service.html";

    // Set and save URL
    await setTermsOfServiceUrl(page, termsOfServiceUrl);
    await saveFineGrain(page);
    await assertNotificationMessage(page, "Client successfully updated");

    // Try to set different URL but revert
    await setTermsOfServiceUrl(page, "http://not.saveing.this/");
    await revertFineGrain(page);

    // Verify original URL remains
    await assertTermsOfServiceUrl(page, termsOfServiceUrl);
  });

  test("should show error for invalid terms of service URL", async ({
    page,
  }) => {
    await setTermsOfServiceUrl(page, "not a url");
    await saveFineGrain(page);
    await assertNotificationMessage(
      page,
      "Client could not be updated: invalid_inputTerms of service URL is not a valid URL",
    );
  });
});

test.describe.serial("Clients SAML tests", () => {
  const realmName = `saml-settings-${uuid()}`;
  let clientId: string | undefined;

  const getClientId = () => {
    if (!clientId) {
      throw new Error("SAML client for test was not initialized");
    }
    return clientId;
  };

  test.beforeAll(() => adminClient.createRealm(realmName));

  test.afterAll(() => adminClient.deleteRealm(realmName));

  test.beforeEach(async ({ page }) => {
    clientId = `saml-settings-${uuid()}`;
    await adminClient.createClient({
      protocol: "saml",
      clientId,
      realm: realmName,
    });

    await login(page);
    await goToRealm(page, realmName);
    await goToClients(page);
    await clickTableRowItem(page, getClientId());
  });

  test.afterEach(async () => {
    const currentClientId = clientId;
    clientId = undefined;
    if (currentClientId) {
      await adminClient.deleteClient(currentClientId, realmName);
    }
  });

  test("should display the saml sections on details screen", async ({
    page,
  }) => {
    await assertSamlClientDetails(page);
  });

  test("should save force name id format", async ({ page }) => {
    await clickPostBinding(page);
    await saveSamlSettings(page);
    await assertNotificationMessage(page, "Client successfully updated");
  });

  test("should not disable signature when cancel", async ({ page }) => {
    await goToKeysTab(page);
    await clickClientSignature(page);
    await assertModalTitle(page, 'Disable "Client signature required"');
    await cancelModal(page);
    await expect(page.getByTestId("clientSignature")).toBeChecked();
  });

  test("should disable client signature", async ({ page }) => {
    await goToKeysTab(page);
    await clickClientSignature(page);
    await assertModalTitle(page, 'Disable "Client signature required"');
    await confirmModal(page);
    await assertNotificationMessage(page, "Client successfully updated");
    await page.reload();
    await goToKeysTab(page);
    await expect(page.getByTestId("clientSignature")).not.toBeChecked();
  });

  test("should import the first signing certificate", async ({ page }) => {
    await goToKeysTab(page);
    await expect(page.getByTestId("clientSignature")).toBeChecked();
    await page.getByRole("button", { name: "Import key" }).click();
    await importCertificate(page);
    const certificateUpload = page.waitForResponse(
      (response) =>
        response.url().includes("/upload-certificate") && response.ok(),
    );
    await confirmModal(page);
    await certificateUpload;
    await assertCertificates(page, 1);
  });

  test("should retry enabling after the certificate was imported", async ({
    page,
  }) => {
    await goToKeysTab(page);
    await clickEncryptionAssertions(page);
    await importCertificate(page);

    const client = await adminClient.getClient(getClientId(), realmName);
    let updateAttempts = 0;
    let certificateUploads = 0;
    page.on("request", (request) => {
      if (request.url().includes("/upload-certificate")) {
        certificateUploads++;
      }
    });
    await page.route(`**/clients/${client!.id}`, async (route) => {
      if (route.request().method() === "PUT" && updateAttempts++ === 0) {
        await route.fulfill({
          status: 500,
          contentType: "application/json",
          body: JSON.stringify({ error: "Simulated client update failure" }),
        });
      } else {
        await route.continue();
      }
    });

    const certificateUpload = page.waitForResponse(
      (response) =>
        response.url().includes("/upload-certificate") && response.ok(),
    );
    const failedClientUpdate = page.waitForResponse(
      (response) =>
        response.url().endsWith(`/clients/${client!.id}`) &&
        response.request().method() === "PUT" &&
        response.status() === 500,
    );
    await confirmModal(page);
    await Promise.all([certificateUpload, failedClientUpdate]);

    await expect(
      page.getByText(
        "The certificate is stored. If saving the setting fails, select Confirm again to retry without uploading the certificate again.",
      ),
    ).toBeVisible();

    const successfulClientUpdate = page.waitForResponse(
      (response) =>
        response.url().endsWith(`/clients/${client!.id}`) &&
        response.request().method() === "PUT" &&
        response.ok(),
    );
    await confirmModal(page);
    await successfulClientUpdate;
    await expect(page.getByTestId("confirm")).toHaveCount(0);
    expect(certificateUploads).toBe(1);
    await page.unroute(`**/clients/${client!.id}`);
  });

  test("should re-enable encryption with the existing certificate", async ({
    page,
  }) => {
    await goToKeysTab(page);
    const client = await adminClient.getClient(getClientId(), realmName);
    let certificateUploads = 0;
    page.on("request", (request) => {
      if (request.url().includes("/upload-certificate")) {
        certificateUploads++;
      }
    });

    await clickEncryptionAssertions(page);
    await importCertificate(page);
    const firstUpload = page.waitForResponse(
      (response) =>
        response.url().includes("/upload-certificate") && response.ok(),
    );
    const firstEnable = page.waitForResponse(
      (response) =>
        response.url().endsWith(`/clients/${client!.id}`) &&
        response.request().method() === "PUT" &&
        response.ok(),
    );
    await confirmModal(page);
    await Promise.all([firstUpload, firstEnable]);

    await clickOffEncryptionAssertions(page);
    const disable = page.waitForResponse(
      (response) =>
        response.url().endsWith(`/clients/${client!.id}`) &&
        response.request().method() === "PUT" &&
        response.ok(),
    );
    await confirmModal(page);
    await disable;

    await clickEncryptionAssertions(page);
    const reEnable = page.waitForResponse(
      (response) =>
        response.url().endsWith(`/clients/${client!.id}`) &&
        response.request().method() === "PUT" &&
        response.ok(),
    );
    await confirmModal(page);
    await reEnable;

    expect(certificateUploads).toBe(1);
    await page.reload();
    await goToKeysTab(page);
    await expect(page.getByTestId("encryptAssertions")).toBeChecked();
    await assertCertificates(page, 1);
  });

  test("should keep the import dialog open while the upload is pending", async ({
    page,
  }) => {
    await goToKeysTab(page);
    await page.getByRole("button", { name: "Import key" }).click();
    await importCertificate(page);

    let uploadStartedResolve!: () => void;
    const uploadStarted = new Promise<void>((resolve) => {
      uploadStartedResolve = resolve;
    });
    let continueUploadResolve!: () => void;
    const continueUpload = new Promise<void>((resolve) => {
      continueUploadResolve = resolve;
    });
    await page.route("**/upload-certificate", async (route) => {
      uploadStartedResolve();
      await continueUpload;
      await route.continue();
    });

    const submit = page.getByTestId("confirm").click();
    await uploadStarted;
    await expect(page.getByTestId("confirm")).toBeDisabled();
    await expect(page.getByTestId("cancel")).toBeDisabled();
    await page.keyboard.press("Escape");
    await expect(page.getByTestId("cancel")).toBeVisible();

    continueUploadResolve();
    await submit;
    await expect(page.getByTestId("confirm")).toHaveCount(0);
    await page.unroute("**/upload-certificate");
  });

  test("should enable Encryption keys config", async ({ page }) => {
    // Multi-step keys/settings round-trip + generate API; default 30s is too tight in CI.
    test.setTimeout(90_000);

    // enable encryption on keys tab
    await goToKeysTab(page);
    await clickEncryptionAssertions(page);
    await importCertificate(page);
    const certificateUpload = page.waitForResponse(
      (response) =>
        response.url().includes("/upload-certificate") && response.ok(),
    );
    await confirmModal(page);
    await certificateUpload;
    // Completing the dialog also saves the updated client configuration.
    await assertNotificationMessage(page, "Client successfully updated");
    // The test imports an encryption certificate; the default signing setting has none.
    await assertCertificates(page, 1);
    const previousCertificate = await page
      .getByTestId("certificate")
      .inputValue();

    // assert encryption algorithms can be modified
    await goToClientSettingsTab(page);
    await assertEncryptionAlgorithm(page, "Choose...");
    await assertEncryptionKeyAlgorithm(page, "Choose...");
    await assertEncryptionDigestMethodInputVisible(page, false);
    await assertEncryptionMaskGenerationFunctionInputVisible(page, false);
    await selectEncryptionAlgorithmInput(page, "AES_256_GCM");
    await selectEncryptionKeyAlgorithmInput(page, "RSA-OAEP-11");
    await assertEncryptionDigestMethod(page, "Choose...");
    await assertEncryptionMaskGenerationFunction(page, "Choose...");
    await selectEncryptionDigestMethodInput(page, "SHA-256");
    await selectEncryptionMaskGenerationFunctionInput(page, "mgf1sha256");
    await selectEncryptionKeyAlgorithmInput(page, "RSA1_5");
    await assertEncryptionDigestMethodInputVisible(page, false);
    await assertEncryptionMaskGenerationFunctionInputVisible(page, false);
    await selectEncryptionKeyAlgorithmInput(page, "RSA-OAEP-11");
    await assertEncryptionDigestMethod(page, "Choose...");
    await assertEncryptionMaskGenerationFunction(page, "Choose...");
    await selectEncryptionDigestMethodInput(page, "SHA-256");
    await selectEncryptionMaskGenerationFunctionInput(page, "mgf1sha256");

    // disable encryption and check encryption algorithms are hidden
    await goToKeysTab(page);
    await clickOffEncryptionAssertions(page);
    await confirmModal(page);
    await goToClientSettingsTab(page);
    await assertEncryptionAlgorithmInputVisible(page, false);
    await assertEncryptionKeyAlgorithmInputVisible(page, false);
    await assertEncryptionDigestMethodInputVisible(page, false);
    await assertEncryptionMaskGenerationFunctionInputVisible(page, false);

    // enable encryption again and check algorithms are empty/default
    await goToKeysTab(page);
    await clickEncryptionAssertions(page);
    await importCertificate(
      page,
      "../../../../../testsuite/integration-arquillian/tests/base/src/test/resources/client-auth-test/intermediate-ca.crt",
    );
    const replacementUpload = page.waitForResponse(
      (response) =>
        response.url().includes("/upload-certificate") && response.ok(),
    );
    const clientUpdate = page.waitForResponse((response) => {
      const request = response.request();
      if (
        request.method() !== "PUT" ||
        !response.url().includes("/clients/") ||
        response.url().includes("/certificates/") ||
        !response.ok()
      ) {
        return false;
      }
      const payload = request.postDataJSON() as {
        attributes?: Record<string, string>;
      } | null;
      return payload?.attributes?.["saml.encrypt"] === "true";
    });
    await confirmModal(page);
    await Promise.all([replacementUpload, clientUpdate]);
    await page.reload();
    await goToKeysTab(page);
    await expect(page.getByTestId("certificate")).not.toHaveValue(
      previousCertificate,
    );
    await goToClientSettingsTab(page);
    await assertEncryptionAlgorithm(page, "Choose...");
    await assertEncryptionKeyAlgorithm(page, "Choose...");
    await assertEncryptionDigestMethodInputVisible(page, false);
    await assertEncryptionMaskGenerationFunctionInputVisible(page, false);
  });

  test("should preserve a certificate imported from the keys section", async ({
    page,
  }) => {
    const client = await adminClient.getClient(getClientId(), realmName);
    await adminClient.updateClient(
      getClientId(),
      {
        attributes: {
          ...client?.attributes,
          "saml.encryption.public.key": "stale-public-key",
          "saml.encryption.kid": "stale-kid",
        },
      },
      realmName,
    );
    await page.reload();
    await goToKeysTab(page);
    await clickEncryptionAssertions(page);
    await importCertificate(page);
    const initialUpload = page.waitForResponse(
      (response) =>
        response.url().includes("/upload-certificate") && response.ok(),
    );
    const initialUpdate = page.waitForResponse(
      (response) =>
        response.request().method() === "PUT" &&
        response.url().includes("/clients/") &&
        !response.url().includes("/certificates/") &&
        response.ok(),
    );
    await confirmModal(page);
    await Promise.all([initialUpload, initialUpdate]);
    const importedClient = await adminClient.getClient(
      getClientId(),
      realmName,
    );
    expect(
      importedClient?.attributes?.["saml.encryption.public.key"],
    ).toBeUndefined();
    expect(importedClient?.attributes?.["saml.encryption.kid"]).toBeUndefined();
    const previousCertificate = await page
      .getByTestId("certificate")
      .inputValue();

    await page.getByRole("button", { name: "Import key" }).nth(1).click();
    await importCertificate(
      page,
      "../../../../../testsuite/integration-arquillian/tests/base/src/test/resources/client-auth-test/intermediate-ca.crt",
    );
    const replacementUpload = page.waitForResponse(
      (response) =>
        response.url().includes("/upload-certificate") && response.ok(),
    );
    await confirmModal(page);
    await replacementUpload;
    await expect(page.getByTestId("confirm")).toHaveCount(0);
    await expect(page.getByTestId("certificate")).not.toHaveValue(
      previousCertificate,
    );

    await goToClientSettingsTab(page);
    await page.getByTestId("settings-revert").click();
    await selectEncryptionAlgorithmInput(page, "AES_256_GCM");
    const clientUpdate = page.waitForResponse(
      (response) =>
        response.request().method() === "PUT" &&
        response.url().includes("/clients/") &&
        !response.url().includes("/certificates/") &&
        response.ok(),
    );
    await saveSamlSettings(page);
    await clientUpdate;
    await page.reload();
    await goToKeysTab(page);
    await expect(page.getByTestId("certificate")).not.toHaveValue(
      previousCertificate,
    );
  });

  test("should check SAML capabilities", async ({ page }) => {
    // Assert SAML Capabilities switches exist
    const switches = [
      ['[data-testid="attributes.saml_force_name_id_format"]', "on"],
      ['[data-testid="attributes.saml.artifact.binding"]', "on"],
      ['[data-testid="attributes.saml.artifact.binding"]', "off"],
      ['[data-testid="attributes.saml.server.signature"]', "off"],
      ['[data-testid="attributes.saml.assertion.signature"]', "on"],
    ];

    for (const [name, value] of switches) {
      if (value === "off") {
        await switchOff(page, name);
      } else {
        await switchOn(page, name);
      }
    }

    // Assert Name ID Format dropdown exists
    await assertNameIdFormatDropdown(page);
  });

  test("should check access settings", async ({ page }) => {
    const currentClientId = getClientId();
    const validUrl =
      "http://localhost:8180/realms/master/protocol/" +
      currentClientId +
      "/clients/";
    const invalidUrlErrorRoot =
      "Client could not be updated: invalid_inputRoot URL is not a valid URL";
    const invalidUrlErrorBase =
      "Client could not be updated: invalid_inputBase URL is not a valid URL";

    await page.getByTestId("rootUrl").fill("Invalid URL");
    await saveSamlSettings(page);
    await assertNotificationMessage(page, invalidUrlErrorRoot);
    await page.getByTestId("rootUrl").clear();

    await page.getByTestId("baseUrl").fill("Invalid URL");
    await saveSamlSettings(page);

    await assertNotificationMessage(page, invalidUrlErrorBase);
    await page.getByTestId("baseUrl").clear();

    await page.getByTestId("rootUrl").fill(validUrl);
    await page.getByTestId("baseUrl").fill(validUrl);
    await saveSamlSettings(page);

    await assertNotificationMessage(page, "Client successfully updated");
  });
});
