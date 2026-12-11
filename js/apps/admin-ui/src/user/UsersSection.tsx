import { useTranslation } from "react-i18next";
import { Tab, TabTitleText } from "@patternfly/react-core";

import { AdminPage } from "../components/page/AdminPage";
import { ViewHeader } from "../components/view-header/ViewHeader";
import { useRealm } from "../context/realm-context/RealmContext";
import helpUrls from "../help-urls";
import { PermissionsTab } from "../components/permission-tab/PermissionTab";
import { UserDataTable } from "../components/users/UserDataTable";
import { toUsers, UserTab } from "./routes/Users";
import {
  RoutableTabs,
  useRoutableTab,
} from "../components/routable-tabs/RoutableTabs";
import useIsFeatureEnabled, { Feature } from "../utils/useIsFeatureEnabled";
import "./user-section.css";
import { useAccess } from "../context/access/Access";

export default function UsersSection() {
  const { t } = useTranslation();
  const { realm: realmName } = useRealm();
  const { hasAccess } = useAccess();
  const isFeatureEnabled = useIsFeatureEnabled();

  const canViewPermissions =
    isFeatureEnabled(Feature.AdminFineGrainedAuthz) &&
    hasAccess("manage-authorization", "manage-users", "manage-clients");

  const tab = (tab: UserTab) =>
    toUsers({
      realm: realmName,
      tab,
    });

  const listTab = useRoutableTab(tab("list"));
  const permissionsTab = useRoutableTab(tab("permissions"));

  return (
    <AdminPage
      contentProps={{ "data-testid": "users-page" }}
      header={
        <ViewHeader
          divider={false}
          titleKey="titleUsers"
          subKey="usersExplain"
          helpUrl={helpUrls.usersUrl}
        />
      }
    >
      <RoutableTabs
        data-testid="user-tabs"
        defaultLocation={toUsers({
          realm: realmName,
          tab: "list",
        })}
        mountOnEnter
      >
        <Tab
          id="list"
          data-testid="listTab"
          title={<TabTitleText>{t("userList")}</TabTitleText>}
          {...listTab}
        >
          <UserDataTable />
        </Tab>
        {canViewPermissions && (
          <Tab
            id="permissions"
            data-testid="permissionsTab"
            title={<TabTitleText>{t("permissions")}</TabTitleText>}
            {...permissionsTab}
          >
            <PermissionsTab type="users" />
          </Tab>
        )}
      </RoutableTabs>
    </AdminPage>
  );
}
