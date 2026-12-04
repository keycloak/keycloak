import type ResourceRepresentation from "@keycloak/keycloak-admin-client/lib/defs/resourceRepresentation.js";
import type ScopeRepresentation from "@keycloak/keycloak-admin-client/lib/defs/scopeRepresentation.js";
import { type Page, expect } from "@playwright/test";
import { clickRowKebabItem, getRowByCellText } from "../utils/table.ts";
import { confirmModal } from "../utils/modal.ts";
import { selectClient } from "../utils/form.ts";
import type PolicyRepresentation from "@keycloak/keycloak-admin-client/lib/defs/policyRepresentation.js";

export async function goToAuthorizationTab(page: Page) {
  await page.getByTestId("authorizationTab").click();
}

export async function goToResourcesSubTab(page: Page) {
  await page.getByTestId("authorizationResources").click();
}

export async function setPolicy(page: Page, policy: string) {
  await page.getByTestId(policy).click();
}

export async function clickAuthenticationSaveButton(page: Page) {
  await page.getByTestId("authenticationSettings-save").click();
}

export async function assertResource(page: Page, name: string) {
  await expect(getRowByCellText(page, name)).toBeVisible();
}

export async function createResource(
  page: Page,
  resource: ResourceRepresentation,
) {
  await page
    .locator(
      '[data-testid="createResource"], [data-testid="no-resources-empty-action"]',
    )
    .click();
  await fillForm(page, resource);
}

export async function assertEmptyStateNotVisible(page: Page) {
  await expect(page.getByTestId("empty-state")).toBeHidden();
}

export async function assertTableIsPopulated(page: Page) {
  await expect(page.locator("tbody tr").first()).toBeVisible();
}

export async function assertRowNotVisible(page: Page, name: string) {
  await expect(page.getByText(name, { exact: true })).toBeHidden();
}

export async function clickNextPage(page: Page) {
  await page.getByLabel("Go to next page").first().click();
}

export async function fillForm(
  page: Page,
  resource:
    | ResourceRepresentation
    | ScopeRepresentation
    | PolicyRepresentation
    | { [key: string]: string },
) {
  for (const [key, value] of Object.entries(resource)) {
    if (Array.isArray(value)) {
      for (let index = 0; index < value.length; index++) {
        const v = value[index];
        await page.getByTestId(`${key}${index}`).fill(v);
        await page.getByTestId("uris-addValue").click();
      }
    } else {
      await page.getByTestId(key).fill(value);
    }
  }
}

export async function goToScopesSubTab(page: Page) {
  await page.getByTestId("authorizationScopes").click();
}

export async function createAuthorizationScope(
  page: Page,
  scope: ScopeRepresentation,
) {
  await page.getByTestId("no-authorization-scopes-empty-action").click();
  await fillForm(page, scope);
}

export async function goToPoliciesSubTab(page: Page) {
  await page.getByTestId("authorizationPolicies").click();
}

export async function createPolicy(
  page: Page,
  type: string,
  policy: { [key: string]: string },
) {
  await page
    .locator(
      '[data-testid="createPolicy"], [data-testid="no-policies-empty-action"]',
    )
    .click();
  await page.getByRole("gridcell", { name: type, exact: true }).click();
  await fillForm(page, policy);
}

export async function deletePolicy(page: Page, policyName: string) {
  await clickRowKebabItem(page, policyName, "Delete");
  await confirmModal(page);
}

export async function openDeletePolicyDialog(page: Page, policyName: string) {
  await clickRowKebabItem(page, policyName, "Delete");
}

export async function assertDeletePolicyRemovedDependents(
  page: Page,
  names: string[],
) {
  const alert = page.getByTestId("delete-policy-removed-alert");
  await expect(alert).toBeVisible();
  for (const name of names) {
    await expect(alert.getByText(name, { exact: true })).toBeVisible();
  }
}

export async function assertDeletePolicyKeptDependents(
  page: Page,
  names: string[],
) {
  const alert = page.getByTestId("delete-policy-kept-alert");
  await expect(alert).toBeVisible();
  for (const name of names) {
    await expect(alert.getByText(name, { exact: true })).toBeVisible();
  }
}

export async function inputClient(page: Page, clientName: string) {
  await selectClient(page, clientName);
}

export async function goToPermissionsSubTab(page: Page) {
  await page.getByTestId("authorizationPermissions").click();
}

export async function createPermission(
  page: Page,
  type: string,
  permission: PolicyRepresentation,
) {
  const dropdown = page.getByTestId("permissionCreateDropdown");
  const hasDropdown = (await dropdown.count()) > 0;

  if (hasDropdown) {
    await dropdown.click();
  }

  await page.getByTestId(`create-${type}`).click();
  await fillForm(page, permission);
}

export async function selectResource(page: Page, resourceName: string) {
  await page.locator("#resources").getByLabel("Menu toggle").click();
  await page.getByRole("option", { name: resourceName }).click();
}

export async function goToEvaluateSubTab(page: Page) {
  await page.getByTestId("authorizationEvaluate").click();
}

export function getEvaluateResourceKeyInput(page: Page, rowIndex = 0) {
  return page
    .locator(`#resources\\.${rowIndex}\\.key`)
    .getByRole("combobox", { name: "Select or type a key" });
}

// The evaluate form renders several selects, so option queries have to be
// scoped to the key select rather than run against the whole page.
export function getEvaluateResourceKeyOptions(page: Page, rowIndex = 0) {
  return page
    .locator(".kc-attribute-key-selectable")
    .nth(rowIndex)
    .getByRole("option");
}

export async function goToExportSubTab(page: Page) {
  await page.getByTestId("authorizationExport").click();
}

export async function clickCopyButton(page: Page) {
  await page.getByTestId("authorization-export-copy").click();
}

export async function assertClipboardHasText(page: Page) {
  const clipboardText = await page.evaluateHandle(() =>
    navigator.clipboard.readText(),
  );
  await expect(page.getByTestId("authorization-export-code-editor")).toHaveText(
    await clipboardText.jsonValue(),
  );
}

export async function assertDownload(page: Page) {
  const downloadPromise = page.waitForEvent("download");

  await page.getByTestId("authorization-export-download").click();

  const download = await downloadPromise;
  expect(download.suggestedFilename()).toBeDefined();
}

// The server renames an evaluated resource to "<name> with scopes [...]", so
// match on the start of the cell text rather than the exact resource name.
export async function expandEvaluateResource(page: Page, resourceName: string) {
  await page
    .getByRole("row")
    .filter({
      has: page.getByRole("gridcell", { name: new RegExp(`^${resourceName}`) }),
    })
    .getByRole("button", { name: "Details" })
    .click();
}

// The permission table is nested inside the expanded resource row, so take
// the closest row around the permission link, not any row containing it.
export function getEvaluatePermissionRow(page: Page, permissionName: string) {
  return page
    .getByRole("link", { name: permissionName, exact: true })
    .locator("xpath=ancestor::tr[1]");
}

// Cells of an expanded permission row: expand toggle, permission, result,
// decision strategy, granted scopes, denied scopes.
export async function assertEvaluatePermissionScopes(
  page: Page,
  permissionName: string,
  expected: { status: string; granted: string; denied: string },
) {
  const cells = getEvaluatePermissionRow(page, permissionName).getByRole(
    "gridcell",
  );

  await expect(cells.nth(2)).toHaveText(expected.status);
  await expect(cells.nth(4)).toHaveText(expected.granted);
  await expect(cells.nth(5)).toHaveText(expected.denied);
}
