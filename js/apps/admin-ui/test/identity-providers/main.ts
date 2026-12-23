import { type Page, expect } from "@playwright/test";
import { selectItem } from "../utils/form.ts";
import { assertNotificationMessage } from "../utils/masthead.ts";
import { SERVER_URL } from "../utils/constants.ts";

const discoveryUrl = `${SERVER_URL}/realms/master/.well-known/openid-configuration`;
const authorizationUrl = `${SERVER_URL}/realms/master/protocol/openid-connect/auth`;

const samlDiscoveryUrl = `${SERVER_URL}/realms/master/protocol/saml/descriptor`;

async function clickProviderCard(page: Page, providerName: string) {
  await page.getByTestId(`${providerName}-card`).click();
}

async function fillDiscoveryUrl(page: Page, discoveryUrl: string) {
  await page.getByTestId("discoveryEndpoint").fill(discoveryUrl);
  await expect(page.getByTestId("playwright-result")).toHaveText("success");
}

async function clickAddButton(page: Page) {
  await page.getByTestId("createProvider").click();
}

export async function createOIDCProvider(
  page: Page,
  providerName: string,
  secret: string,
) {
  await clickProviderCard(page, providerName);
  await fillDiscoveryUrl(page, discoveryUrl);
  await page.getByTestId("displayName").fill(providerName);
  await page.getByTestId("config.clientId").fill(providerName);
  await page.getByTestId("config.clientSecret").fill(secret);
  await clickAddButton(page);
}

export async function createKeycloakOIDCProvider(
  page: Page,
  alias: string,
  secret: string,
) {
  await clickProviderCard(page, "keycloak-oidc");
  await fillDiscoveryUrl(page, discoveryUrl);
  await page.getByTestId("alias").fill(alias);
  await page.getByTestId("displayName").fill(alias);
  await page.getByTestId("config.clientId").fill(alias);
  await page.getByTestId("config.clientSecret").fill(secret);
  await clickAddButton(page);
}

export async function createSAMLProvider(
  page: Page,
  providerName: string,
  displayName: string,
) {
  await clickProviderCard(page, providerName);
  await fillDiscoveryUrl(page, samlDiscoveryUrl);
  await page.getByTestId("displayName").fill(displayName);
  await clickAddButton(page);
}

export async function createSPIFFEProvider(
  page: Page,
  providerName: string,
  trustDomain: string,
  bundleEndpoint: string,
) {
  await clickProviderCard(page, providerName);
  await page.getByTestId("config.trustDomain").fill(trustDomain);
  await page.getByTestId("config.bundleEndpoint").fill(bundleEndpoint);
  await clickAddButton(page);
}

export async function createJwtAuthorizationGrantProvider(
  page: Page,
  providerName: string,
  issuer: string,
  jwksUrl: string,
) {
  await clickProviderCard(page, providerName);
  await expect(page.getByTestId("config.useJwksUrl")).toBeChecked();
  await page.getByTestId("config.issuer").fill(issuer);
  await page.getByTestId("config.jwksUrl").fill(jwksUrl);
  await clickAddButton(page);
}

export async function createJwtAuthorizationGrantProviderKey(
  page: Page,
  providerName: string,
  issuer: string,
  keyId: string,
  key: string,
) {
  await clickProviderCard(page, providerName);
  await page.getByTestId("config.issuer").fill(issuer);
  await expect(page.getByTestId("config.useJwksUrl")).toBeChecked();
  await page.getByTestId("config.useJwksUrl").click({ force: true });
  await expect(
    page.getByTestId("config.publicKeySignatureVerifierKeyId"),
  ).toBeVisible();
  await page.getByTestId("config.publicKeySignatureVerifierKeyId").fill(keyId);
  await page.getByTestId("config.publicKeySignatureVerifier").fill(key);
  await clickAddButton(page);
}

function getCurrentAdminConsoleRealms(page: Page) {
  const { pathname } = new URL(page.url());
  const match = /^\/admin\/([^/]+)\/console\/([^/]+)/.exec(pathname);

  return {
    rootRealm: match?.[1] ?? "master",
    realm: match?.[2] ?? "master",
  };
}

export async function createDefaultTrustProvider(
  page: Page,
  alias: string,
  jwksUrl: string,
) {
  const { rootRealm, realm } = getCurrentAdminConsoleRealms(page);

  await page.goto(
    `${SERVER_URL}/admin/${rootRealm}/console/${realm}/identity-providers/default-trust/add`,
  );

  await page.getByTestId("alias").fill(alias);
  await expect(page.getByTestId("config.useJwksUrl")).toBeChecked();
  await page.getByTestId("config.jwksUrl").fill(jwksUrl);
  await clickAddButton(page);

  await assertNotificationMessage(
    page,
    "Identity provider successfully created",
  );
}

export async function createKubernetesProvider(
  page: Page,
  providerName: string,
  issuerUrl: string,
) {
  await clickProviderCard(page, providerName);
  await expect(page.getByTestId("config.issuer")).toBeEnabled();
  await page.getByTestId("config.issuer").fill(issuerUrl);
  await clickAddButton(page);
}

export async function assertAuthorizationUrl(page: Page) {
  await expect(page.getByTestId("config.authorizationUrl")).toHaveValue(
    authorizationUrl,
  );
}

type UrlType =
  | "authorization"
  | "token"
  | "tokenIntrospection"
  | "singleSignOnService"
  | "singleLogoutService";

export async function setUrl(page: Page, urlType: UrlType, value: string) {
  await page.getByTestId(`config.${urlType}Url`).fill(value);
}

export async function reenterClientSecret(page: Page, secret: string) {
  const field = page.getByTestId("config.clientSecret");
  await expect(field).toHaveValue("");
  await field.fill(secret);
  await expect(field).toHaveValue(secret);
}

export async function assertInvalidUrlNotification(
  page: Page,
  urlType: UrlType,
) {
  await assertNotificationMessage(
    page,
    `Could not update the provider. The url [${urlType}${urlType.startsWith("single") ? "U" : "_u"}rl] is malformed`,
  );
}

export async function clickSaveButton(page: Page) {
  await page.getByTestId("idp-details-save").click();
}

export async function clickRevertButton(page: Page) {
  await page.getByTestId("idp-details-revert").click();
}

async function assertElementExists(
  page: Page,
  locator: string,
  exist: boolean = true,
) {
  if (exist) {
    await expect(page.locator(locator)).toBeVisible();
  } else {
    await expect(page.locator(locator)).toBeHidden();
  }
}

export async function assertJwksUrlExists(page: Page, exist: boolean = true) {
  await assertElementExists(page, "[data-testid='config.jwksUrl']", exist);
}

export async function assertPkceMethodExists(
  page: Page,
  exist: boolean = true,
) {
  await assertElementExists(page, "#config\\.pkceMethod", exist);
}

export async function goToMappersTab(page: Page) {
  await page.getByTestId("mappers-tab").click();
}

export async function addMapper(
  page: Page,
  mapperType: string,
  mapperName: string,
) {
  await page.getByTestId("no-mappers-empty-action").click();
  await selectItem(
    page,
    "#identityProviderMapper",
    page.getByTestId(`${mapperType}-idp-mapper`),
  );
  const name = page.getByTestId("name");
  // Fields that load their options asynchronously take the focus when they appear, which can swallow the text.
  await expect(async () => {
    await name.fill(mapperName);
    await expect(name).toHaveValue(mapperName, { timeout: 1_000 });
  }).toPass();
}

export async function clickSaveMapper(page: Page) {
  const saveMapperButton = page.getByTestId("new-mapper-save-button");
  await expect(saveMapperButton).toBeEnabled();
  await saveMapperButton.click();
  // The add-mapper page is itself /mappers/create, so wait until the save has
  // navigated away from it before deciding where we are.
  await expect(page).not.toHaveURL(/\/mappers\/create$/);
  await expect(page).toHaveURL(/.*mappers(\/[^/]+)?$/);

  // Some mapper forms stay on /mappers/:id after save. Navigate back to the list
  // so callers can assert the mapper row in a single place.
  if (/\/mappers\/[^/]+$/.test(page.url())) {
    const cancelMapperButton = page.getByTestId("new-mapper-cancel-button");
    if ((await cancelMapperButton.count()) > 0) {
      await cancelMapperButton.first().click();
      await expect(page).toHaveURL(/.*mappers$/);
    }
  }
}

export async function clickCancelMapper(page: Page) {
  await page.getByTestId("new-mapper-cancel-button").click();
}

export async function assertOnMappingPage(page: Page) {
  await expect(page).toHaveURL(/.*mappers$/);
}

export async function addAuthConstraints(
  page: Page,
  classRefName: string,
  declRefName: string,
) {
  await page.getByTestId("classref-field").fill(classRefName);
  await page.getByTestId("config.authnContextClassRefs-addValue").click();
  await page.getByTestId("declref-field").fill(declRefName);
  await page.getByTestId("config.authnContextDeclRefs-addValue").click();
  await page
    .getByTestId("config.singleSignOnServiceUrl")
    .fill(samlDiscoveryUrl);
  await page.getByTestId("idp-details-save").click();
}
