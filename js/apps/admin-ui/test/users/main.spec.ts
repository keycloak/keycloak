import type RealmRepresentation from "@keycloak/keycloak-admin-client/lib/defs/realmRepresentation.js";
import { expect, test } from "@playwright/test";
import { toRealmSettings } from "../../src/realm-settings/routes/RealmSettings.tsx";
import { toAddUser } from "../../src/user/routes/AddUser.tsx";
import { toUser } from "../../src/user/routes/User.tsx";
import { toUsers } from "../../src/user/routes/Users.tsx";
import { createTestBed } from "../support/testbed.ts";
import adminClient from "../utils/AdminClient.ts";
import {
  assertAttributeLength,
  clickAttributeSaveButton,
  fillAttributeData,
  goToAttributesTab,
} from "../utils/attributes.ts";
import { DEFAULT_REALM } from "../utils/constants.ts";
import { selectItem } from "../utils/form.ts";
import { login } from "../utils/login.ts";
import {
  assertNotificationMessage,
  selectActionToggleItem,
} from "../utils/masthead.ts";
import { confirmModal } from "../utils/modal.ts";
import { goToUsers } from "../utils/sidebar.ts";
import {
  assertNoResults,
  assertRowExists,
  clickTableRowItem,
  searchItem,
} from "../utils/table.ts";
import {
  clickAddUserButton,
  clickCancelButton,
  clickSaveButton,
  fillUserForm,
  joinGroup,
} from "./main.ts";

test.describe("User creation", () => {
  test("navigates to the create user page", async ({ page }) => {
    await using testBed = await createTestBed();

    await login(page, { to: toUsers({ realm: testBed.realm }) });

    await clickAddUserButton(page);
    await expect(page).toHaveURL(/.*users\/add-user/);

    await clickCancelButton(page);
    await expect(page).not.toHaveURL(/.*users\/add-user/);
  });

  test("creates a new user", async ({ page }) => {
    await using testBed = await createTestBed();

    await login(page, { to: toAddUser({ realm: testBed.realm }) });

    await fillUserForm(page, {
      username: "test-user",
      email: "test-user@example.com",
    });
    await clickSaveButton(page);
    await assertNotificationMessage(page, "The user has been created");
  });

  test("checks temporary admin user existence", async ({ page }) => {
    await login(page, { to: toUsers({ realm: DEFAULT_REALM }) });

    // check banner visibility first
    await expect(page.locator(".pf-v6-c-banner")).toContainText(
      "You are logged in as a temporary admin user.",
    );

    await searchItem(page, "Search", "admin");
    await assertRowExists(page, "admin");
    await expect(page.locator("#temporary-admin-label")).toBeVisible();
  });

  test("creates a user that joins a group", async ({ page }) => {
    await using testBed = await createTestBed({
      groups: [{ name: "test-group" }],
    });

    await login(page, { to: toAddUser({ realm: testBed.realm }) });

    await fillUserForm(page, { username: "test-user" });
    await joinGroup(page, ["test-group"]);
    await clickSaveButton(page);
    await assertNotificationMessage(page, "The user has been created");
  });

  test("creates a user with a password credential", async ({ page }) => {
    await using testBed = await createTestBed();

    await login(page, { to: toAddUser({ realm: testBed.realm }) });

    await fillUserForm(page, {
      username: "test-user",
      email: "test-user@example.com",
      firstName: "firstname",
      lastName: "lastname",
    });
    await clickSaveButton(page);
    await assertNotificationMessage(page, "The user has been created");

    await page.getByTestId("credentials").click();
    await page.getByTestId("no-credentials-empty-action").click();
    await page.getByTestId("passwordField").fill("test");
    await page.getByTestId("passwordConfirmationField").fill("test");

    await confirmModal(page);
    await confirmModal(page);

    await selectActionToggleItem(page, "Delete");
    await confirmModal(page);
    await assertNotificationMessage(page, "The user has been deleted");
  });
});

test.describe("Existing users", () => {
  const placeHolder = "Search user";
  const existingUserName = "existing-user";
  const overrides: RealmRepresentation = {
    users: [{ username: existingUserName }],
  };

  test("searches for an existing user", async ({ page }) => {
    await using testBed = await createTestBed(overrides);

    await login(page, { to: toUsers({ realm: testBed.realm }) });

    await searchItem(page, placeHolder, existingUserName);
    await assertRowExists(page, existingUserName);
  });

  test("searches for a non-existing user", async ({ page }) => {
    await using testBed = await createTestBed(overrides);

    await login(page, { to: toUsers({ realm: testBed.realm }) });

    await searchItem(page, "Search", "non-existing-user");
    await assertNoResults(page);
  });

  test("edits a user", async ({ page }) => {
    await using testBed = await createTestBed(overrides);
    const user = await adminClient.findUserByUsername(
      testBed.realm,
      existingUserName,
    );

    await login(page, {
      to: toUser({ realm: testBed.realm, id: user.id!, tab: "settings" }),
    });

    await fillUserForm(page, {
      email: "test-user@example.com",
      firstName: "first",
      lastName: "last",
    });
    await clickSaveButton(page);
    await assertNotificationMessage(page, "The user has been saved");
  });

  test("formats Terms and Conditions accepted timestamp", async ({ page }) => {
    const termsAcceptedTimestamp = "1700000000";
    const email = "existing-user@example.com";
    const firstName = "Existing";
    const lastName = "User";

    await using testBed = await createTestBed({
      attributes: {
        userProfileEnabled: "true",
      },
      requiredActions: [
        {
          alias: "TERMS_AND_CONDITIONS",
          name: "Terms and Conditions",
          providerId: "TERMS_AND_CONDITIONS",
          enabled: true,
          defaultAction: false,
          priority: 20,
          config: {},
        },
      ],
      users: [
        {
          username: existingUserName,
          email,
          firstName,
          lastName,
          attributes: {
            terms_and_conditions: [termsAcceptedTimestamp],
          },
        },
      ],
    });
    const user = await adminClient.findUserByUsername(
      testBed.realm,
      existingUserName,
    );

    await login(page, {
      to: toUser({ realm: testBed.realm, id: user.id!, tab: "settings" }),
    });

    const termsAcceptedField = page.getByTestId("terms_and_conditions");
    await expect(termsAcceptedField).toBeVisible();
    await expect(termsAcceptedField).not.toHaveText(termsAcceptedTimestamp);
    await expect(
      page.getByText(termsAcceptedTimestamp, { exact: true }),
    ).toHaveCount(0);
    await expect(
      page.locator(`input[value="${termsAcceptedTimestamp}"]`),
    ).toHaveCount(0);

    const displayedTimestamp = await termsAcceptedField.innerText();
    expect(displayedTimestamp).toContain("2023");
    expect(displayedTimestamp).toMatch(/\D/);
    expect(displayedTimestamp).toMatch(/\d{1,2}:\d{2}/);

    await expect(page.getByTestId("email")).toHaveValue(email);
    await expect(page.getByTestId("firstName")).toHaveValue(firstName);
    await expect(page.getByTestId("lastName")).toHaveValue(lastName);

    await clickSaveButton(page);
    await assertNotificationMessage(page, "The user has been saved");

    const updatedUser = await adminClient.findUserByUsername(
      testBed.realm,
      existingUserName,
    );
    expect(updatedUser.attributes?.terms_and_conditions).toEqual([
      termsAcceptedTimestamp,
    ]);
  });

  test("shows validation error for empty required attribute", async ({
    page,
  }) => {
    await using testBed = await createTestBed({
      ...overrides,
      attributes: {
        userProfileEnabled: "true",
      },
    });

    await adminClient.addUserProfile(testBed.realm, {
      attributes: [
        {
          name: "customRequired",
          displayName: "Custom Required Field",
          required: {},
          permissions: { view: ["admin", "user"], edit: ["admin", "user"] },
        },
      ],
    });

    const user = await adminClient.findUserByUsername(
      testBed.realm,
      existingUserName,
    );

    await login(page, {
      to: toUser({ realm: testBed.realm, id: user.id!, tab: "settings" }),
    });

    const customField = page.locator("#customRequired");
    await expect(customField).toBeVisible();

    await clickSaveButton(page);

    const fieldError = page.locator(
      "#customRequired ~ .pf-v6-c-helper-text, [data-testid='customRequired-helper']",
    );
    await expect(fieldError).toBeVisible();

    const notification = page.getByTestId("last-alert");
    await expect(notification).toBeVisible();
    const notificationText = await notification.textContent();
    expect(notificationText).toContain("The user has not been saved:");
    expect(notificationText?.split(":")[1]?.trim()).toBeTruthy();
  });

  const attributesName = "unmanagedAttributes";

  test("adds unmanaged attributes to a user", async ({ page }) => {
    await using testBed = await createTestBed(overrides);

    await login(page, { to: toRealmSettings({ realm: testBed.realm }) });

    await selectItem(page, "#unmanagedAttributePolicy", "Enabled");
    await page.getByTestId("realmSettingsGeneralTab-save").click();

    await goToUsers(page);
    await clickTableRowItem(page, existingUserName);
    await goToAttributesTab(page);

    await fillAttributeData(page, "key_test", "value_test", attributesName);
    await clickAttributeSaveButton(page);
    await assertNotificationMessage(page, "The user has been saved");

    await fillAttributeData(page, "LDAP_ID", "value_test", attributesName, 1);
    await fillAttributeData(
      page,
      "LDAP_ID",
      "another_value_test",
      attributesName,
      2,
    );
    await clickAttributeSaveButton(page);

    await expect(page.getByText("Update of read-only attribute")).toHaveCount(
      3,
    );
    await assertNotificationMessage(
      page,
      "The user has not been saved: Update of read-only attribute rejected",
    );
  });

  test("adds unmanaged attributes with multiple values to a user", async ({
    page,
  }) => {
    await using testBed = await createTestBed(overrides);

    await login(page, { to: toRealmSettings({ realm: testBed.realm }) });

    await selectItem(page, "#unmanagedAttributePolicy", "Enabled");
    await page.getByTestId("realmSettingsGeneralTab-save").click();
    await goToUsers(page);
    await clickTableRowItem(page, existingUserName);
    await goToAttributesTab(page);

    await fillAttributeData(page, "key-multiple", "value1", attributesName);
    await fillAttributeData(page, "key-multiple", "value2", attributesName, 1);
    await clickAttributeSaveButton(page);

    await assertNotificationMessage(page, "The user has been saved");
    await assertAttributeLength(page, 2, attributesName);
  });

  test("adds a user to a group", async ({ page }) => {
    await using testBed = await createTestBed({
      ...overrides,
      groups: [{ name: "test-group" }],
    });
    const user = await adminClient.findUserByUsername(
      testBed.realm,
      existingUserName,
    );

    await login(page, {
      to: toUser({ realm: testBed.realm, id: user.id!, tab: "groups" }),
    });

    await joinGroup(page, ["test-group"], true);
    await assertNotificationMessage(page, "Added group membership");
    await assertRowExists(page, "test-group");
  });

  test("shows credentials of a disabled user", async ({ page }) => {
    await using testBed = await createTestBed({
      users: [
        {
          username: existingUserName,
          enabled: false,
          credentials: [{ type: "password", value: "test" }],
        },
      ],
    });
    const user = await adminClient.findUserByUsername(
      testBed.realm,
      existingUserName,
    );

    await login(page, {
      to: toUser({ realm: testBed.realm, id: user.id!, tab: "credentials" }),
    });

    await expect(page.getByTestId("credentialType")).toHaveText("Password");
  });

  const credentialLinkCases: {
    name: string;
    federationLink: string | null;
    local: boolean;
  }[] = [
    { name: "null", federationLink: null, local: true },
    { name: "an empty string", federationLink: "", local: true },
    {
      name: "a nonempty link",
      federationLink: "https://idp.example/realms/demo",
      local: false,
    },
  ];

  for (const { name, federationLink, local } of credentialLinkCases) {
    test(`partitions a password credential whose federationLink is ${name}`, async ({
      page,
    }) => {
      await using testBed = await createTestBed({
        users: [{ username: existingUserName }],
      });
      const user = await adminClient.findUserByUsername(
        testBed.realm,
        existingUserName,
      );

      let servedCredentials: () => void = () => {};
      const credentialsServed = new Promise<void>((resolve) => {
        servedCredentials = resolve;
      });
      await page.route(
        `**/admin/realms/${testBed.realm}/users/${user.id}/credentials*`,
        async (route) => {
          await route.fulfill({
            status: 200,
            contentType: "application/json",
            body: JSON.stringify([
              {
                id: "password-credential",
                type: "password",
                userLabel: "Password",
                createdDate: 1700000000000,
                credentialData: "{}",
                federationLink,
              },
            ]),
          });
          servedCredentials();
        },
      );

      await login(page, {
        to: toUser({ realm: testBed.realm, id: user.id!, tab: "credentials" }),
      });
      await credentialsServed;

      if (local) {
        await expect(page.getByTestId("credentialType")).toHaveText("Password");
        await expect(page.getByTestId("resetPasswordBtn")).toBeVisible();
      } else {
        await expect(page.getByTestId("credentialType")).toHaveCount(0);
        await expect(page.getByTestId("resetPasswordBtn")).toHaveCount(0);
      }
    });
  }
});

test.describe("User attribute search", () => {
  const exactUserName = "search-exact-user";
  const partialUserName = "search-partial-user";
  const overrides: RealmRepresentation = {
    attributes: {
      userProfileEnabled: "true",
    },
    users: [
      {
        username: exactUserName,
        attributes: { custom: ["94"] },
      },
      {
        username: partialUserName,
        attributes: { custom: ["94#381"] },
      },
    ],
  };

  test("matches partially when Exact search is unchecked", async ({ page }) => {
    await using testBed = await createTestBed(overrides);
    await adminClient.addUserProfile(testBed.realm, {
      attributes: [
        {
          name: "custom",
          displayName: "custom",
          permissions: { view: ["admin", "user"], edit: ["admin", "user"] },
        },
      ],
    });

    await login(page, { to: toUsers({ realm: testBed.realm }) });

    // switch to attribute search and add a `custom = 94` filter
    await page.getByTestId("user-search-toggle").click();
    await page.getByRole("menuitem", { name: "Attribute search" }).click();
    await page.getByTestId("dropdown-panel-btn").click();
    await page.getByPlaceholder("Select attribute").click();
    await page.getByPlaceholder("Select attribute").fill("custom");
    await page.getByRole("option", { name: "custom" }).click();
    await page.getByPlaceholder("Type a value").fill("94");
    await page.getByTestId("user-attribute-search-add-filter-button").click();

    // an unchecked "Exact search" must also match `94#381` partially
    await expect(page.getByTestId("exact")).not.toBeChecked();
    await page.getByTestId("search-user-attribute-btn").click();
    await assertRowExists(page, exactUserName);
    await assertRowExists(page, partialUserName);

    // a checked "Exact search" still narrows to the exact match only
    await page.getByTestId("dropdown-panel-btn").click();
    await page.getByTestId("exact").check();
    await page.getByTestId("search-user-attribute-btn").click();
    await assertRowExists(page, exactUserName);
    await assertRowExists(page, partialUserName, false);
  });

  test("does not list service account users in the default list", async ({
    page,
  }) => {
    await using testBed = await createTestBed(overrides);
    await adminClient.createClient({
      realm: testBed.realm,
      clientId: "sa-client",
      enabled: true,
      publicClient: false,
      serviceAccountsEnabled: true,
      standardFlowEnabled: true,
    });

    await login(page, { to: toUsers({ realm: testBed.realm }) });

    // the default user list sends no attribute query, so it must not send an
    // `exact` flag either - otherwise the server switches to a filtered query
    // that includes service account users in the results
    await assertRowExists(page, exactUserName);
    await assertRowExists(page, "service-account-sa-client", false);
  });
});
