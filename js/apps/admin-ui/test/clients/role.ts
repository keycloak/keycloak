import { expect, type Page } from "@playwright/test";
import {
  pickRoleType,
  confirmModalAssign,
  pickRole,
  type RoleType,
} from "../utils/roles.ts";

export async function goToRolesTab(page: Page) {
  await page.getByTestId("rolesTab").click();
}

export async function goToCreateRoleFromEmptyState(page: Page) {
  await page.getByTestId("no-roles-for-this-client-empty-action").click();
}

export async function goToCreateRole(page: Page) {
  await page.getByTestId("create-role").click();
}

function getDescription(page: Page) {
  return page.getByTestId("description");
}

export async function fillRoleData(page: Page, name: string, description = "") {
  const nameInput = page.getByTestId("name");
  await nameInput.waitFor();
  const isDisabled = await nameInput.isDisabled();
  if (!isDisabled) {
    await nameInput.fill(name);
  }
  const descriptionField = getDescription(page);
  await expect(descriptionField).toBeEditable();
  await descriptionField.fill(description);
  await expect(descriptionField).toHaveValue(description);
}

export async function assertDescriptionValue(page: Page, value: string) {
  // After save the form may remount from the server response; poll until it settles.
  await expect
    .poll(async () => getDescription(page).inputValue(), { timeout: 15_000 })
    .toBe(value);
}

export async function goToAssociatedRolesTab(page: Page) {
  await page.getByTestId("associatedRolesTab").click();
}

export async function addAssociatedRoles(
  page: Page,
  roleName: string,
  roleType: RoleType = "roles",
) {
  await pickRoleType(page, roleType);
  await pickRole(page, roleName, true);
  await confirmModalAssign(page);
}
