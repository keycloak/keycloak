import { Tab, TabTitleText } from "@patternfly/react-core";
import { useState } from "react";
import { useTranslation } from "react-i18next";
import { AdminTabs } from "../components/routable-tabs/AdminTabs";
import { Invitations } from "./Invitations";
import { Members } from "./Members";

export const MembersSection = () => {
  const { t } = useTranslation();
  const [activeTab, setActiveTab] = useState("members");

  return (
    <AdminTabs
      activeKey={activeTab}
      onSelect={(_, key) => setActiveTab(key as string)}
    >
      <Tab
        eventKey="members"
        title={<TabTitleText>{t("members")}</TabTitleText>}
        data-testid="organization-members-tab"
      >
        <Members />
      </Tab>
      <Tab
        eventKey="invitations"
        title={<TabTitleText>{t("invitations")}</TabTitleText>}
        data-testid="organization-invitations-tab"
      >
        <Invitations />
      </Tab>
    </AdminTabs>
  );
};
