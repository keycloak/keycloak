import { useEnvironment } from "@keycloak/keycloak-ui-shared";
import {
  Label,
  Nav,
  NavGroup,
  NavList,
  PageSidebar,
  PageSidebarBody,
} from "@patternfly/react-core";
import { SyntheticEvent, useId } from "react";
import { useTranslation } from "react-i18next";
import { NavLink, useNavigate } from "react-router-dom";
import { useAccess } from "./context/access/Access";
import { useRealm } from "./context/realm-context/RealmContext";
import { useServerInfo } from "./context/server-info/ServerInfoProvider";
import type { Environment } from "./environment-types";
import { PAGE_PROVIDER, SCRIPT_PROVIDER } from "./page/constants";
import { toPage, toScriptPage } from "./page/routes";
import { normalizeNavRoutePath } from "./page-nav-utils";
import { routes } from "./routes";
import { resolveDisplayName } from "./util";
import useIsFeatureEnabled, { Feature } from "./utils/useIsFeatureEnabled";

import "./page-nav.css";

type LeftNavProps = {
  title: string;
  path: string;
  id?: string;
};

const LeftNav = ({ title, path, id }: LeftNavProps) => {
  const { t } = useTranslation();
  const { hasAccess } = useAccess();
  const { realm } = useRealm();
  const encodedRealm = encodeURIComponent(realm);
  const navPath = id || path;
  const route = routes.find(
    (route) => normalizeNavRoutePath(route.path) === navPath,
  );

  const accessAllowed =
    route &&
    (route.handle.access instanceof Array
      ? hasAccess(...route.handle.access)
      : hasAccess(route.handle.access));

  if (!accessAllowed) {
    return undefined;
  }

  const name = "nav-item" + path.replace("/", "-");
  return (
    <li>
      <NavLink
        id={name}
        data-testid={name}
        to={`/${encodedRealm}${path}`}
        className={({ isActive }) =>
          `pf-v6-c-nav__link${isActive ? " pf-m-current" : ""}`
        }
      >
        {t(title)}
      </NavLink>
    </li>
  );
};

export const PageNav = () => {
  const { t } = useTranslation();
  const { environment } = useEnvironment<Environment>();
  const { hasSomeAccess } = useAccess();
  const { componentTypes } = useServerInfo();
  const isFeatureEnabled = useIsFeatureEnabled();
  const pages = componentTypes?.[PAGE_PROVIDER];
  const scripts = componentTypes?.[SCRIPT_PROVIDER];
  const navigate = useNavigate();
  const { realm, realmRepresentation } = useRealm();
  const realmHeadingId = useId();

  type SelectedItem = {
    groupId: number | string;
    itemId: number | string;
    to: string;
    event: SyntheticEvent<HTMLInputElement>;
  };

  const onSelect = (item: SelectedItem) => {
    void navigate(item.to);
    item.event.preventDefault();
  };

  const showManage = hasSomeAccess(
    "view-realm",
    "query-groups",
    "query-users",
    "query-clients",
    "query-organizations",
    "view-events",
  );

  const showConfigure = hasSomeAccess(
    "view-realm",
    "query-clients",
    "view-identity-providers",
  );

  const showWorkflows =
    hasSomeAccess("realm-admin", "admin") &&
    isFeatureEnabled(Feature.Workflows);

  const showManageRealm = environment.masterRealm === environment.realm;

  return (
    <PageSidebar className="keycloak__page_nav__nav" tabIndex={0}>
      <PageSidebarBody>
        <Nav onSelect={(_event, item) => onSelect(item as SelectedItem)}>
          <section
            aria-labelledby={realmHeadingId}
            className="pf-v6-c-nav__section"
          >
            <h2
              id={realmHeadingId}
              className="pf-v6-c-nav__section-title"
              style={{ wordWrap: "break-word" }}
            >
              <span data-testid="currentRealm" className="pf-v6-u-mr-xs">
                {resolveDisplayName(t, realmRepresentation.displayName, realm)}
              </span>{" "}
              <Label color="blue">{t("currentRealm")}</Label>
            </h2>
            {showManageRealm && (
              <NavList>
                <LeftNav title={t("manageRealms")} path="/realms" />
              </NavList>
            )}
          </section>
          {showManage && (
            <NavGroup aria-label={t("manage")} title={t("manage")}>
              {isFeatureEnabled(Feature.Organizations) &&
                realmRepresentation.organizationsEnabled && (
                  <LeftNav title="organizations" path="/organizations" />
                )}
              <LeftNav title="clients" path="/clients" />
              <LeftNav title="clientScopes" path="/client-scopes" />
              <LeftNav title="realmRoles" path="/roles" />
              <LeftNav title="users" path="/users" />
              <LeftNav title="groups" path="/groups" />
              <LeftNav title="sessions" path="/sessions" />
              <LeftNav title="events" path="/events" />
            </NavGroup>
          )}

          {showConfigure && (
            <NavGroup
              aria-label={t("configure")}
              title={t("configure")}
              style={
                showManage
                  ? { marginBlockStart: "var(--pf-t--global--spacer--md)" }
                  : undefined
              }
            >
              <LeftNav title="realmSettings" path="/realm-settings" />
              <LeftNav title="authentication" path="/authentication" />
              {isFeatureEnabled(Feature.AdminFineGrainedAuthzV2) &&
                realmRepresentation.adminPermissionsEnabled && (
                  <LeftNav title="permissions" path="/permissions" />
                )}
              <LeftNav title="identityProviders" path="/identity-providers" />
              <LeftNav title="userFederation" path="/user-federation" />
              {showWorkflows && <LeftNav title="workflows" path="/workflows" />}
              {isFeatureEnabled(Feature.DeclarativeUI) &&
                pages?.map((p) => (
                  <LeftNav
                    key={p.id}
                    title={p.id}
                    path={toPage({ providerId: p.id }).pathname!}
                    id="/page-section"
                  />
                ))}
              {isFeatureEnabled(Feature.DeclarativeUI) &&
                scripts?.map((s) => (
                  <LeftNav
                    key={s.id}
                    title={s.id}
                    path={toScriptPage({ providerId: s.id }).pathname!}
                    id="/ui-script"
                  />
                ))}
            </NavGroup>
          )}
        </Nav>
      </PageSidebarBody>
    </PageSidebar>
  );
};
