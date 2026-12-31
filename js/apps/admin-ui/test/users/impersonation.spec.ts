import { expect, test } from "@playwright/test";
import { toUser } from "../../src/user/routes/User.tsx";
import { createTestBed } from "../support/testbed.ts";
import adminClient from "../utils/AdminClient.ts";
import { SERVER_URL } from "../utils/constants.ts";
import { login } from "../utils/login.ts";
import { selectActionToggleItem } from "../utils/masthead.ts";
import { confirmModal } from "../utils/modal.ts";

// Same server under another host name, so the realm runs on another origin than the admin console.
const realmUrl = SERVER_URL.replace("localhost", "127.0.0.1");

test.describe("Impersonation", () => {
  test("starts the session on the host of the user's realm", async ({
    page,
  }) => {
    await using testBed = await createTestBed({
      enabled: true,
      attributes: { frontendUrl: realmUrl },
    });
    const user = await adminClient.createUser({
      realm: testBed.realm,
      username: "impersonated-user",
      email: "impersonated-user@example.com",
      firstName: "Impersonated",
      lastName: "User",
      enabled: true,
    });

    await login(page, {
      to: toUser({ realm: testBed.realm, id: user.id!, tab: "settings" }),
    });
    await selectActionToggleItem(page, "Impersonate");
    const popup = page.waitForEvent("popup");
    await confirmModal(page);
    const account = await popup;

    await expect(account).toHaveURL(
      `${realmUrl}/realms/${testBed.realm}/account`,
    );
    await expect(account.getByText("Impersonated User").first()).toBeVisible();
  });
});
