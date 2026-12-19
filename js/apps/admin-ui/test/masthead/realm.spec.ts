import { expect, test } from "@playwright/test";
import { v4 as uuid } from "uuid";
import adminClient from "../utils/AdminClient.ts";
import { DEFAULT_REALM } from "../utils/constants.ts";
import { assertRequiredFieldError, clickSwitch } from "../utils/form.ts";
import { login } from "../utils/login.ts";
import {
  assertNotificationMessage,
  selectActionToggleItem,
} from "../utils/masthead.ts";
import { confirmModal } from "../utils/modal.ts";
import { goToRealmSettings } from "../utils/sidebar.ts";
import { assertRowExists, searchItem } from "../utils/table.ts";
import {
  assertCurrentRealm,
  clickClearResourceFile,
  clickConfirmClear,
  clickCreateRealm,
  clickCreateRealmForm,
  fillRealmName,
  goToRealmSection,
  getTextArea,
  assertTextAreaValue,
} from "./realm.ts";

const testRealmName = `Test-realm-${uuid()}`;
const newRealmName = `New-Test-realm-${uuid()}`;
const editedRealmName = `Edited-Test-realm-${uuid()}`;
const testDisabledName = `Test-Disabled-${uuid()}`;

test.describe.serial("Realm tests", () => {
  test.beforeEach(async ({ page }) => {
    await login(page);
    await clickCreateRealm(page);
  });

  test.afterAll(async () => {
    for (const realm of [testRealmName, newRealmName, editedRealmName]) {
      await adminClient.deleteRealm(realm);
    }
  });

  test("should fail creating duplicated or empty name realm", async ({
    page,
  }) => {
    await page.getByTestId("create").click();
    await assertRequiredFieldError(page, "realm");

    await fillRealmName(page, DEFAULT_REALM);
    await clickCreateRealmForm(page);

    await assertNotificationMessage(
      page,
      "Could not create realm Realm master already exists",
    );
  });

  test("should create Test realm", async ({ page }) => {
    await page.locator(".w-tc-editor-text").fill("clear this field");
    await clickClearResourceFile(page);
    await clickConfirmClear(page);

    await fillRealmName(page, testRealmName);
    await clickCreateRealmForm(page);

    await assertNotificationMessage(page, "Realm created successfully");
  });

  test("CRUD test of Disabled realm", async ({ page }) => {
    await fillRealmName(page, testDisabledName);
    await clickCreateRealmForm(page);

    await assertNotificationMessage(page, "Realm created successfully");

    await goToRealmSettings(page);

    await clickSwitch(page, `#${testDisabledName}-switch`);
    await confirmModal(page);

    await assertNotificationMessage(page, "Realm successfully updated");

    await goToRealmSettings(page);
    await selectActionToggleItem(page, "Delete");
    await confirmModal(page);

    await assertNotificationMessage(page, "The realm has been deleted");

    await assertCurrentRealm(page, testDisabledName, true);
  });

  test("should create realm from new a realm", async ({ page }) => {
    await fillRealmName(page, newRealmName);
    await clickCreateRealmForm(page);

    await assertNotificationMessage(page, "Realm created successfully");

    await clickCreateRealm(page);
    await fillRealmName(page, editedRealmName);
    await clickCreateRealmForm(page);

    await assertNotificationMessage(page, "Realm created successfully");

    await goToRealmSection(page);
    await searchItem(page, "Search", newRealmName);
    await assertRowExists(page, newRealmName);
    await searchItem(page, "Search", editedRealmName);
    await assertRowExists(page, editedRealmName);
  });

  test("should reject realm names with reserved characters", async ({
    page,
  }) => {
    await fillRealmName(page, `%22-${uuid()}`);
    await clickCreateRealmForm(page);

    await assertNotificationMessage(
      page,
      "Could not create realm Character '%' not allowed.",
    );

    await fillRealmName(page, `test^${uuid()}`);
    await clickCreateRealmForm(page);

    await assertNotificationMessage(
      page,
      "Could not create realm Character '^' not allowed.",
    );
  });

  test("should disable preview if json very long", async ({ page }) => {
    await page.getByTestId("create").click();
    await assertRequiredFieldError(page, "realm");
    const editor = getTextArea(page);
    // The validation re-render can swallow the filled value; retry until it sticks.
    await expect(async () => {
      await editor.fill("{}");
      await expect(editor).toHaveValue("{}", { timeout: 1_000 });
    }).toPass();

    const s = '"attribute-name": "attribute-value",';
    await editor.fill(`{${s.repeat(3000)}"final":"value"}`);
    await assertTextAreaValue(
      page,
      "Preview disabled because content is too long.",
    );

    await fillRealmName(page, testRealmName);
    await clickCreateRealmForm(page);

    await assertNotificationMessage(
      page,
      "Could not create realm unable to read contents from stream",
    );
  });
});
