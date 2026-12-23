import { expect, test } from "@playwright/test";
import { v4 as uuid } from "uuid";
import adminClient from "../utils/AdminClient.ts";
import { clickSwitch, switchOff, switchOn } from "../utils/form.ts";
import { login } from "../utils/login.ts";
import {
  assertNotificationMessage,
  selectActionToggleItem,
} from "../utils/masthead.ts";
import { confirmModal } from "../utils/modal.ts";
import { goToClients, goToRealm, goToRealmSettings } from "../utils/sidebar.ts";
import {
  assertDisplayName,
  assertFrontendURL,
  assertRequireSSL,
  clearAllowedMapperTypes,
  clickRevertButton,
  clickSaveRealm,
  fillDisplayName,
  fillFrontendURL,
  fillRequireSSL,
  getAllowedMapperTypeChips,
  selectAllowedMapperTypes,
} from "./general.ts";
import { SERVER_URL } from "../utils/constants.ts";

test.describe.serial("Realm settings general tab tests", () => {
  const realmName = `general-realm-settings-${uuid()}`;

  test.beforeAll(() => adminClient.createRealm(realmName));
  test.afterAll(() => adminClient.deleteRealm(realmName));

  test.beforeEach(async ({ page }) => {
    await login(page);
    await goToRealm(page, realmName);
    await goToRealmSettings(page);
  });

  test("Check Access Endpoints OpenID Endpoint Configuration link", async ({
    page,
  }) => {
    const locator = page.getByRole("link", {
      name: "OpenID Endpoint Configuration",
    });

    await expect(locator).toHaveAttribute(
      "href",
      `${SERVER_URL}/realms/${realmName}/.well-known/openid-configuration`,
    );
    await expect(locator).toHaveAttribute("target", "_blank");
    await expect(locator).toHaveAttribute("rel", "noreferrer noopener");

    const link = await page
      .getByRole("link", { name: "OpenID Endpoint Configuration" })
      .getAttribute("href");
    const response = await page.request.get(link!);
    expect(response.status()).toBe(200);
  });

  test("all general tab switches", async ({ page }) => {
    await switchOn(page, "#userManagedAccessAllowed");
    await clickSaveRealm(page);
    await assertNotificationMessage(page, "Realm successfully updated");

    await switchOff(page, "#userManagedAccessAllowed");
    await clickSaveRealm(page);
    await assertNotificationMessage(page, "Realm successfully updated");
  });

  test("realm enable/disable switch", async ({ page }) => {
    // Enable realm
    const realmSwitch = page.locator(`#${realmName}-switch`);
    await expect(realmSwitch).not.toBeChecked();
    await switchOn(page, realmSwitch);
    await assertNotificationMessage(page, "Realm successfully updated");

    // Disable realm
    await clickSwitch(page, realmSwitch);
    await confirmModal(page);
    await assertNotificationMessage(page, "Realm successfully updated");
  });

  test("Fail to set Realm ID to empty", async ({ page }) => {
    await page.getByRole("textbox", { name: "Copyable input" }).fill("");
    await clickSaveRealm(page);
    await expect(page.getByText("Required field")).toBeVisible();
  });

  test("Modify Display name", async ({ page }) => {
    const name = "display_name";
    await fillDisplayName(page, name);
    await clickSaveRealm(page);
    await assertNotificationMessage(page, "Realm successfully updated");
    await goToClients(page);
    await goToRealmSettings(page);
    await assertDisplayName(page, name);
  });

  test("Keep realm attributes that were set after the page was loaded", async ({
    page,
  }) => {
    const attributes = {
      "custom.attribute": "custom-value",
      frontendUrl: "http://external.example.com",
    };
    await expect(page.getByTestId("displayName")).toBeVisible();

    const realm = await adminClient.getRealm(realmName);
    await adminClient.updateRealm(realmName, {
      ...realm,
      attributes: { ...realm!.attributes, ...attributes },
    });

    await switchOn(page, "#userManagedAccessAllowed");
    await clickSaveRealm(page);
    await assertNotificationMessage(page, "Realm successfully updated");

    let updatedRealm = await adminClient.getRealm(realmName);
    expect(updatedRealm?.userManagedAccessAllowed).toBe(true);
    expect(updatedRealm?.attributes).toMatchObject(attributes);

    // The form still does not contain the attributes when it is saved again.
    await switchOff(page, "#userManagedAccessAllowed");
    await clickSaveRealm(page);
    await assertNotificationMessage(page, "Realm successfully updated");

    updatedRealm = await adminClient.getRealm(realmName);
    expect(updatedRealm?.userManagedAccessAllowed).toBe(false);
    expect(updatedRealm?.attributes).toMatchObject(attributes);

    // A new mapping row must not mark the untouched attributes as changed.
    const mapping = "attributes.acr🍺loa🍺map";
    await page.getByTestId(`${mapping}-add-row`).click();
    await page.getByTestId(`${mapping}-acr`).fill("gold");
    await page.getByTestId(`${mapping}-loa`).fill("2");
    await clickSaveRealm(page);
    await assertNotificationMessage(page, "Realm successfully updated");

    updatedRealm = await adminClient.getRealm(realmName);
    expect(updatedRealm?.attributes).toMatchObject({
      ...attributes,
      "acr.loa.map": JSON.stringify({ gold: "2" }),
    });
  });

  test("Modify front end URL", async ({ page }) => {
    const frontendUrl = "www.example.com";
    await goToRealmSettings(page);
    await fillFrontendURL(page, frontendUrl);

    await clickSaveRealm(page);
    await assertNotificationMessage(page, "Realm successfully updated");

    await goToClients(page);
    await goToRealmSettings(page);
    await assertFrontendURL(page, frontendUrl);
  });

  test("Select SSL all requests", async ({ page }) => {
    await goToRealmSettings(page);
    await fillRequireSSL(page, "All requests");
    await clickSaveRealm(page);
    await assertNotificationMessage(page, "Realm successfully updated");

    await goToClients(page);
    await goToRealmSettings(page);
    await assertRequireSSL(page, "All requests");
  });

  test("Verify 'Revert' button works", async ({ page }) => {
    await fillDisplayName(page, "display_name");
    await clickSaveRealm(page);

    await fillDisplayName(page, "should_be_reverted");
    await clickRevertButton(page);
    await assertDisplayName(page, "display_name");
  });

  test("Allowed protocol mapper types for client administrators", async ({
    page,
  }) => {
    // Two well-known provider IDs present in every Keycloak installation.
    const mapperIds = [
      "oidc-usermodel-attribute-mapper",
      "oidc-usermodel-property-mapper",
    ];

    // Select both mapper types and save.
    await selectAllowedMapperTypes(page, mapperIds);
    await clickSaveRealm(page);
    await assertNotificationMessage(page, "Realm successfully updated");

    // Verify the realm attribute is persisted as a comma-delimited string.
    const savedRealm = await adminClient.getRealm(realmName);
    expect(
      savedRealm?.attributes?.[
        "allowedProtocolMapperTypesForClientAdministrators"
      ],
    ).toBe(mapperIds.join(","));

    // Reload the page and verify both chips are shown.
    await goToClients(page);
    await goToRealmSettings(page);
    const chips = await getAllowedMapperTypeChips(page);
    expect(chips.sort()).toEqual([...mapperIds].sort());

    // Clear all selections, save, and verify the attribute is removed.
    await clearAllowedMapperTypes(page);
    await clickSaveRealm(page);
    await assertNotificationMessage(page, "Realm successfully updated");
    const clearedRealm = await adminClient.getRealm(realmName);
    expect(
      clearedRealm?.attributes?.[
        "allowedProtocolMapperTypesForClientAdministrators"
      ],
    ).toBeFalsy();
  });
});

test.describe("Realm settings delete", () => {
  const realmName = `delete-realm-settings-${uuid()}`;

  test.beforeAll(() =>
    adminClient.createRealm(realmName, { displayName: "Display name only" }),
  );
  test.afterAll(() => adminClient.deleteRealm(realmName));

  test("deletes the realm by its name when a display name is set", async ({
    page,
  }) => {
    await login(page);
    await goToRealm(page, realmName);
    await goToRealmSettings(page);

    await selectActionToggleItem(page, "Delete");
    await confirmModal(page);

    await assertNotificationMessage(page, "The realm has been deleted");
    expect(await adminClient.getRealm(realmName)).toBeNull();
  });
});
