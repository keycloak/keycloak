import { fetchWithError } from "../utils/fetchWithError";
import type RealmRepresentation from "@keycloak/keycloak-admin-client/lib/defs/realmRepresentation";
import { UserProfileConfig } from "@keycloak/keycloak-admin-client/lib/defs/userProfileMetadata";
import { useAlerts, useEnvironment } from "@keycloak/keycloak-ui-shared";
import {
  AlertVariant,
  ButtonVariant,
  Divider,
  DropdownItem,
  Tab,
  TabTitleText,
  Tooltip,
} from "@patternfly/react-core";
import { type MouseEvent, useEffect, useRef, useState } from "react";
import { Controller, FormProvider, useForm } from "react-hook-form";
import { useTranslation } from "react-i18next";
import { useNavigate } from "react-router-dom";
import { useAdminClient } from "../admin-client";
import { useConfirmDialog } from "../components/confirm-dialog/ConfirmDialog";
import type { RealmLoAMappingType } from "../components/realm-loa-mapping/RealmLoAMapping";
import {
  RoutableTabs,
  useRoutableTab,
} from "../components/routable-tabs/RoutableTabs";
import { AdminPage } from "../components/page/AdminPage";
import { ViewHeader } from "../components/view-header/ViewHeader";
import { useAccess } from "../context/access/Access";
import { useRealm } from "../context/realm-context/RealmContext";
import { toDashboard } from "../dashboard/routes/Dashboard";
import type { Environment } from "../environment-types";
import helpUrls from "../help-urls";
import {
  convertFormValuesToObject,
  convertToFormValues,
  resolveDisplayName,
} from "../util";
import { getAuthorizationHeaders } from "../utils/getAuthorizationHeaders";
import { joinPath } from "../utils/joinPath";
import useIsFeatureEnabled, { Feature } from "../utils/useIsFeatureEnabled";
import useLocale from "../utils/useLocale";
import { DEFLATE_COMPRESSION } from "./constants";
import { RealmSettingsEmailTab } from "./EmailTab";
import { RealmSettingsGeneralTab } from "./GeneralTab";
import { RealmSettingsLoginTab } from "./LoginTab";
import { PartialExportDialog } from "./PartialExport";
import { PartialImportDialog } from "./PartialImport";
import { PoliciesTab } from "./PoliciesTab";
import ProfilesTab from "./ProfilesTab";
import { RealmSettingsSessionsTab } from "./SessionsTab";
import ThemesTab from "./themes/ThemesTab";
import { RealmSettingsTokensTab } from "./TokensTab";
import { UserRegistration } from "./UserRegistration";
import { EventsTab } from "./event-config/EventsTab";
import { KeysTab } from "./keys/KeysTab";
import { LocalizationTab } from "./localization/LocalizationTab";
import { ClientPoliciesTab, toClientPolicies } from "./routes/ClientPolicies";
import { RealmSettingsTab, toRealmSettings } from "./routes/RealmSettings";
import { SecurityDefenses } from "./security-defences/SecurityDefenses";
import { UserProfileTab } from "./user-profile/UserProfileTab";
import "./realm-settings-section.css";

export interface UIRealmRepresentation extends RealmRepresentation {
  upConfig?: UserProfileConfig;
}

type PendingTabScroll = { list: HTMLElement; left: number };

const BACK_SCROLL_LABEL = "Scroll back";
const FORWARD_SCROLL_LABEL = "Scroll forward";

// PatternFly scrolls by a tab's width, which can snap back to the same
// position when adjacent tabs have very different widths. Find the scroll
// target before PatternFly's own click handler runs, so it can be applied
// afterwards without stopping the click from reaching window listeners.
function getRealmTabsScrollTarget(
  event: MouseEvent<HTMLElement>,
): PendingTabScroll | null {
  const button = (event.target as Element).closest("button:enabled");
  const list =
    event.currentTarget.querySelector<HTMLElement>('[role="tablist"]');
  if (!button || !list) return null;

  const label = button.getAttribute("aria-label");
  const forward = label === FORWARD_SCROLL_LABEL;
  if (!forward && label !== BACK_SCROLL_LABEL) return null;

  const rtl = getComputedStyle(list).direction === "rtl";
  const bounds = list.getBoundingClientRect();
  const tabs = Array.from(list.children);
  if (!forward) tabs.reverse();

  const target = tabs.find((tab) => {
    const rect = tab.getBoundingClientRect();
    // Ignore fractional pixels at the current snap position.
    const clipped = forward
      ? rtl
        ? bounds.left - rect.left
        : rect.right - bounds.right
      : rtl
        ? rect.right - bounds.right
        : bounds.left - rect.left;
    return clipped > 1;
  });

  if (!target) {
    // Nothing is clipped past that edge, so clamp to the matching list end.
    const end = Math.max(0, list.scrollWidth - list.clientWidth);
    return { list, left: forward ? (rtl ? -end : end) : 0 };
  }

  // Scroll the list itself so using the arrows never moves the outer page.
  const rect = target.getBoundingClientRect();
  const offset = rtl ? bounds.right - rect.right : rect.left - bounds.left;
  return { list, left: list.scrollLeft + (rtl ? -offset : offset) };
}

type RealmSettingsHeaderProps = {
  onChange: (value: boolean) => void;
  value: boolean;
  save: () => void;
  realmName: string;
  displayName: string;
  refresh: () => void;
};

const RealmSettingsHeader = ({
  save,
  onChange,
  value,
  realmName,
  displayName,
  refresh,
}: RealmSettingsHeaderProps) => {
  const { adminClient } = useAdminClient();
  const { environment } = useEnvironment<Environment>();
  const { t } = useTranslation();
  const { addAlert, addError } = useAlerts();
  const navigate = useNavigate();
  const [partialImportOpen, setPartialImportOpen] = useState(false);
  const [partialExportOpen, setPartialExportOpen] = useState(false);
  const { hasAccess } = useAccess();
  const canManageRealm = hasAccess("manage-realm");

  const [toggleDisableDialog, DisableConfirm] = useConfirmDialog({
    titleKey: "disableConfirmTitle",
    messageKey: "disableConfirmRealm",
    continueButtonLabel: "disable",
    onConfirm: () => {
      onChange(!value);
      save();
    },
  });

  const [toggleDeleteDialog, DeleteConfirm] = useConfirmDialog({
    titleKey: "deleteConfirmTitle",
    messageKey: "deleteConfirmRealmSetting",
    continueButtonLabel: "delete",
    continueButtonVariant: ButtonVariant.danger,
    onConfirm: async () => {
      try {
        await adminClient.realms.del({ realm: realmName });
        addAlert(t("deletedSuccessRealmSetting"), AlertVariant.success);
        void navigate(toDashboard({ realm: environment.masterRealm }));
        refresh();
      } catch (error) {
        addError("deleteErrorRealmSetting", error);
      }
    },
  });

  return (
    <>
      <DisableConfirm />
      <DeleteConfirm />
      <PartialImportDialog
        open={partialImportOpen}
        toggleDialog={() => setPartialImportOpen(!partialImportOpen)}
      />
      <PartialExportDialog
        isOpen={partialExportOpen}
        onClose={() => setPartialExportOpen(false)}
      />
      <ViewHeader
        divider={false}
        titleKey={displayName}
        noTranslate
        subKey="realmSettingsExplain"
        helpUrl={helpUrls.realmSettingsUrl}
        dropdownItems={[
          <DropdownItem
            key="import"
            data-testid="openPartialImportModal"
            isDisabled={!canManageRealm}
            onClick={() => {
              setPartialImportOpen(true);
            }}
          >
            {t("partialImport")}
          </DropdownItem>,
          <DropdownItem
            key="export"
            data-testid="openPartialExportModal"
            isDisabled={!canManageRealm}
            onClick={() => setPartialExportOpen(true)}
          >
            {t("partialExport")}
          </DropdownItem>,
          <Divider key="separator" />,
          <DropdownItem
            key="delete"
            isDisabled={!canManageRealm}
            onClick={toggleDeleteDialog}
          >
            {t("delete")}
          </DropdownItem>,
        ]}
        isEnabled={value}
        isReadOnly={!canManageRealm}
        onToggle={(value) => {
          if (!value) {
            toggleDisableDialog();
          } else {
            onChange(value);
            save();
          }
        }}
      />
    </>
  );
};

export const RealmSettingsTabs = () => {
  const { adminClient } = useAdminClient();
  const { t } = useTranslation();
  const { addAlert, addError } = useAlerts();
  const { realm: realmName, realmRepresentation: realm, refresh } = useRealm();
  const combinedLocales = useLocale();
  const navigate = useNavigate();
  const isFeatureEnabled = useIsFeatureEnabled();
  const [tableData, setTableData] = useState<
    Record<string, string>[] | undefined
  >(undefined);
  const form = useForm({
    mode: "onChange",
  });
  const { control, setValue, getValues } = form;
  const [key, setKey] = useState(0);
  const refreshHeader = () => {
    setKey(key + 1);
  };
  const pendingTabScroll = useRef<PendingTabScroll | null>(null);
  const handleTabsClickCapture = (event: MouseEvent<HTMLElement>) => {
    pendingTabScroll.current = getRealmTabsScrollTarget(event);
  };
  const handleTabsClick = () => {
    const pending = pendingTabScroll.current;
    pendingTabScroll.current = null;
    if (pending) {
      // Apply after PatternFly's handler so the click still reaches window
      // listeners such as the Actions menu's outside-click handler.
      pending.list.scrollLeft = pending.left;
    }
  };

  const setupForm = (r: RealmRepresentation = realm!) => {
    convertToFormValues(r, setValue);
  };

  useEffect(() => {
    setupForm();
    const fetchLocalizationTexts = async () => {
      try {
        await Promise.all(
          combinedLocales.map(async (locale) => {
            try {
              const response =
                (await adminClient.realms.getRealmLocalizationTexts({
                  realm: realmName,
                  selectedLocale: locale,
                })) as Record<string, string> | undefined;

              if (response) {
                setTableData([response]);
              }
            } catch {
              return [];
            }
          }),
        );
      } catch {
        return [];
      }
    };
    void fetchLocalizationTexts();
  }, [setValue, realm]);

  const save = async (r: UIRealmRepresentation) => {
    r = convertFormValuesToObject(r);
    if (
      r.attributes?.["acr.loa.map"] &&
      typeof r.attributes["acr.loa.map"] !== "string"
    ) {
      if (isFeatureEnabled(Feature.StepUpAuthenticationSaml)) {
        r.attributes["acr.uri.map"] = JSON.stringify(
          Object.fromEntries(
            (r.attributes["acr.loa.map"] as RealmLoAMappingType[])
              .filter(({ acr, uri }) => acr !== "" && uri && uri !== "")
              .map(({ acr, uri }) => [acr, uri]),
          ),
        );
      }
      r.attributes["acr.loa.map"] = JSON.stringify(
        Object.fromEntries(
          (r.attributes["acr.loa.map"] as RealmLoAMappingType[])
            .filter(({ acr }) => acr !== "")
            .map(({ acr, loa }) => [acr, loa]),
        ),
      );
    }

    // The DEF compression switch uses "" when off; older versions stored "true"/"false".
    if (r.attributes?.["oid4vci.request.zip.algorithms"] === "true") {
      r.attributes["oid4vci.request.zip.algorithms"] = DEFLATE_COMPRESSION;
    } else if (
      r.attributes?.["oid4vci.request.zip.algorithms"] === "false" ||
      r.attributes?.["oid4vci.request.zip.algorithms"] === ""
    ) {
      delete r.attributes["oid4vci.request.zip.algorithms"];
    }

    try {
      const savedRealm: UIRealmRepresentation = {
        ...realm,
        ...r,
        id: r.realm,
      };

      // For the default value, null is expected instead of an empty string.
      if (savedRealm.smtpServer?.port === "") {
        savedRealm.smtpServer = { ...savedRealm.smtpServer, port: null };
      }
      const response = await fetchWithError(
        joinPath(adminClient.baseUrl, `admin/realms/${realmName}/ui-ext`),
        {
          method: "PUT",
          body: JSON.stringify(savedRealm),
          headers: {
            "Content-Type": "application/json",
            ...getAuthorizationHeaders(await adminClient.getAccessToken()),
          },
        },
        adminClient.getFetch(),
      );
      if (!response.ok) throw new Error(response.statusText);
      addAlert(t("realmSaveSuccess"), AlertVariant.success);
    } catch (error) {
      addError("realmSaveError", error);
    }

    const isRealmRenamed = realmName !== (r.realm || realm.realm);
    if (isRealmRenamed) {
      void navigate(toRealmSettings({ realm: r.realm!, tab: "general" }));
    }
    refresh();
  };

  const tab = (tab: RealmSettingsTab) =>
    toRealmSettings({ realm: realmName, tab });

  const generalTab = useRoutableTab(tab("general"));
  const loginTab = useRoutableTab(tab("login"));
  const emailTab = useRoutableTab(tab("email"));
  const themesTab = useRoutableTab(tab("themes"));
  const keysTab = useRoutableTab(tab("keys"));
  const eventsTab = useRoutableTab(tab("events"));
  const localizationTab = useRoutableTab(tab("localization"));
  const securityDefensesTab = useRoutableTab(tab("security-defenses"));
  const sessionsTab = useRoutableTab(tab("sessions"));
  const tokensTab = useRoutableTab(tab("tokens"));
  const clientPoliciesTab = useRoutableTab(tab("client-policies"));
  const userProfileTab = useRoutableTab(tab("user-profile"));
  const userRegistrationTab = useRoutableTab(tab("user-registration"));
  const { hasAccess, hasSomeAccess } = useAccess();
  const canViewOrManageEvents =
    hasAccess("view-realm") && hasSomeAccess("view-events", "manage-events");
  const canViewUserRegistration =
    hasAccess("view-realm") && hasSomeAccess("view-clients", "manage-clients");

  const clientPoliciesSubTab = (tab: ClientPoliciesTab) =>
    toClientPolicies({
      realm: realmName,
      tab,
    });

  const clientPoliciesProfilesTab = useRoutableTab(
    clientPoliciesSubTab("profiles"),
  );
  const clientPoliciesPoliciesTab = useRoutableTab(
    clientPoliciesSubTab("policies"),
  );

  return (
    <FormProvider {...form}>
      <AdminPage
        header={
          <Controller
            name="enabled"
            defaultValue={true}
            control={control}
            render={({ field }) => (
              <RealmSettingsHeader
                value={field.value}
                onChange={field.onChange}
                realmName={realmName}
                displayName={resolveDisplayName(
                  t,
                  realm.displayName,
                  realmName,
                )}
                refresh={refreshHeader}
                save={() => save(getValues())}
              />
            )}
          />
        }
      >
        <RoutableTabs
          mountOnEnter
          className="kc-realm-settings-tabs"
          backScrollAriaLabel={BACK_SCROLL_LABEL}
          forwardScrollAriaLabel={FORWARD_SCROLL_LABEL}
          onClickCapture={handleTabsClickCapture}
          onClick={handleTabsClick}
          aria-label="realm-settings-tabs"
          defaultLocation={toRealmSettings({
            realm: realmName,
            tab: "general",
          })}
        >
          <Tab
            title={<TabTitleText>{t("general")}</TabTitleText>}
            data-testid="rs-general-tab"
            {...generalTab}
          >
            <RealmSettingsGeneralTab realm={realm!} save={save} />
          </Tab>
          <Tab
            title={<TabTitleText>{t("login")}</TabTitleText>}
            data-testid="rs-login-tab"
            {...loginTab}
          >
            <RealmSettingsLoginTab refresh={refresh} realm={realm!} />
          </Tab>
          <Tab
            title={<TabTitleText>{t("email")}</TabTitleText>}
            data-testid="rs-email-tab"
            {...emailTab}
          >
            <RealmSettingsEmailTab realm={realm!} save={save} />
          </Tab>
          <Tab
            title={<TabTitleText>{t("themes")}</TabTitleText>}
            data-testid="rs-themes-tab"
            {...themesTab}
          >
            <ThemesTab realm={realm!} save={save} />
          </Tab>
          <Tab
            title={<TabTitleText>{t("keys")}</TabTitleText>}
            data-testid="rs-keys-tab"
            {...keysTab}
          >
            <KeysTab />
          </Tab>
          {canViewOrManageEvents && (
            <Tab
              title={<TabTitleText>{t("events")}</TabTitleText>}
              data-testid="rs-realm-events-tab"
              {...eventsTab}
            >
              <EventsTab realm={realm!} />
            </Tab>
          )}
          <Tab
            title={<TabTitleText>{t("localization")}</TabTitleText>}
            data-testid="rs-localization-tab"
            {...localizationTab}
          >
            <LocalizationTab
              key={key}
              save={save}
              realm={realm!}
              tableData={tableData}
            />
          </Tab>
          <Tab
            title={<TabTitleText>{t("securityDefences")}</TabTitleText>}
            data-testid="rs-security-defenses-tab"
            {...securityDefensesTab}
          >
            <SecurityDefenses realm={realm!} save={save} />
          </Tab>
          <Tab
            title={<TabTitleText>{t("sessions")}</TabTitleText>}
            data-testid="rs-sessions-tab"
            {...sessionsTab}
          >
            <RealmSettingsSessionsTab key={key} realm={realm!} save={save} />
          </Tab>
          <Tab
            title={<TabTitleText>{t("tokens")}</TabTitleText>}
            data-testid="rs-tokens-tab"
            {...tokensTab}
          >
            <RealmSettingsTokensTab save={save} realm={realm!} />
          </Tab>
          {isFeatureEnabled(Feature.ClientPolicies) && (
            <Tab
              title={<TabTitleText>{t("clientPolicies")}</TabTitleText>}
              data-testid="rs-clientPolicies-tab"
              {...clientPoliciesTab}
            >
              <RoutableTabs
                mountOnEnter
                defaultLocation={toClientPolicies({
                  realm: realmName,
                  tab: "profiles",
                })}
              >
                <Tab
                  id="profiles"
                  data-testid="rs-policies-clientProfiles-tab"
                  aria-label={t("clientProfilesSubTab")}
                  title={<TabTitleText>{t("profiles")}</TabTitleText>}
                  tooltip={
                    <Tooltip content={t("clientPoliciesProfilesHelpText")} />
                  }
                  {...clientPoliciesProfilesTab}
                >
                  <ProfilesTab />
                </Tab>
                <Tab
                  id="policies"
                  data-testid="rs-policies-clientPolicies-tab"
                  aria-label={t("clientPoliciesSubTab")}
                  {...clientPoliciesPoliciesTab}
                  title={<TabTitleText>{t("policies")}</TabTitleText>}
                  tooltip={
                    <Tooltip content={t("clientPoliciesPoliciesHelpText")} />
                  }
                >
                  <PoliciesTab />
                </Tab>
              </RoutableTabs>
            </Tab>
          )}
          <Tab
            title={<TabTitleText>{t("userProfile")}</TabTitleText>}
            data-testid="rs-user-profile-tab"
            {...userProfileTab}
          >
            <UserProfileTab setTableData={setTableData as any} />
          </Tab>
          {canViewUserRegistration && (
            <Tab
              title={<TabTitleText>{t("userRegistration")}</TabTitleText>}
              data-testid="rs-userRegistration-tab"
              {...userRegistrationTab}
            >
              <UserRegistration />
            </Tab>
          )}
        </RoutableTabs>
      </AdminPage>
    </FormProvider>
  );
};
