import FeatureRepresentation, {
  FeatureType,
} from "@keycloak/keycloak-admin-client/lib/defs/featureRepresentation";
import { HelpItem, useEnvironment } from "@keycloak/keycloak-ui-shared";
import {
  Brand,
  Button,
  Card,
  CardBody,
  CardTitle,
  Content,
  DescriptionList,
  DescriptionListDescription,
  DescriptionListGroup,
  DescriptionListTerm,
  EmptyState,
  EmptyStateBody,
  Flex,
  Grid,
  GridItem,
  Label,
  List,
  ListItem,
  ListVariant,
  PageSection,
  Stack,
  Tab,
  TabTitleText,
  Title,
} from "@patternfly/react-core";
import { ExternalLinkAltIcon } from "@patternfly/react-icons";
import { useMemo } from "react";
import { useTranslation } from "react-i18next";
import { KeycloakSpinner } from "@keycloak/keycloak-ui-shared";
import { AdminPage } from "../components/page/AdminPage";
import { ViewHeader } from "../components/view-header/ViewHeader";
import {
  RoutableTabs,
  useRoutableTab,
} from "../components/routable-tabs/RoutableTabs";
import { useRealm } from "../context/realm-context/RealmContext";
import { useServerInfo } from "../context/server-info/ServerInfoProvider";
import type { Environment } from "../environment-types";
import helpUrls from "../help-urls";
import { resolveDisplayName } from "../util";
import useLocaleSort, { mapByKey } from "../utils/useLocaleSort";
import { ProviderInfo } from "./ProviderInfo";
import { DashboardTab, toDashboard } from "./routes/Dashboard";

import "./dashboard.css";

const EmptyDashboard = () => {
  const { environment } = useEnvironment();

  const { t } = useTranslation();
  const { realm, realmRepresentation: realmInfo } = useRealm();
  const brandImage = environment.logo ? environment.logo : "/icon.svg";
  const realmDisplayInfo = resolveDisplayName(t, realmInfo.displayName, realm);

  return (
    <PageSection hasBodyWrapper={false}>
      <EmptyState headingLevel="h1" titleText={realmDisplayInfo} variant="lg">
        <Brand
          src={environment.resourceUrl + brandImage}
          alt="Keycloak icon"
          className="keycloak__dashboard_icon"
        />
        <EmptyStateBody>{t("introduction")}</EmptyStateBody>
      </EmptyState>
    </PageSection>
  );
};

type FeatureItemProps = {
  feature: FeatureRepresentation;
};

const FeatureItem = ({ feature }: FeatureItemProps) => {
  const { t } = useTranslation();
  const color =
    feature.type === FeatureType.Default ||
    feature.type === FeatureType.DisabledByDefault
      ? "green"
      : feature.type === FeatureType.Preview ||
          feature.type === FeatureType.PreviewDisabledByDefault
        ? "blue"
        : feature.type === FeatureType.Experimental
          ? "orange"
          : "grey";
  return (
    <ListItem className="pf-v6-u-mb-sm">
      {feature.name}&nbsp;
      <Label color={color}>{t(feature.type.toLowerCase())}</Label>
      {feature.deprecated && feature.type !== FeatureType.Deprecated && (
        <>
          &nbsp;
          <Label color="grey">{t("deprecated")}</Label>
        </>
      )}
    </ListItem>
  );
};

const Dashboard = () => {
  const { t } = useTranslation();
  const { realm, realmRepresentation: realmInfo } = useRealm();
  const serverInfo = useServerInfo();
  const localeSort = useLocaleSort();

  const sortedFeatures = useMemo(
    () => localeSort(serverInfo.features ?? [], mapByKey("name")),
    [serverInfo.features],
  );

  const disabledFeatures = useMemo(
    () => sortedFeatures.filter((f) => !f.enabled),
    [serverInfo.features],
  );

  const enabledFeatures = useMemo(
    () => sortedFeatures.filter((f) => f.enabled),
    [serverInfo.features],
  );

  const tab = (tab: DashboardTab) =>
    toDashboard({
      realm,
      tab,
    });

  const realmDisplayInfo = resolveDisplayName(t, realmInfo.displayName, realm);

  const welcomeTab = useRoutableTab(tab("welcome"));
  const infoTab = useRoutableTab(tab("info"));
  const providersTab = useRoutableTab(tab("providers"));

  if (Object.keys(serverInfo).length === 0) {
    return <KeycloakSpinner />;
  }

  return (
    <AdminPage
      header={
        <ViewHeader
          divider={false}
          titleKey={t("realmNameTitle", { name: realm })}
          noTranslate
        />
      }
    >
      <RoutableTabs
        data-testid="dashboard-tabs"
        defaultLocation={toDashboard({
          realm,
          tab: "welcome",
        })}
        mountOnEnter
      >
        <Tab
          id="welcome"
          data-testid="welcomeTab"
          title={<TabTitleText>{t("welcomeTabTitle")}</TabTitleText>}
          {...welcomeTab}
        >
          <PageSection hasBodyWrapper={false}>
            <Stack hasGutter>
              <Title data-testid="welcomeTitle" headingLevel="h2" size="2xl">
                {t("welcomeTo", { realmDisplayInfo })}
              </Title>
              <Content
                component="p"
                className="keycloak__dashboard_welcome_text pf-v6-u-mb-0"
              >
                {t("welcomeText")}
              </Content>
              <Flex
                alignItems={{ default: "alignItemsCenter" }}
                columnGap={{ default: "columnGapMd" }}
              >
                <Button
                  component="a"
                  href={helpUrls.documentation}
                  target="_blank"
                  variant="primary"
                >
                  {t("viewDocumentation")}
                </Button>
                <Button
                  component="a"
                  href={helpUrls.guides}
                  target="_blank"
                  variant="link"
                  icon={<ExternalLinkAltIcon />}
                  iconPosition="end"
                >
                  {t("viewGuides")}
                </Button>
                <Button
                  component="a"
                  href={helpUrls.community}
                  target="_blank"
                  variant="link"
                  icon={<ExternalLinkAltIcon />}
                  iconPosition="end"
                >
                  {t("joinCommunity")}
                </Button>
                <Button
                  component="a"
                  href={helpUrls.blog}
                  target="_blank"
                  variant="link"
                  icon={<ExternalLinkAltIcon />}
                  iconPosition="end"
                >
                  {t("readBlog")}
                </Button>
              </Flex>
            </Stack>
          </PageSection>
        </Tab>
        <Tab
          id="info"
          data-testid="infoTab"
          title={<TabTitleText>{t("serverInfo")}</TabTitleText>}
          {...infoTab}
        >
          <PageSection hasBodyWrapper={false}>
            <Grid hasGutter>
              <GridItem lg={2} sm={12}>
                <Card className="keycloak__dashboard_card">
                  <CardTitle>{t("serverInfo")}</CardTitle>
                  <CardBody>
                    <DescriptionList>
                      <DescriptionListGroup>
                        <DescriptionListTerm>
                          {t("version")}
                        </DescriptionListTerm>
                        <DescriptionListDescription>
                          {serverInfo.systemInfo?.version}
                        </DescriptionListDescription>
                      </DescriptionListGroup>
                    </DescriptionList>
                  </CardBody>
                  <CardTitle>{t("cpu")}</CardTitle>
                  <CardBody>
                    <DescriptionList>
                      <DescriptionListGroup>
                        <DescriptionListTerm>
                          {t("processorCount")}
                        </DescriptionListTerm>
                        <DescriptionListDescription>
                          {serverInfo.cpuInfo?.processorCount}
                        </DescriptionListDescription>
                      </DescriptionListGroup>
                    </DescriptionList>
                  </CardBody>
                  <CardTitle>{t("memory")}</CardTitle>
                  <CardBody>
                    <DescriptionList>
                      <DescriptionListGroup>
                        <DescriptionListTerm>
                          {t("totalMemory")}
                        </DescriptionListTerm>
                        <DescriptionListDescription>
                          {serverInfo.memoryInfo?.totalFormated}
                        </DescriptionListDescription>
                        <DescriptionListTerm>
                          {t("freeMemory")}
                        </DescriptionListTerm>
                        <DescriptionListDescription>
                          {serverInfo.memoryInfo?.freeFormated}
                        </DescriptionListDescription>
                        <DescriptionListTerm>
                          {t("usedMemory")}
                        </DescriptionListTerm>
                        <DescriptionListDescription>
                          {serverInfo.memoryInfo?.usedFormated}
                        </DescriptionListDescription>
                      </DescriptionListGroup>
                    </DescriptionList>
                  </CardBody>
                </Card>
              </GridItem>
              <GridItem lg={10} sm={12}>
                <Card className="keycloak__dashboard_card">
                  <CardTitle>{t("profile")}</CardTitle>
                  <CardBody>
                    <DescriptionList>
                      <DescriptionListGroup>
                        <DescriptionListTerm>
                          {t("enabledFeatures")}{" "}
                          <HelpItem
                            fieldLabelId="enabledFeatures"
                            helpText={t("infoEnabledFeatures")}
                          />
                        </DescriptionListTerm>
                        <DescriptionListDescription>
                          <List variant={ListVariant.inline}>
                            {enabledFeatures.map((feature) => (
                              <FeatureItem
                                key={feature.name}
                                feature={feature}
                              />
                            ))}
                          </List>
                        </DescriptionListDescription>
                      </DescriptionListGroup>
                      <DescriptionListGroup>
                        <DescriptionListTerm>
                          {t("disabledFeatures")}{" "}
                          <HelpItem
                            fieldLabelId="disabledFeatures"
                            helpText={t("infoDisabledFeatures")}
                          />
                        </DescriptionListTerm>
                        <DescriptionListDescription>
                          <List variant={ListVariant.inline}>
                            {disabledFeatures.map((feature) => (
                              <FeatureItem
                                key={feature.name}
                                feature={feature}
                              />
                            ))}
                          </List>
                        </DescriptionListDescription>
                      </DescriptionListGroup>
                    </DescriptionList>
                  </CardBody>
                </Card>
              </GridItem>
            </Grid>
          </PageSection>
        </Tab>
        <Tab
          id="providers"
          data-testid="providersTab"
          title={<TabTitleText>{t("providerInfo")}</TabTitleText>}
          {...providersTab}
        >
          <ProviderInfo />
        </Tab>
      </RoutableTabs>
    </AdminPage>
  );
};

export default function DashboardSection() {
  const { realm } = useRealm();
  const { environment } = useEnvironment<Environment>();
  const isMasterRealm = realm === environment.masterRealm;
  return (
    <>
      {!isMasterRealm && <EmptyDashboard />}
      {isMasterRealm && <Dashboard />}
    </>
  );
}
