import { expect, test, type Page } from "@playwright/test";
import { v4 as uuidv4 } from "uuid";
import adminClient from "../utils/AdminClient.ts";
import { login } from "../utils/login.ts";
import {
  assertAxeViolations,
  assertNotificationMessage,
} from "../utils/masthead.ts";
import { goToClients, goToRealm } from "../utils/sidebar.ts";
import { clickTableRowItem } from "../utils/table.ts";
import {
  clickAdvancedSwitches,
  goToAdvancedTab,
  saveAdvanced,
} from "./advanced.ts";
import {
  addAttribute,
  assertAttributeNames,
  assertAttributeRows,
  assertAttributeValue,
  assertInvalidAttributesAlert,
  goToAttributesTab,
  removeAttribute,
  saveAttributes,
  searchAttributes,
} from "./attributes.ts";

const LOGOUT_URI = "https://example.test/logout";
const FRONTCHANNEL_URI = "https://example.test/frontchannel";

test.describe.serial("Attributes tab test", () => {
  const realmName = `attributes-tab-${uuidv4()}`;
  const oidcClientId = `attributes-oidc-${uuidv4()}`;
  const samlClientId = `attributes-saml-${uuidv4()}`;

  async function getAttributes(clientId: string) {
    const client = await adminClient.getClient(clientId, realmName);
    return client?.attributes ?? {};
  }

  async function openClient(page: Page, clientId: string) {
    await login(page);
    await goToRealm(page, realmName);
    await goToClients(page);
    await clickTableRowItem(page, clientId);
    await goToAttributesTab(page);
  }

  test.beforeAll(async () => {
    await adminClient.createRealm(realmName);
    await adminClient.createClient({
      clientId: samlClientId,
      protocol: "saml",
      realm: realmName,
      attributes: {
        "saml.signature.algorithm": "RSA_SHA256",
        "custom.env": "qual",
      },
    });
  });

  test.afterAll(() => adminClient.deleteRealm(realmName));

  test.describe("OIDC client", () => {
    // Each test starts from the same client so the serial order does not matter.
    test.beforeEach(async ({ page }) => {
      await adminClient.deleteClient(oidcClientId, realmName);
      await adminClient.createClient({
        clientId: oidcClientId,
        publicClient: true,
        frontchannelLogout: true,
        realm: realmName,
        attributes: {
          "custom.owner": "alice",
          owner: "bob",
          "post.logout.redirect.uris": LOGOUT_URI,
          "frontchannel.logout.url": FRONTCHANNEL_URI,
        },
      });
      await openClient(page, oidcClientId);
    });

    test("shows only custom attributes without the prefix", async ({
      page,
    }) => {
      await assertAttributeRows(page, [{ name: "owner", value: "alice" }]);
      const prefix = page.locator("#customAttributes\\.0\\.key-prefix");
      await expect(prefix).toHaveText("custom.");
      await expect(prefix).toBeVisible();
      for (const hidden of ["bob", LOGOUT_URI]) {
        for (const input of await page.locator("input").all()) {
          await expect(input).not.toHaveValue(hidden);
        }
      }
    });

    test("adds an attribute and keeps other attributes", async ({ page }) => {
      await addAttribute(page, "team", "ops");
      await saveAttributes(page);
      await assertNotificationMessage(page, "Client successfully updated");

      await expect
        .poll(async () => (await getAttributes(oidcClientId))["custom.team"])
        .toBe("ops");
      const attributes = await getAttributes(oidcClientId);
      expect(attributes["owner"]).toBe("bob");
      expect(attributes["post.logout.redirect.uris"]).toBe(LOGOUT_URI);

      await page.reload();
      await assertAttributeNames(page, ["owner", "team"]);
      await assertAttributeValue(page, "team", "ops");
    });

    test("removes an attribute and keeps other attributes", async ({
      page,
    }) => {
      await removeAttribute(page, "owner");
      await saveAttributes(page);
      await assertNotificationMessage(page, "Client successfully updated");

      await expect
        .poll(async () => "custom.owner" in (await getAttributes(oidcClientId)))
        .toBe(false);
      const attributes = await getAttributes(oidcClientId);
      expect(attributes["owner"]).toBe("bob");
      expect(attributes["post.logout.redirect.uris"]).toBe(LOGOUT_URI);
    });

    test("removes then recreates the same name in one edit", async ({
      page,
    }) => {
      await removeAttribute(page, "owner");
      await addAttribute(page, "owner", "carol");
      await saveAttributes(page);
      await assertNotificationMessage(page, "Client successfully updated");

      await expect
        .poll(async () => (await getAttributes(oidcClientId))["custom.owner"])
        .toBe("carol");
    });

    test("filters rows by name and value", async ({ page }) => {
      await addAttribute(page, "team", "Ops");
      await assertAttributeNames(page, ["owner", "team"]);

      await searchAttributes(page, "tea");
      await assertAttributeRows(page, [{ name: "team", value: "Ops" }]);

      await searchAttributes(page, "ALIC");
      await assertAttributeRows(page, [{ name: "owner", value: "alice" }]);

      await searchAttributes(page, "");
      await assertAttributeNames(page, ["owner", "team"]);
      await expect(page.getByTestId("customAttributes-key")).toHaveCount(2);
    });

    test("keeps a new row visible while typing under a search", async ({
      page,
    }) => {
      await searchAttributes(page, "alic");
      await page.getByTestId("customAttributes-add-row").click();
      const keys = page.getByTestId("customAttributes-key");
      await expect(keys).toHaveCount(2);
      await keys.nth(1).click();
      await keys.nth(1).pressSequentially("team");

      await expect(keys).toHaveCount(2);
      await expect(keys.nth(1)).toHaveValue("team");
      await expect(keys.nth(1)).toBeFocused();
    });

    test("keeps a new row visible while its name passes through a hidden one", async ({
      page,
    }) => {
      await addAttribute(page, "team", "ops");
      await saveAttributes(page);
      await assertNotificationMessage(page, "Client successfully updated");
      await searchAttributes(page, "alic");
      await assertAttributeRows(page, [{ name: "owner", value: "alice" }]);

      await page.getByTestId("customAttributes-add-row").click();
      const keys = page.getByTestId("customAttributes-key");
      await expect(keys).toHaveCount(2);
      await keys.nth(1).click();
      await keys.nth(1).pressSequentially("teamLead");

      await expect(keys).toHaveCount(2);
      await expect(keys.nth(1)).toHaveValue("teamLead");
      await expect(keys.nth(1)).toBeFocused();
    });

    test("shows a row hidden by the search when it is invalid", async ({
      page,
    }) => {
      await addAttribute(page, "zz");
      await searchAttributes(page, "alic");
      await expect(page.getByTestId("customAttributes-key")).toHaveCount(1);

      await saveAttributes(page);
      await assertInvalidAttributesAlert(page);
      await expect(page.getByTestId("customAttributes-key")).toHaveCount(2);
      await expect(page.getByText("A value must be provided.")).toBeVisible();
    });

    test("ignores an untouched new row when saving", async ({ page }) => {
      await page.getByTestId("customAttributes-add-row").click();
      await expect(page.getByTestId("customAttributes-key")).toHaveCount(2);
      await saveAttributes(page);
      await assertNotificationMessage(page, "Client successfully updated");

      const attributes = await getAttributes(oidcClientId);
      expect(attributes["custom.owner"]).toBe("alice");
      expect(attributes).not.toHaveProperty("");
    });

    test("rejects a duplicate name", async ({ page }) => {
      await addAttribute(page, "owner", "dave");
      await saveAttributes(page);
      await assertInvalidAttributesAlert(page);
      await expect(page.getByText("This name is already used.")).toBeVisible();

      const attributes = await getAttributes(oidcClientId);
      expect(attributes["custom.owner"]).toBe("alice");
    });

    test("rejects an empty value when saving from Advanced", async ({
      page,
    }) => {
      await addAttribute(page, "empty");
      await goToAdvancedTab(page);
      await saveAdvanced(page);
      await assertInvalidAttributesAlert(page);

      expect(await getAttributes(oidcClientId)).not.toHaveProperty(
        "custom.empty",
      );
    });

    test("keeps Advanced and Attributes settings across saves", async ({
      page,
    }) => {
      const advancedKeys = [
        "tls.client.certificate.bound.access.tokens",
        "require.pushed.authorization.requests",
      ];
      await goToAdvancedTab(page);
      await clickAdvancedSwitches(page);
      await saveAdvanced(page);
      await assertNotificationMessage(page, "Client successfully updated");
      await expect
        .poll(async () => (await getAttributes(oidcClientId))[advancedKeys[0]])
        .toBe("true");
      const afterAdvanced = await getAttributes(oidcClientId);
      expect(afterAdvanced["custom.owner"]).toBe("alice");
      expect(afterAdvanced["post.logout.redirect.uris"]).toBe(LOGOUT_URI);

      await goToAttributesTab(page);
      await addAttribute(page, "team", "ops");
      await saveAttributes(page);
      await assertNotificationMessage(page, "Client successfully updated");
      await expect
        .poll(async () => (await getAttributes(oidcClientId))["custom.team"])
        .toBe("ops");
      const finalAttributes = await getAttributes(oidcClientId);
      for (const key of advancedKeys) {
        expect(finalAttributes[key]).toBe("true");
      }
    });

    test("reverts a cleared then retyped internal attribute", async ({
      page,
    }) => {
      await page.getByTestId("clientSettingsTab").click();
      const frontchannelUrl = page.getByTestId("frontchannelLogoutUrl");
      await expect(frontchannelUrl).toHaveValue(FRONTCHANNEL_URI);
      await frontchannelUrl.fill("");
      await page.getByTestId("settings-save").last().click();
      await assertNotificationMessage(page, "Client successfully updated");

      await frontchannelUrl.fill("https://example.test/unsaved");
      await page.getByTestId("settings-revert").last().click();
      await expect(frontchannelUrl).toHaveValue("");
    });

    test("has no serious accessibility violation", async ({ page }) => {
      await addAttribute(page, "team", "ops");
      await expect(page.getByTestId("customAttributes-key")).toHaveCount(2);
      await assertAxeViolations(page);
    });
  });

  test.describe("SAML client", () => {
    test("shows only custom attributes of a SAML client", async ({ page }) => {
      await openClient(page, samlClientId);
      await assertAttributeRows(page, [{ name: "env", value: "qual" }]);

      await addAttribute(page, "team", "ops");
      await saveAttributes(page);
      await assertNotificationMessage(page, "Client successfully updated");
      await expect
        .poll(async () => (await getAttributes(samlClientId))["custom.team"])
        .toBe("ops");
      const attributes = await getAttributes(samlClientId);
      expect(attributes["saml.signature.algorithm"]).toBe("RSA_SHA256");
      expect(attributes["custom.env"]).toBe("qual");
    });
  });

  test.describe("realm client", () => {
    test("hides the tab for a realm client", async ({ page }) => {
      const realmClient = await adminClient.getClient(
        "realm-management",
        realmName,
      );
      expect(realmClient?.attributes?.["realm_client"]).toBe("true");

      await login(page);
      await goToRealm(page, realmName);
      await goToClients(page);
      await clickTableRowItem(page, "realm-management");
      await expect(page.getByTestId("clientSettingsTab")).toBeVisible();
      await expect(page.getByTestId("attributesTab")).toHaveCount(0);
    });
  });
});
