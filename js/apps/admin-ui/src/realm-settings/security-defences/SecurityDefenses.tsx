import { useState } from "react";
import { useTranslation } from "react-i18next";
import { PageSection, Tab, TabTitleText } from "@patternfly/react-core";

import type RealmRepresentation from "@keycloak/keycloak-admin-client/lib/defs/realmRepresentation";
import { AdminTabs } from "../../components/routable-tabs/AdminTabs";
import { HeadersForm } from "./HeadersForm";
import { BruteForceDetection } from "./BruteForceDetection";

type SecurityDefensesProps = {
  realm: RealmRepresentation;
  save: (realm: RealmRepresentation) => void;
};

export const SecurityDefenses = ({ realm, save }: SecurityDefensesProps) => {
  const { t } = useTranslation();
  const [activeTab, setActiveTab] = useState(10);
  return (
    <AdminTabs
      activeKey={activeTab}
      onSelect={(_, key) => setActiveTab(key as number)}
    >
      <Tab
        id="headers"
        eventKey={10}
        data-testid="security-defenses-headers-tab"
        title={<TabTitleText>{t("headers")}</TabTitleText>}
      >
        <PageSection hasBodyWrapper={false}>
          <HeadersForm realm={realm} save={save} />
        </PageSection>
      </Tab>
      <Tab
        id="bruteForce"
        eventKey={20}
        data-testid="security-defenses-brute-force-tab"
        title={<TabTitleText>{t("bruteForceDetection")}</TabTitleText>}
      >
        <PageSection hasBodyWrapper={false}>
          <BruteForceDetection realm={realm} save={save} />
        </PageSection>
      </Tab>
    </AdminTabs>
  );
};
