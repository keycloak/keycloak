import { expect, Page } from "@playwright/test";

export async function assertModalTitle(page: Page, title: string) {
  await expect(page.getByText(title, { exact: true })).toBeVisible();
}

export async function assertModalMessage(page: Page, message: string) {
  await expect(page.getByText(message, { exact: true })).toBeVisible();
}

export async function confirmModal(page: Page) {
  // PF6 keeps closed modals in the DOM briefly for exit animations, and nested
  // confirms (e.g. set-password → save-password) can overlap. Prefer the
  // topmost visible confirm button.
  await page.getByTestId("confirm").filter({ visible: true }).last().click();
}

export async function cancelModal(page: Page) {
  await page.getByTestId("cancel").filter({ visible: true }).last().click();
}

export async function clickAdd(page: Page) {
  await page.getByTestId("add").click();
}
