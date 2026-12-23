import type { Page } from "@playwright/test";
import { confirmModal } from "../utils/modal.ts";
import { clickTableToolbarItem } from "../utils/table.ts";

export async function goToDomains(page: Page) {
  await page.getByTestId("domainsTab").click();
}

export async function goToSettings(page: Page) {
  await page.getByTestId("settingsTab").click();
}

export async function addDomain(page: Page, name: string) {
  await clickTableToolbarItem(page, "Add domain");
  await page.getByRole("dialog").getByTestId("name").fill(name);
  await confirmModal(page);
}
