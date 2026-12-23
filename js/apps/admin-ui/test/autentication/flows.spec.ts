import { expect, test } from "@playwright/test";
import { toAuthentication } from "../../src/authentication/routes/Authentication.tsx";
import { createTestBed } from "../support/testbed.ts";
import adminClient from "../utils/AdminClient.ts";
import { assertRequiredFieldError, clickSaveButton } from "../utils/form.ts";
import { login } from "../utils/login.ts";
import {
  assertAxeViolations,
  assertNotificationMessage,
  selectActionToggleItem,
} from "../utils/masthead.ts";
import { confirmModal } from "../utils/modal.ts";
import { goToAuthentication } from "../utils/sidebar.ts";
import {
  assertEmptyTable,
  clickRowKebabItem,
  clickTableRowItem,
  getRowByCellText,
  searchItem,
} from "../utils/table.ts";
import {
  addCondition,
  addExecution,
  addPolicy,
  addSubFlow,
  assertDefaultSwitchPolicyEnabled,
  assertRowExists,
  assertSwitchPolicyChecked,
  clickDefaultSwitchPolicy,
  clickDeleteRow,
  clickSwitchPolicy,
  dragExecutionAboveExecution,
  fillBindFlowModal,
  fillCreateForm,
  fillDuplicateFlowModal,
  goToCIBAPolicyTab,
  goToCreateItem,
  goToOTPPolicyTab,
  goToPoliciesTab,
  goToRequiredActions,
  goToWebAuthnTab,
  openExecutionConfig,
} from "./flow.ts";

test.describe("Authentication flows", () => {
  test("searches for an existing flow", async ({ page }) => {
    await using testBed = await createTestBed();

    await login(page, { to: toAuthentication({ realm: testBed.realm }) });

    const itemId = "browser";
    await searchItem(page, "Search for flow", itemId);
    await expect(getRowByCellText(page, itemId)).toBeVisible();
    await expect(getRowByCellText(page, "clients")).toBeHidden();
  });

  test("creates a duplicate of an existing flow", async ({ page }) => {
    await using testBed = await createTestBed();

    await login(page, { to: toAuthentication({ realm: testBed.realm }) });

    await clickRowKebabItem(page, "browser", "Duplicate");
    await fillDuplicateFlowModal(page, "Copy of browser");

    await assertNotificationMessage(page, "Flow successfully duplicated");
    await expect(page.locator('text="Copy of browser"')).toBeVisible();
  });

  test("fails to create duplicate flow with an empty name", async ({
    page,
  }) => {
    await using testBed = await createTestBed();

    await login(page, { to: toAuthentication({ realm: testBed.realm }) });

    await clickRowKebabItem(page, "Direct grant", "Duplicate");
    await fillDuplicateFlowModal(page, "");

    await assertRequiredFieldError(page, "alias");
  });

  test("fails to create duplicate flow with an existing name", async ({
    page,
  }) => {
    await using testBed = await createTestBed();

    await login(page, { to: toAuthentication({ realm: testBed.realm }) });

    await clickRowKebabItem(page, "Direct grant", "Duplicate");
    await fillDuplicateFlowModal(page, "browser");

    await assertNotificationMessage(
      page,
      "Could not duplicate flow: New flow alias name already exists",
    );
  });
});

test.describe("Authentication flow details", () => {
  const flowName = "Copy of browser test";

  test("adds an execution", async ({ page }) => {
    await using testBed = await createTestBed();

    await adminClient.copyFlow("browser", flowName, testBed.realm);
    await login(page, { to: toAuthentication({ realm: testBed.realm }) });

    await clickTableRowItem(page, flowName);
    await addExecution(
      page,
      flowName + " forms",
      "reset-credentials-choose-user",
    );

    await assertNotificationMessage(page, "Flow successfully updated");
    await assertRowExists(page, "Choose User");
  });

  test("adds a condition", async ({ page }) => {
    await using testBed = await createTestBed();

    await adminClient.copyFlow("browser", flowName, testBed.realm);
    await login(page, { to: toAuthentication({ realm: testBed.realm }) });

    await clickTableRowItem(page, flowName);

    await addCondition(
      page,
      flowName + " Browser - Conditional 2FA",
      "conditional-user-role",
    );

    await assertNotificationMessage(page, "Flow successfully updated");
  });

  test("adds a sub-flow", async ({ page }) => {
    await using testBed = await createTestBed();

    await adminClient.copyFlow("browser", flowName, testBed.realm);
    await login(page, { to: toAuthentication({ realm: testBed.realm }) });

    await clickTableRowItem(page, flowName);

    const name = "SubFlow";
    await addSubFlow(page, flowName + " Browser - Conditional 2FA", name);

    await assertNotificationMessage(page, "Flow successfully updated");
    await assertRowExists(page, name);
  });

  test("removes an execution", async ({ page }) => {
    await using testBed = await createTestBed();

    await adminClient.copyFlow("browser", flowName, testBed.realm);
    await login(page, { to: toAuthentication({ realm: testBed.realm }) });

    await clickTableRowItem(page, flowName);

    const name = "Cookie";
    await assertRowExists(page, name);

    await clickDeleteRow(page, name);
    await confirmModal(page);
    await assertRowExists(page, "Cookie", false);
  });

  test("clears an execution config", async ({ page }) => {
    await using testBed = await createTestBed();

    await adminClient.copyFlow("browser", flowName, testBed.realm);
    await login(page, { to: toAuthentication({ realm: testBed.realm }) });

    await clickTableRowItem(page, flowName);

    const name = "Identity Provider Redirector";
    await openExecutionConfig(page, name);
    const dialog = page.getByRole("dialog");
    await dialog.getByTestId("alias").fill("redirector-config");
    await dialog.getByTestId("default.reference.value").fill("reference");
    await dialog.getByTestId("save").click();
    await assertNotificationMessage(page, "Successfully saved the config");

    await openExecutionConfig(page, name);
    await dialog.getByTestId("clear").click();
    // Wait for the clear action to finish and close the modal before reopening.
    await expect(dialog.getByTestId("alias")).toBeHidden();

    await openExecutionConfig(page, name);
    await expect(dialog.getByTestId("alias")).toHaveValue("");
    await expect(dialog.getByTestId("alias")).toBeEnabled();
    await expect(dialog.getByTestId("default.reference.value")).toHaveValue("");
    await expect(dialog.getByTestId("clear")).toBeHidden();
  });

  test("sets as default in action menu", async ({ page }) => {
    await using testBed = await createTestBed();

    await adminClient.copyFlow("browser", flowName, testBed.realm);
    await login(page, { to: toAuthentication({ realm: testBed.realm }) });

    await clickTableRowItem(page, flowName);
    await selectActionToggleItem(page, "Bind flow");

    // set as default
    await fillBindFlowModal(page, "Direct grant flow");
    await clickSaveButton(page);
    await assertNotificationMessage(page, "Flow successfully updated");
    await expect(page.getByText("Default")).toBeVisible();

    // unset as default
    await goToAuthentication(page);

    await clickTableRowItem(page, "direct grant");
    await selectActionToggleItem(page, "Bind flow");
    await fillBindFlowModal(page, "Direct grant flow");
    await clickSaveButton(page);
    // Wait for the save to finish, otherwise the realm is deleted while the request is in flight.
    await assertNotificationMessage(page, "Flow successfully updated");
  });

  test("drags and drops execution", async ({ page }) => {
    test.setTimeout(60_000);
    await using testBed = await createTestBed();

    await adminClient.copyFlow("browser", flowName, testBed.realm);
    await login(page, { to: toAuthentication({ realm: testBed.realm }) });

    await clickTableRowItem(page, flowName);
    const moved = await dragExecutionAboveExecution(
      page,
      "Identity Provider Redirector",
      "Kerberos",
    );
    expect(moved, "Expected drag interaction to reorder execution rows").toBe(
      true,
    );

    await assertNotificationMessage(page, "Flow successfully updated");
  });

  test("keeps a flow with an unavailable provider manageable", async ({
    page,
  }) => {
    const orphanFlowName = "orphan provider flow";
    const orphanProvider = "orphan-authenticator-missing";
    await using testBed = await createTestBed({
      authenticationFlows: [
        {
          alias: orphanFlowName,
          providerId: "basic-flow",
          topLevel: true,
          builtIn: false,
          authenticationExecutions: [
            {
              authenticator: orphanProvider,
              requirement: "REQUIRED",
              priority: 0,
              autheticatorFlow: false,
              userSetupAllowed: false,
            },
          ],
        },
      ],
    });

    await login(page, { to: toAuthentication({ realm: testBed.realm }) });
    await clickTableRowItem(page, orphanFlowName);

    const row = page
      .getByRole("treegrid", { name: "Flows" })
      .getByRole("row")
      .filter({ hasText: orphanProvider });

    await expect(
      page.getByTestId(`${orphanProvider}-provider-unavailable`),
    ).toBeVisible();
    await expect(row.getByRole("button", { name: "Settings" })).toHaveCount(0);

    await row
      .locator(".keycloak__authentication__requirement-dropdown")
      .click();
    await page.getByRole("option", { name: "Disabled" }).click();
    await assertNotificationMessage(page, "Flow successfully updated");
  });

  test("edits flow details", async ({ page }) => {
    await using testBed = await createTestBed();

    await adminClient.copyFlow("browser", flowName, testBed.realm);
    await login(page, { to: toAuthentication({ realm: testBed.realm }) });

    await clickTableRowItem(page, flowName);

    await selectActionToggleItem(page, "Edit info");

    const newName = "New flow name";
    await fillDuplicateFlowModal(page, newName, "Other description");
    await assertNotificationMessage(page, "Flow successfully updated");
    await expect(page.locator(`text="${newName}"`)).toBeVisible();
  });
});

test.describe("Required actions", () => {
  test("enables delete account", async ({ page }) => {
    await using testBed = await createTestBed();

    await login(page, {
      to: toAuthentication({ realm: testBed.realm, tab: "required-actions" }),
    });

    const action = "Delete Account";
    await clickSwitchPolicy(page, action);
    await assertNotificationMessage(
      page,
      "Updated required action successfully",
    );
    await assertSwitchPolicyChecked(page, action);
  });

  test("registers an unregistered action", async ({ page }) => {
    await using testBed = await createTestBed();

    await login(page, {
      to: toAuthentication({ realm: testBed.realm, tab: "required-actions" }),
    });

    const action = "Verify Profile";
    await assertSwitchPolicyChecked(page, action);
    await assertDefaultSwitchPolicyEnabled(page, action);
    await clickSwitchPolicy(page, action);
    await assertNotificationMessage(
      page,
      "Updated required action successfully",
    );
    await clickSwitchPolicy(page, action);
    await assertNotificationMessage(
      page,
      "Updated required action successfully",
    );
    await assertSwitchPolicyChecked(page, action);
    await assertDefaultSwitchPolicyEnabled(page, action);
  });

  test("sets action as default", async ({ page }) => {
    await using testBed = await createTestBed();

    await login(page, {
      to: toAuthentication({ realm: testBed.realm, tab: "required-actions" }),
    });

    const action = "Configure OTP";
    await clickDefaultSwitchPolicy(page, action);
    await assertNotificationMessage(
      page,
      "Updated required action successfully",
    );
    await assertSwitchPolicyChecked(page, action);
  });
});

test.describe("Password policies tab", () => {
  test("adds password policies", async ({ page }) => {
    await using testBed = await createTestBed();

    await login(page, {
      to: toAuthentication({ realm: testBed.realm, tab: "policies" }),
    });

    await assertEmptyTable(page);
    await addPolicy(page, "Not Recently Used");
    await clickSaveButton(page);
    await assertNotificationMessage(
      page,
      "Password policies successfully updated",
    );
  });

  test("adds password policies with only view-realm and manage-realm", async ({
    page,
  }) => {
    await using testBed = await createTestBed({ enabled: true });
    const user = {
      username: "realm-manager",
      password: "realm-manager",
    };
    const { id } = await adminClient.createUser({
      realm: testBed.realm,
      username: user.username,
      enabled: true,
      email: "realm-manager@example.com",
      firstName: "Realm",
      lastName: "Manager",
      credentials: [{ type: "password", value: user.password }],
    });
    await adminClient.addClientRoleToUser(
      id!,
      "realm-management",
      ["view-realm", "manage-realm"],
      testBed.realm,
    );

    await login(page, { realm: testBed.realm, ...user });

    await expect(page.getByTestId("nav-item-clients")).toBeHidden();
    await goToAuthentication(page);
    await goToPoliciesTab(page);
    await addPolicy(page, "Not Recently Used");
    await clickSaveButton(page);
    await assertNotificationMessage(
      page,
      "Password policies successfully updated",
    );

    await goToAuthentication(page);
    await goToCreateItem(page);
    await fillCreateForm(page, "Realm manager flow", "", "Basic flow");
    await assertNotificationMessage(page, "Flow created");
    // The toast shows on the forbidden page too; the header is the flow's own page.
    await expect(page.getByTestId("view-header")).toHaveText(
      "Realm manager flow",
    );
  });
});

test.describe("Accessibility tests for authentication", () => {
  test("passes accessibility checks on main page", async ({ page }) => {
    await using testBed = await createTestBed();

    await login(page, { to: toAuthentication({ realm: testBed.realm }) });

    await assertAxeViolations(page);
  });

  test("passes a11y checks on creating flow form", async ({ page }) => {
    await using testBed = await createTestBed();

    await login(page, { to: toAuthentication({ realm: testBed.realm }) });

    await goToCreateItem(page);

    await assertAxeViolations(page);
    await page.getByTestId("cancel").click();
  });

  test("passes a11y checks when creating flow", async ({ page }) => {
    await using testBed = await createTestBed();

    await login(page, { to: toAuthentication({ realm: testBed.realm }) });

    const flowName = "Test Flow";
    await goToCreateItem(page);
    await fillCreateForm(
      page,
      flowName,
      "Some nice description about what this flow does",
      "Client flow",
    );
    await assertAxeViolations(page);
  });

  test("passes a11y checks on flow details page", async ({ page }) => {
    await using testBed = await createTestBed();

    await login(page, { to: toAuthentication({ realm: testBed.realm }) });

    await clickTableRowItem(page, "reset credentials");
    await assertAxeViolations(page);
  });

  test("passes a11y checks on required actions tab", async ({ page }) => {
    await using testBed = await createTestBed();

    await login(page, { to: toAuthentication({ realm: testBed.realm }) });

    await goToRequiredActions(page);
    await assertAxeViolations(page);
  });

  test("passes a11y checks on password policy tab", async ({ page }) => {
    await using testBed = await createTestBed();

    await login(page, { to: toAuthentication({ realm: testBed.realm }) });

    await goToPoliciesTab(page);
    await assertAxeViolations(page);
  });

  test("passes a11y checks when adding policy", async ({ page }) => {
    await using testBed = await createTestBed();

    await login(page, { to: toAuthentication({ realm: testBed.realm }) });

    await goToPoliciesTab(page);
    await addPolicy(page, "Not Recently Used");
    await assertAxeViolations(page);
  });

  test("passes a11y checks on otp policy tab", async ({ page }) => {
    await using testBed = await createTestBed();

    await login(page, { to: toAuthentication({ realm: testBed.realm }) });

    await goToOTPPolicyTab(page);
    await assertAxeViolations(page);
  });

  test("passes a11y checks on WebAuthn Policies tab", async ({ page }) => {
    await using testBed = await createTestBed();

    await login(page, { to: toAuthentication({ realm: testBed.realm }) });

    await goToWebAuthnTab(page);
    await assertAxeViolations(page);
  });

  test("passes a11y checks on CIBA Policy tab", async ({ page }) => {
    await using testBed = await createTestBed();

    await login(page, { to: toAuthentication({ realm: testBed.realm }) });

    await goToCIBAPolicyTab(page);
    await assertAxeViolations(page);
  });
});
