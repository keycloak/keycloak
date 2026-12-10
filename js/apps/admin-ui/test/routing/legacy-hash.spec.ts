import { expect, test } from "@playwright/test";

import { SERVER_URL } from "../utils/constants.ts";
import { login } from "../utils/login.ts";

test.describe("Legacy hash routes", () => {
  test("migrates #/ bookmarks to the browser-router pathname", async ({
    page,
  }) => {
    await login(page);

    await page.goto(`${SERVER_URL}/admin/master/console/#/master/clients`);

    await expect(page).toHaveURL(
      /\/admin\/master\/console\/master\/clients\/?$/,
    );
    await expect(page).not.toHaveURL(/#\//);
    await expect(page.getByTestId("createClient")).toBeVisible();
  });
});
