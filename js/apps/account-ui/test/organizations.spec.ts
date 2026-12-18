import { expect, type Page, test } from "@playwright/test";
import { login } from "./support/actions.ts";
import { createTestBed } from "./support/testbed.ts";

async function openOrganizations(page: Page, realm: string, count: number) {
  const organizations = Array.from({ length: count }, (_, index) => ({
    id: String(index + 1),
    name: `Organization ${index + 1}`,
    description: index === 0 ? "Operations" : undefined,
    enabled: true,
  }));

  await page.route(`**/realms/${realm}/account/organizations`, (route) =>
    route.fulfill({ json: organizations }),
  );

  await login(page, realm);
  await page.getByTestId("organizations").click();
}

test.describe("Organizations", () => {
  test("filters by organization name and clears the search from the empty state", async ({
    page,
  }) => {
    await using testBed = await createTestBed({ organizationsEnabled: true });
    await openOrganizations(page, testBed.realm, 1);

    const main = page.getByRole("main");
    const filter = main.getByPlaceholder("Filter by name...");
    const table = page.getByRole("grid", { name: "List of organizations" });
    await expect(
      table.getByRole("gridcell", { name: "Organization 1" }),
    ).toBeVisible();
    await expect(table.getByRole("columnheader")).toHaveText([
      "Name",
      "Domains",
      "Description",
    ]);
    await expect(main.getByRole("button", { name: "Refresh" })).toHaveCount(0);
    await expect(main.getByRole("separator")).toHaveCount(0);
    await expect(
      main.getByRole("navigation", { name: /pagination/i }),
    ).toHaveCount(1);

    await filter.fill("Operations");
    await filter.press("Enter");
    await expect(
      main.getByText("No search results", { exact: true }),
    ).toBeVisible();
    await main.getByRole("button", { name: "Clear all filters" }).click();
    await expect(filter).toBeEmpty();
    await expect(
      table.getByRole("gridcell", { name: "Organization 1" }),
    ).toBeVisible();
  });

  test("keeps the top pager available when all organizations fit on one page", async ({
    page,
  }) => {
    await using testBed = await createTestBed({ organizationsEnabled: true });
    await openOrganizations(page, testBed.realm, 14);

    const pager = page.getByRole("navigation", { name: /pagination/i });
    const pageSize = page
      .getByTestId("table-toolbar")
      .getByRole("button", { name: /^\d+ - \d+$/ });
    const rows = page
      .getByRole("grid", { name: "List of organizations" })
      .locator("tbody")
      .getByRole("row");

    await expect(pager).toHaveCount(1);
    await expect(pager).toHaveAccessibleName(/pagination top/i);

    await pager.getByRole("button", { name: "Go to next page" }).click();
    await expect(rows).toHaveCount(4);
    await pageSize.click();
    await page.getByText("20 per page", { exact: true }).click();
    await expect(rows).toHaveCount(14);
    await expect(pager).toHaveCount(1);

    await pageSize.click();
    await page.getByText("10 per page", { exact: true }).click();
    await expect(rows).toHaveCount(10);
    await expect(
      pager.getByRole("button", { name: "Go to next page" }),
    ).toBeEnabled();
  });
});
