import { test, expect } from "@playwright/test";
import { v4 as uuid } from "uuid";
import adminClient from "../utils/AdminClient.ts";
import { switchOn } from "../utils/form.ts";
import { login } from "../utils/login.ts";
import { assertNotificationMessage } from "../utils/masthead.ts";
import { clickTableRowItem } from "../utils/table.ts";
import {
  addMapper,
  assertAuthorizationUrl,
  assertInvalidUrlNotification,
  assertJwksUrlExists,
  assertOnMappingPage,
  assertPkceMethodExists,
  clickCancelMapper,
  clickRevertButton,
  clickSaveButton,
  clickSaveMapper,
  createOIDCProvider,
  goToMappersTab,
  reenterClientSecret,
  setUrl,
} from "./main.ts";

const realmName = `idp-oidc-${uuid()}`;

test.beforeAll(() => adminClient.createRealm(realmName));

test.afterAll(() => adminClient.deleteRealm(realmName));

test.describe.serial("OIDC identity provider test", () => {
  const oidcProviderName = "oidc";
  const secret = "123";

  test.beforeEach(async ({ page }) => {
    await login(page, { to: { pathname: `/${realmName}/identity-providers` } });
  });

  test("should create an OIDC provider using discovery url", async ({
    page,
  }) => {
    await createOIDCProvider(page, oidcProviderName, secret);
    await assertNotificationMessage(
      page,
      "Identity provider successfully created",
    );
    await assertAuthorizationUrl(page);

    await setUrl(page, "authorization", "invalid");
    await clickSaveButton(page);
    await assertInvalidUrlNotification(page, "authorization");
    await clickRevertButton(page);
    await assertAuthorizationUrl(page);

    // Changing token destination fields clears the masked client secret; re-enter it to save.
    await setUrl(page, "token", "invalid");
    await reenterClientSecret(page, secret);
    await clickSaveButton(page);
    await assertInvalidUrlNotification(page, "token");
    await clickRevertButton(page);

    await setUrl(page, "tokenIntrospection", "invalid");
    await reenterClientSecret(page, secret);
    await clickSaveButton(page);
    await assertInvalidUrlNotification(page, "tokenIntrospection");
    await clickRevertButton(page);

    await assertJwksUrlExists(page);
    await page.getByText("Use JWKS URL").click();
    await assertJwksUrlExists(page, false);

    await assertPkceMethodExists(page, false);
    await switchOn(page, "#config\\.pkceEnabled");
    await assertPkceMethodExists(page);

    await clickSaveButton(page);
    await expect(page.getByText("Required field")).toBeVisible();

    await switchOn(page, "#config\\.useJwksUrl");
    await assertJwksUrlExists(page, true);
    await clickSaveButton(page);

    await assertNotificationMessage(page, "Provider successfully updated");
  });
});

test.describe.serial("Edit OIDC Provider", () => {
  const oidcProviderName = "OpenID Connect v1.0";
  const alias = `edit-oidc-${uuid()}`;

  test.beforeEach(async ({ page }) => {
    await adminClient.createIdentityProvider(
      oidcProviderName,
      alias,
      realmName,
    );
    await login(page, { to: { pathname: `/${realmName}/identity-providers` } });
    await clickTableRowItem(page, oidcProviderName);
  });

  test.afterEach(() => adminClient.deleteIdentityProvider(alias, realmName));

  test("should add OIDC mapper of type Attribute Importer", async ({
    page,
  }) => {
    const mapperName = "OIDC Attribute Importer";
    await goToMappersTab(page);
    await addMapper(page, "oidc-user-attribute", mapperName);
    await clickSaveMapper(page);
    await expect(
      page.getByRole("row", {
        name: new RegExp(mapperName, "i"),
      }),
    ).toBeVisible();
  });

  test("should add OIDC mapper of type Claim To Role", async ({ page }) => {
    const mapperName = "OIDC Claim to Role";
    await goToMappersTab(page);
    await addMapper(page, "oidc-role", mapperName);
    await clickSaveMapper(page);
    await expect(
      page.getByRole("row", {
        name: new RegExp(mapperName, "i"),
      }),
    ).toBeVisible();
  });

  test("should cancel the addition of the OIDC mapper", async ({ page }) => {
    await goToMappersTab(page);
    await addMapper(page, "oidc-role", "OIDC Claim to Role");
    await clickCancelMapper(page);
    await assertOnMappingPage(page);
  });
});

test.describe("OIDC provider details page", () => {
  const oidcProviderName = "OpenID Connect v1.0";
  const alias = `details-oidc-${uuid()}`;

  test.beforeEach(async ({ page }) => {
    await adminClient.createIdentityProvider(
      oidcProviderName,
      alias,
      realmName,
    );
    await login(page, { to: { pathname: `/${realmName}/identity-providers` } });
  });

  test.afterEach(() => adminClient.deleteIdentityProvider(alias, realmName));

  test("should fetch the provider only once", async ({ page }) => {
    const providerRequests: string[] = [];
    page.on("request", (request) => {
      const { pathname } = new URL(request.url());
      if (
        request.method() === "GET" &&
        pathname.endsWith(`/identity-provider/instances/${alias}`)
      ) {
        providerRequests.push(request.url());
      }
    });

    await clickTableRowItem(page, oidcProviderName);
    // The header shows the name only once it has the provider, so any second
    // request has been sent by the time these pass.
    await expect(page.getByTestId("view-header")).toHaveText(oidcProviderName);
    await expect(page.getByTestId("displayName")).toHaveValue(oidcProviderName);

    // The dev server serves a development build, where StrictMode runs every
    // effect, and so every fetch, twice.
    const onDevServer =
      (await page.locator('script[src*="@vite/client"]').count()) > 0;
    expect(providerRequests).toHaveLength(onDevServer ? 2 : 1);
  });
});
