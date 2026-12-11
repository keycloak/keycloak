import { Tab, TabTitleText } from "@patternfly/react-core";
import { HelpItem } from "@keycloak/keycloak-ui-shared";
import { useTranslation } from "react-i18next";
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
        title={
          <TabTitleText>
            {t("anonymousAccessPolicies")}
            <HelpItem
              helpText={t("anonymousAccessPoliciesHelp")}
              fieldLabelId="anonymous-access-policies-help"
            />
          </TabTitleText>
        }
        {...anonymousTab}
      >
        <ClientRegistrationList subType="anonymous" />
      </Tab>
      <Tab
        data-testid="authenticated"
        title={
          <TabTitleText>
            {t("authenticatedAccessPolicies")}
            <HelpItem
              helpText={t("authenticatedAccessPoliciesHelp")}
              fieldLabelId="authenticated-access-policies-help"
            />
          </TabTitleText>
        }
        {...authenticatedTab}
      >
        <ClientRegistrationList subType="authenticated" />
      </Tab>
    </RoutableTabs>
  );
};
