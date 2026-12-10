import { Popover, Tab, TabAction, TabTitleText } from "@patternfly/react-core";
import { HelpIcon } from "@patternfly/react-icons";
import { useTranslation } from "react-i18next";
import { useHelp } from "@keycloak/keycloak-ui-shared";
import {
  RoutableTabs,
  useRoutableTab,
} from "../../components/routable-tabs/RoutableTabs";
import { useRealm } from "../../context/realm-context/RealmContext";
import {
  ClientRegistrationTab,
  toClientRegistration,
} from "../routes/ClientRegistration";
import { ClientRegistrationList } from "./ClientRegistrationList";

export const ClientRegistration = () => {
  const { t } = useTranslation();
  const { realm } = useRealm();
  const { enabled: helpEnabled } = useHelp();

  const subTab = (subTab: ClientRegistrationTab) =>
    toClientRegistration({ realm, subTab });

  const anonymousTab = useRoutableTab(subTab("anonymous"));
  const authenticatedTab = useRoutableTab(subTab("authenticated"));

  return (
    <RoutableTabs
      aria-label={t("clientRegistration")}
      defaultLocation={toClientRegistration({ realm, subTab: "anonymous" })}
      mountOnEnter
      unmountOnExit
    >
      <Tab
        data-testid="anonymous"
        title={<TabTitleText>{t("anonymousAccessPolicies")}</TabTitleText>}
        actions={
          helpEnabled && (
            <Popover bodyContent={t("anonymousAccessPoliciesHelp")}>
              <TabAction
                aria-label={t("helpLabel", {
                  label: t("anonymousAccessPolicies"),
                })}
              >
                <HelpIcon />
              </TabAction>
            </Popover>
          )
        }
        {...anonymousTab}
      >
        <ClientRegistrationList subType="anonymous" />
      </Tab>
      <Tab
        data-testid="authenticated"
        title={<TabTitleText>{t("authenticatedAccessPolicies")}</TabTitleText>}
        actions={
          helpEnabled && (
            <Popover bodyContent={t("authenticatedAccessPoliciesHelp")}>
              <TabAction
                aria-label={t("helpLabel", {
                  label: t("authenticatedAccessPolicies"),
                })}
              >
                <HelpIcon />
              </TabAction>
            </Popover>
          )
        }
        {...authenticatedTab}
      >
        <ClientRegistrationList subType="authenticated" />
      </Tab>
    </RoutableTabs>
  );
};
