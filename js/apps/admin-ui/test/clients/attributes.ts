import { type Page, expect } from "@playwright/test";
import { assertNotificationMessage } from "../utils/masthead.ts";

export async function goToAttributesTab(page: Page) {
  await page.getByTestId("attributesTab").click();
  // Waits for either the first row or the empty state, so row counts are read after the form is populated.
  await expect(
    page
      .getByTestId("customAttributes-key")
      .first()
      .or(page.getByTestId("customAttributes-empty-state")),
  ).toBeVisible();
}

export async function addAttribute(page: Page, name: string, value?: string) {
  const keys = page.getByTestId("customAttributes-key");
  const index = await keys.count();
  await page.getByTestId("customAttributes-add-row").click();
  await expect(keys).toHaveCount(index + 1);
  await keys.nth(index).fill(name);
  if (value !== undefined) {
    await page.getByTestId("customAttributes-value").nth(index).fill(value);
  }
}

async function readAttributes(page: Page) {
  return await page.getByTestId("customAttributes-key").evaluateAll((inputs) =>
    inputs.map((input) => {
      const row = input as HTMLInputElement;
      return row.value;
    }),
  );
}

export async function removeAttribute(page: Page, name: string) {
  await expect.poll(() => readAttributes(page)).toContain(name);
  const index = (await readAttributes(page)).indexOf(name);
  await page.getByTestId("customAttributes-remove").nth(index).click();
}

export async function assertAttributeValue(
  page: Page,
  name: string,
  value: string,
) {
  await expect.poll(() => readAttributes(page)).toContain(name);
  const index = (await readAttributes(page)).indexOf(name);
  await expect(
    page.getByTestId("customAttributes-value").nth(index),
  ).toHaveValue(value);
}

export async function searchAttributes(page: Page, text: string) {
  await page.getByTestId("attributes-search").locator("input").fill(text);
}

export async function saveAttributes(page: Page) {
  await page.getByTestId("attributes-save").click();
}

export async function assertAttributeRows(
  page: Page,
  rows: { name: string; value: string }[],
) {
  const keys = page.getByTestId("customAttributes-key");
  const values = page.getByTestId("customAttributes-value");
  await expect(keys).toHaveCount(rows.length);
  for (const [index, row] of rows.entries()) {
    await expect(keys.nth(index)).toHaveValue(row.name);
    await expect(values.nth(index)).toHaveValue(row.value);
  }
}

export async function assertAttributeNames(page: Page, names: string[]) {
  const keys = page.getByTestId("customAttributes-key");
  await expect(keys).toHaveCount(names.length);
  await expect
    .poll(async () =>
      (
        await keys.evaluateAll((inputs) =>
          inputs.map((input) => (input as HTMLInputElement).value),
        )
      ).sort(),
    )
    .toEqual([...names].sort());
}

export async function assertInvalidAttributesAlert(page: Page) {
  await assertNotificationMessage(
    page,
    "Custom attributes are invalid. Check the Attributes tab.",
  );
}
