import { expect, test } from "@playwright/test";

import { login } from "./support/actions.ts";
import { createTestBed } from "./support/testbed.ts";

test.describe("DPoP-bound console tokens", () => {
  test("Account REST requests send a DPoP proof", async ({ page }) => {
    await using testBed = await createTestBed();

    const accountRequest = page.waitForRequest(
      (request) =>
        request.resourceType() === "fetch" &&
        request.url().includes(`/realms/${testBed.realm}/account`),
    );

    await login(page, testBed.realm);

    const request = await accountRequest;
    expect(request.headers()["authorization"]).toMatch(/^DPoP /);
    expect(request.headers()["dpop"]).toBeTruthy();
  });
});
