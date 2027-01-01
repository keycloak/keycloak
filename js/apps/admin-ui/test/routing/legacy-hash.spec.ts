import { expect, test } from "@playwright/test";

import { SERVER_URL } from "../utils/constants.ts";
import { login } from "../utils/login.ts";

test.describe("Legacy hash routes", () => {
  test("migrates #/ bookmarks to the browser-router pathname", async ({
    page,
  }) => {
    await login(page);

    // Leave the console document first. A same-path goto that only changes the
    // hash does not remount the app, so migrateLegacyHashRoute would not run.
    await page.goto("about:blank");
    await page.goto(`${SERVER_URL}/admin/master/console/#/master/clients`);

    await expect(page).toHaveURL(
      /\/admin\/master\/console\/master\/clients\/?$/,
    );
    await expect(page).not.toHaveURL(/#\//);
    await expect(page.getByTestId("createClient")).toBeVisible();
  });
});
