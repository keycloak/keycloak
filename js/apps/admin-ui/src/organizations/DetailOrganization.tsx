import {
  FormSubmitButton,
  useAlerts,
  useFetch,
} from "@keycloak/keycloak-ui-shared";
import {
  ActionGroup,
  Button,
  PageSection,
  Tab,
  TabTitleText,
} from "@patternfly/react-core";
import { FormProvider, useForm } from "react-hook-form";
import { useTranslation } from "react-i18next";
import { AdminPageContent } from "../components/page/AdminPage";
import { AdminTabs } from "../components/routable-tabs/AdminTabs";
import { useAdminClient } from "../admin-client";
import { FormAccess } from "../components/form/FormAccess";
import { AttributesForm } from "../components/key-value-form/AttributeForm";
import { arrayToKeyValue } from "../components/key-value-form/key-value-convert";
import {
  RoutableTabs,
  useRoutableTab,
} from "../components/routable-tabs/RoutableTabs";
import { useRealm } from "../context/realm-context/RealmContext";
import { useParams } from "../utils/useParams";
import { DetailOrganizationHeader } from "./DetailOraganzationHeader";
import { DomainsTab } from "./DomainsTab";
import { IdentityProviders } from "./IdentityProviders";
import { MembersSection } from "./MembersSection";
import GroupsSection from "../groups/GroupsSection";
import {
  OrganizationForm,
  OrganizationFormType,
  convertToOrg,
} from "./OrganizationForm";
import {
  EditOrganizationParams,
  OrganizationTab,
  toEditOrganization,
} from "./routes/EditOrganization";
import { useAccess } from "../context/access/Access";
import { AdminEvents } from "../events/AdminEvents";
import { useState } from "react";

export default function DetailOrganization() {
  const { adminClient } = useAdminClient();
  const { addAlert, addError } = useAlerts();

  const { realm, realmRepresentation } = useRealm();
  const { id } = useParams<EditOrganizationParams>();
  const { t } = useTranslation();

  const form = useForm<OrganizationFormType>();
  const [hasSavedAttributes, setHasSavedAttributes] = useState(false);

  const save = async (org: OrganizationFormType) => {
    try {
      const organization = convertToOrg(org);
      await adminClient.organizations.updateById({ id }, organization);
      setHasSavedAttributes(
        Object.values(organization.attributes ?? {}).some(
          (values) => values.length > 0,
        ),
      );
      addAlert(t("organizationSaveSuccess"));
    } catch (error) {
      addError("organizationSaveError", error);
    }
  };

  useFetch(
    () =>
      adminClient.organizations.findOne({ id }) as Promise<
        | Awaited<ReturnType<typeof adminClient.organizations.findOne>>
        | undefined
      >,
    (org) => {
      if (!org) {
        throw new Error(t("notFound"));
      }
      setHasSavedAttributes(
        Object.values(org.attributes ?? {}).some((values) => values.length > 0),
      );
      form.reset({
        ...org,
        domains: undefined,
        serverDomains: org.domains,
        attributes: arrayToKeyValue(org.attributes),
      });
    },
    [id],
  );

  const tab = (tab: OrganizationTab) =>
    toEditOrganization({
      realm,
      id,
      tab,
    });

  const settingsTab = useRoutableTab(tab("settings"));
  const attributesTab = useRoutableTab(tab("attributes"));
  const membersTab = useRoutableTab(tab("members"));
  const groupsTab = useRoutableTab(tab("groups"));
  const domainsTab = useRoutableTab(tab("domains"));
  const identityProvidersTab = useRoutableTab(tab("identityProviders"));
  const eventsTab = useRoutableTab(tab("events"));

  const { hasAccess } = useAccess();
  const [activeEventsTab, setActiveEventsTab] = useState("adminEvents");

  return (
    <AdminPageContent>
      <FormProvider {...form}>
        <DetailOrganizationHeader save={() => save(form.getValues())} />
        <RoutableTabs
          data-testid="organization-tabs"
          aria-label={t("organization")}
          mountOnEnter
        >
          <Tab
            id="settings"
            data-testid="settingsTab"
            title={<TabTitleText>{t("settings")}</TabTitleText>}
            {...settingsTab}
          >
            <PageSection hasBodyWrapper={false}>
              <FormAccess
                role="anyone"
                onSubmit={form.handleSubmit(save)}
                isHorizontal
              >
                <OrganizationForm readOnly />
                <ActionGroup>
                  <FormSubmitButton
                    formState={form.formState}
                    data-testid="save"
                  >
                    {t("save")}
                  </FormSubmitButton>
                  <Button
                    onClick={() => form.reset()}
                    data-testid="reset"
                    variant="link"
                  >
                    {t("reset")}
                  </Button>
                </ActionGroup>
              </FormAccess>
            </PageSection>
          </Tab>
          <Tab
            id="domains"
            data-testid="domainsTab"
            title={<TabTitleText>{t("domains")}</TabTitleText>}
            {...domainsTab}
          >
            <DomainsTab />
          </Tab>
          <Tab
            id="attributes"
            data-testid="attributeTab"
            title={<TabTitleText>{t("attributes")}</TabTitleText>}
            {...attributesTab}
          >
            <PageSection hasBodyWrapper={false}>
              <AttributesForm
                form={form}
                hasSavedAttributes={hasSavedAttributes}
                save={save}
                reset={() =>
                  form.reset({
                    ...form.getValues(),
                  })
                }
                name="attributes"
              />
            </PageSection>
          </Tab>
          <Tab
            id="members"
            data-testid="membersTab"
            title={<TabTitleText>{t("members")}</TabTitleText>}
            {...membersTab}
          >
            <MembersSection />
          </Tab>
          <Tab
            id="groups"
            data-testid="groupsTab"
            title={<TabTitleText>{t("groups")}</TabTitleText>}
            {...groupsTab}
          >
            <GroupsSection orgId={id} />
          </Tab>
          <Tab
            id="identityProviders"
            data-testid="identityProvidersTab"
            title={<TabTitleText>{t("identityProviders")}</TabTitleText>}
            {...identityProvidersTab}
          >
            <IdentityProviders />
          </Tab>
          {realmRepresentation.adminEventsEnabled &&
            hasAccess("view-events") && (
              <Tab
                data-testid="admin-events-tab"
                title={<TabTitleText>{t("adminEvents")}</TabTitleText>}
                {...eventsTab}
              >
                <AdminTabs
                  activeKey={activeEventsTab}
                  onSelect={(_, key) => setActiveEventsTab(key as string)}
                >
                  <Tab
                    eventKey="adminEvents"
                    title={<TabTitleText>{t("adminEvents")}</TabTitleText>}
                  >
                    <AdminEvents resourcePath={[`organizations/${id}`]} />
                  </Tab>
                  <Tab
                    eventKey="membershipEvents"
                    title={<TabTitleText>{t("membershipEvents")}</TabTitleText>}
                  >
                    <AdminEvents
                      resourcePath={[
                        `organizations/${id}/members`,
                        `organizations/${id}/members/*`,
                        `organizations/${id}/invitations/*`,
                      ]}
                    />
                  </Tab>
                </AdminTabs>
              </Tab>
            )}
        </RoutableTabs>
      </FormProvider>
    </AdminPageContent>
  );
}
