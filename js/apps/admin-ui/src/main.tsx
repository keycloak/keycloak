import "@patternfly/patternfly/patternfly-addons.css";
import "@patternfly/react-core/dist/styles/base.css";

import { KeycloakProvider } from "@keycloak/keycloak-ui-shared";
import { StrictMode } from "react";
import { createRoot } from "react-dom/client";
import { environment } from "./environment";
import { i18n } from "./i18n/i18n";
import { Root } from "./Root";
import { migrateLegacyHashRoute } from "./utils/migrateLegacyHashRoute";

import "./index.css";

// Initialize required components before rendering app.
await i18n.init();

const basename =
  new URL(environment.consoleBaseUrl, window.location.origin).pathname.replace(
    /\/+$/,
    "",
  ) || "/";

// Migrate legacy hash routes before authentication so an in-flight OAuth
// callback (`responseMode: "query"`) keeps its outer `code`/`state` search
// params for KeycloakProvider to consume.
const migratedUrl = migrateLegacyHashRoute(
  window.location.hash,
  window.location.search,
  basename,
);
if (migratedUrl) {
  window.history.replaceState(null, "", migratedUrl);
}

const container = document.getElementById("app");
const root = createRoot(container!);

root.render(
  <StrictMode>
    {/* Authenticate before creating the browser router so OAuth callback
        `code`/`state` cleaned via replaceState are never captured into the
        router's initial location (and later re-applied by setSearchParams). */}
    <KeycloakProvider environment={environment}>
      <Root basename={basename} />
    </KeycloakProvider>
  </StrictMode>,
);
