import { test, expect } from "@playwright/test";
import { v4 as uuid } from "uuid";
import adminClient from "../utils/AdminClient.ts";
import { switchOff, switchOn } from "../utils/form.ts";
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

test.describe.serial("OIDC identity provider issuer warning", () => {
  const issuerWarning = "Setting an issuer is strongly recommended.";
  const issuer = "https://issuer.example.com";
  const secret = "123";

  test.describe("create form", () => {
    const alias = `issuer-warning-${uuid()}`;

    test.beforeEach(async ({ page }) => {
      await login(page, {
        to: { pathname: `/${realmName}/identity-providers/oidc/add` },
      });
      await switchOff(page, "#kc-discovery-endpoint-switch");
    });

    test.afterAll(() => adminClient.deleteIdentityProvider(alias, realmName));

    test("should show the warning until an issuer is entered and again once it is cleared", async ({
      page,
    }) => {
      await expect(page.getByText(issuerWarning)).toBeVisible();

      await page.getByTestId("config.issuer").fill(issuer);
      await expect(page.getByText(issuerWarning)).toBeHidden();

      await page.getByTestId("config.issuer").clear();
      await expect(page.getByText(issuerWarning)).toBeVisible();
    });

    test("should still allow saving without an issuer", async ({ page }) => {
      await page.getByTestId("alias").fill(alias);
      await page
        .getByTestId("config.authorizationUrl")
        .fill("https://idp.example.com/auth");
      await page
        .getByTestId("config.tokenUrl")
        .fill("https://idp.example.com/token");
      await page.getByTestId("config.clientId").fill("client");
      await page.getByTestId("config.clientSecret").fill(secret);
      await expect(page.getByText(issuerWarning)).toBeVisible();

      await page.getByTestId("createProvider").click();
      await assertNotificationMessage(
        page,
        "Identity provider successfully created",
      );
    });
  });

  test.describe("edit form", () => {
    const oidcProviderName = "OpenID Connect v1.0";
    const alias = `edit-issuer-warning-${uuid()}`;

    test.afterEach(() => adminClient.deleteIdentityProvider(alias, realmName));

    test("should show the warning for a provider without an issuer", async ({
      page,
    }) => {
      await adminClient.createIdentityProvider(
        oidcProviderName,
        alias,
        realmName,
      );
      await login(page, {
        to: { pathname: `/${realmName}/identity-providers` },
      });
      await clickTableRowItem(page, oidcProviderName);

      await expect(page.getByTestId("config.issuer")).toHaveValue("");
      await expect(page.getByText(issuerWarning)).toBeVisible();

      await page.getByTestId("config.issuer").fill(issuer);
      await expect(page.getByText(issuerWarning)).toBeHidden();
    });

    test("should not show the warning for a provider with an issuer and show it once cleared", async ({
      page,
    }) => {
      await adminClient.createIdentityProvider(
        oidcProviderName,
        alias,
        realmName,
        { issuer },
      );
      await login(page, {
        to: { pathname: `/${realmName}/identity-providers` },
      });
      await clickTableRowItem(page, oidcProviderName);

      await expect(page.getByTestId("config.issuer")).toHaveValue(issuer);
      await expect(page.getByText(issuerWarning)).toBeHidden();

      await page.getByTestId("config.issuer").clear();
      await expect(page.getByText(issuerWarning)).toBeVisible();
    });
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
