import { expect, test } from "@playwright/test";
import { v4 as uuid } from "uuid";
import adminClient from "../utils/AdminClient.ts";
import { clickSaveButton } from "../utils/form.ts";
import { login } from "../utils/login.ts";
import { assertNotificationMessage } from "../utils/masthead.ts";
import { goToOrganizations, goToRealm } from "../utils/sidebar.ts";
import {
  assertRowExists,
  clickTableRowItem,
  getRowByCellText,
} from "../utils/table.ts";
import { addDomain, goToDomains, goToSettings } from "./domains.ts";
import { getNameField } from "./main.ts";

test.describe.serial("Domains", () => {
  const realmName = `organization-domains-${uuid()}`;

  test.beforeAll(async () => {
    await adminClient.createRealm(realmName, { organizationsEnabled: true });
    await adminClient.createOrganization({
      realm: realmName,
      name: "acme",
      domains: [{ name: "first.com", verified: false }],
    });
  });

  test.afterAll(() => adminClient.deleteRealm(realmName));

  test.beforeEach(async ({ page }) => {
    await login(page);
    await goToRealm(page, realmName);
    await goToOrganizations(page);
    await clickTableRowItem(page, "acme");
  });

  test("should keep an added domain when saving the settings", async ({
    page,
  }) => {
    await expect(getNameField(page)).toHaveValue("acme");
    await goToDomains(page);
    await expect(getRowByCellText(page, "first.com")).toBeVisible({
      timeout: 15_000,
    });
    await addDomain(page, "second.com");
    await assertNotificationMessage(page, "Domain added successfully");

    await goToSettings(page);
    await page.getByTestId("description").fill("some description");
    await clickSaveButton(page);
    await assertNotificationMessage(page, "Organization successfully saved.");

    await goToOrganizations(page);
    await clickTableRowItem(page, "acme");
    await goToDomains(page);
    await assertRowExists(page, "first.com");
    await assertRowExists(page, "second.com");
  });
});
