import { Page, expect } from "@playwright/test";
import { selectItem, selectMultiItem } from "../utils/form.ts";

export async function clickSaveRealm(page: Page) {
  await page.getByTestId("realmSettingsGeneralTab-save").click();
}

// ---------------------------------------------------------------------------
// Allowed protocol mapper types for client administrators (multi-select)
// ---------------------------------------------------------------------------

const allowedMapperTypesSelect =
  "#attributes\\.allowedProtocolMapperTypesForClientAdministrators";

export function getAllowedMapperTypesLocator(page: Page) {
  return page.locator(allowedMapperTypesSelect);
}

export async function selectAllowedMapperTypes(
  page: Page,
  mapperIds: string[],
) {
  await selectMultiItem(page, allowedMapperTypesSelect, ...mapperIds);
}

export async function clearAllowedMapperTypes(page: Page) {
  // The "×" clear button inside the typeahead input clears all selections.
  await getAllowedMapperTypesLocator(page)
    .locator("button[aria-label='Clear input value']")
    .click();
}

/** Returns the text of every chip currently shown in the multi-select. */
export async function getAllowedMapperTypeChips(page: Page): Promise<string[]> {
  const toggle = getAllowedMapperTypesLocator(page);
  // PF6 replaced Chip with Label; selections render as .pf-v6-c-label__text.
  const chips = toggle.locator(".pf-v6-c-label__text");
  // Wait for at least one chip to be visible before collecting all text.
  await chips.first().waitFor({ state: "visible" });
  const texts = await chips.allTextContents();
  return texts.map((t) => t.trim()).filter(Boolean);
}

function getDisplayName(page: Page) {
  return page.getByTestId("displayName");
}

export async function fillDisplayName(page: Page, value: string) {
  await getDisplayName(page).fill(value);
}

export async function assertDisplayName(page: Page, value: string) {
  await expect(getDisplayName(page)).toHaveValue(value);
}

function getFrontendURL(page: Page) {
  return page.getByTestId("attributes.frontendUrl");
}

export async function fillFrontendURL(page: Page, value: string) {
  await getFrontendURL(page).fill(value);
}

export async function assertFrontendURL(page: Page, value: string) {
  await expect(getFrontendURL(page)).toHaveValue(value);
}

export async function fillRequireSSL(page: Page, value: string) {
  await selectItem(page, "#sslRequired", value);
}

export async function assertRequireSSL(page: Page, value: string) {
  await expect(page.locator("#sslRequired")).toHaveText(value);
}

export async function clickRevertButton(page: Page) {
  await page.getByTestId("realmSettingsGeneralTab-revert").click();
}
