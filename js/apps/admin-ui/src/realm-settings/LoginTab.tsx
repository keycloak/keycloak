import type RealmRepresentation from "@keycloak/keycloak-admin-client/lib/defs/realmRepresentation";
import { FormGroup, PageSection, Switch } from "@patternfly/react-core";
import { useTranslation } from "react-i18next";
import {
  FormSectionStack,
  HelpItem,
  TitledFormSection,
} from "@keycloak/keycloak-ui-shared";
import { useAdminClient } from "../admin-client";
import { useAlerts } from "@keycloak/keycloak-ui-shared";
import { WEBAUTHN_PASSWORDLESS_POLICY } from "../authentication/policies/Policies";
import { toAuthentication } from "../authentication/routes/Authentication";
import { FormAccess } from "../components/form/FormAccess";
import { SettingsShortcut } from "../components/settings-shortcut/SettingsShortcut";
import { useRealm } from "../context/realm-context/RealmContext";
import useIsFeatureEnabled, { Feature } from "../utils/useIsFeatureEnabled";

type RealmSettingsLoginTabProps = {
  realm: RealmRepresentation;
  refresh: () => void;
};

type SwitchType = { [K in keyof RealmRepresentation]: boolean };

export const RealmSettingsLoginTab = ({
  realm,
  refresh,
}: RealmSettingsLoginTabProps) => {
  const { adminClient } = useAdminClient();

  const { t } = useTranslation();
  const { addAlert, addError } = useAlerts();
  const { realm: realmName } = useRealm();
  const isFeatureEnabled = useIsFeatureEnabled();
  const passkeysVisible = isFeatureEnabled(Feature.Passkeys);
  const updateSwitchValue = async (switches: SwitchType | SwitchType[]) => {
    const name = Array.isArray(switches)
      ? Object.keys(switches[0])[0]
      : Object.keys(switches)[0];

    try {
      await adminClient.realms.update(
        {
          realm: realmName,
        },
        Array.isArray(switches)
          ? switches.reduce((realm, s) => Object.assign(realm, s), realm)
          : Object.assign(realm, switches),
      );
      addAlert(t("enableSwitchSuccess", { switch: t(name) }));
      refresh();
    } catch (error) {
      addError("enableSwitchError", error);
    }
  };

  return (
    <PageSection hasBodyWrapper={false}>
      <FormAccess isHorizontal role="manage-realm">
        <FormSectionStack>
          <TitledFormSection title={t("loginScreenCustomization")}>
            <FormGroup
              label={t("registrationAllowed")}
              fieldId="kc-user-reg"
              labelHelp={
                <HelpItem
                  helpText={t("userRegistrationHelpText")}
                  fieldLabelId="registrationAllowed"
                />
              }
              hasNoPaddingTop
            >
              <Switch
                id="kc-user-reg-switch"
                data-testid="user-reg-switch"
                value={realm.registrationAllowed ? "on" : "off"}
                label={t(realm.registrationAllowed ? "on" : "off")}
                isChecked={realm.registrationAllowed ?? false}
                onChange={async (_event, value) => {
                  await updateSwitchValue({ registrationAllowed: value });
                }}
                aria-label={t("registrationAllowed")}
              />
            </FormGroup>
            <FormGroup
              label={t("resetPasswordAllowed")}
              fieldId="kc-forgot-pw"
              labelHelp={
                <HelpItem
                  helpText={t("forgotPasswordHelpText")}
                  fieldLabelId="resetPasswordAllowed"
                />
              }
              hasNoPaddingTop
            >
              <Switch
                id="kc-forgot-pw-switch"
                data-testid="forgot-pw-switch"
                name="resetPasswordAllowed"
                value={realm.resetPasswordAllowed ? "on" : "off"}
                label={t(realm.resetPasswordAllowed ? "on" : "off")}
                isChecked={realm.resetPasswordAllowed ?? false}
                onChange={async (_event, value) => {
                  await updateSwitchValue({ resetPasswordAllowed: value });
                }}
                aria-label={t("resetPasswordAllowed")}
              />
            </FormGroup>
            <FormGroup
              label={t("rememberMe")}
              fieldId="kc-remember-me"
              labelHelp={
                <HelpItem
                  helpText={t("rememberMeHelpText")}
                  fieldLabelId="rememberMe"
                />
              }
              hasNoPaddingTop
            >
              <Switch
                id="kc-remember-me-switch"
                data-testid="remember-me-switch"
                value={realm.rememberMe ? "on" : "off"}
                label={t(realm.rememberMe ? "on" : "off")}
                isChecked={realm.rememberMe ?? false}
                onChange={async (_event, value) => {
                  await updateSwitchValue({ rememberMe: value });
                }}
                aria-label={t("rememberMe")}
              />
            </FormGroup>
            {passkeysVisible && (
              <FormGroup
                label={t("webAuthnPolicyPasskeysEnabled")}
                fieldId="kc-passkeys-enabled"
                labelHelp={
                  <HelpItem
                    helpText={t("webAuthnPolicyPasskeysEnabledHelp")}
                    fieldLabelId="webAuthnPolicyPasskeysEnabled"
                  />
                }
                hasNoPaddingTop
              >
                <Switch
                  id="kc-passkeys-enabled-switch"
                  data-testid="passkeys-enabled-switch"
                  value={
                    realm.webAuthnPolicyPasswordlessPasskeysEnabled
                      ? "on"
                      : "off"
                  }
                  label={t(
                    realm.webAuthnPolicyPasswordlessPasskeysEnabled
                      ? "on"
                      : "off",
                  )}
                  isChecked={
                    realm.webAuthnPolicyPasswordlessPasskeysEnabled ?? false
                  }
                  onChange={async (_event, value) => {
                    await updateSwitchValue({
                      webAuthnPolicyPasswordlessPasskeysEnabled: value,
                    });
                  }}
                  aria-label={t("webAuthnPolicyPasskeysEnabled")}
                />{" "}
                <SettingsShortcut
                  tooltip={t("passkeysSettingsTooltip")}
                  to={{
                    ...toAuthentication({
                      realm: realmName,
                      tab: "policies",
                    }),
                    search: `?tab=${WEBAUTHN_PASSWORDLESS_POLICY}`,
                  }}
                />
              </FormGroup>
            )}
          </TitledFormSection>
          <TitledFormSection title={t("emailSettings")}>
            <FormGroup
              label={t("registrationEmailAsUsername")}
              fieldId="kc-email-as-username"
              labelHelp={
                <HelpItem
                  helpText={t("emailAsUsernameHelpText")}
                  fieldLabelId="registrationEmailAsUsername"
                />
              }
              hasNoPaddingTop
            >
              <Switch
                id="kc-email-as-username-switch"
                data-testid="email-as-username-switch"
                value={realm.registrationEmailAsUsername ? "on" : "off"}
                label={t(realm.registrationEmailAsUsername ? "on" : "off")}
                isChecked={realm.registrationEmailAsUsername ?? false}
                onChange={async (_event, value) => {
                  await updateSwitchValue([
                    {
                      registrationEmailAsUsername: value,
                    },
                    {
                      duplicateEmailsAllowed: false,
                    },
                  ]);
                }}
                aria-label={t("registrationEmailAsUsername")}
              />
            </FormGroup>
            <FormGroup
              label={t("loginWithEmailAllowed")}
              fieldId="kc-login-with-email"
              labelHelp={
                <HelpItem
                  helpText={t("loginWithEmailHelpText")}
                  fieldLabelId="loginWithEmailAllowed"
                />
              }
              hasNoPaddingTop
            >
              <Switch
                id="kc-login-with-email-switch"
                data-testid="login-with-email-switch"
                value={realm.loginWithEmailAllowed ? "on" : "off"}
                label={t(realm.loginWithEmailAllowed ? "on" : "off")}
                isChecked={realm.loginWithEmailAllowed ?? false}
                onChange={async (_event, value) => {
                  await updateSwitchValue([
                    {
                      loginWithEmailAllowed: value,
                    },
                    { duplicateEmailsAllowed: false },
                  ]);
                }}
                aria-label={t("loginWithEmailAllowed")}
              />
            </FormGroup>
            <FormGroup
              label={t("duplicateEmailsAllowed")}
              fieldId="kc-duplicate-emails"
              labelHelp={
                <HelpItem
                  helpText={t("duplicateEmailsHelpText")}
                  fieldLabelId="duplicateEmailsAllowed"
                />
              }
              hasNoPaddingTop
            >
              <Switch
                id="kc-duplicate-emails-switch"
                data-testid="duplicate-emails-switch"
                label={t(realm.duplicateEmailsAllowed ? "on" : "off")}
                isChecked={realm.duplicateEmailsAllowed ?? false}
                onChange={async (_event, value) => {
                  await updateSwitchValue({
                    duplicateEmailsAllowed: value,
                  });
                }}
                isDisabled={
                  realm.loginWithEmailAllowed ||
                  realm.registrationEmailAsUsername
                }
                aria-label={t("duplicateEmailsAllowed")}
              />
            </FormGroup>
            <FormGroup
              label={t("verifyEmail")}
              fieldId="kc-verify-email"
              labelHelp={
                <HelpItem
                  helpText={t("verifyEmailHelpText")}
                  fieldLabelId="verifyEmail"
                />
              }
              hasNoPaddingTop
            >
              <Switch
                id="kc-verify-email-switch"
                data-testid="verify-email-switch"
                name="verifyEmail"
                value={realm.verifyEmail ? "on" : "off"}
                label={t(realm.verifyEmail ? "on" : "off")}
                isChecked={realm.verifyEmail ?? false}
                onChange={async (_event, value) => {
                  await updateSwitchValue({ verifyEmail: value });
                }}
                aria-label={t("verifyEmail")}
              />
            </FormGroup>
          </TitledFormSection>
          <TitledFormSection title={t("userInfoSettings")}>
            <FormGroup
              label={t("editUsernameAllowed")}
              fieldId="kc-edit-username"
              labelHelp={
                <HelpItem
                  helpText={t("editUsernameHelp")}
                  fieldLabelId="editUsernameAllowed"
                />
              }
              hasNoPaddingTop
            >
              <Switch
                id="kc-edit-username-switch"
                data-testid="edit-username-switch"
                value={realm.editUsernameAllowed ? "on" : "off"}
                label={t(realm.editUsernameAllowed ? "on" : "off")}
                isChecked={realm.editUsernameAllowed ?? false}
                onChange={async (_event, value) => {
                  await updateSwitchValue({ editUsernameAllowed: value });
                }}
                aria-label={t("editUsernameAllowed")}
              />
            </FormGroup>
          </TitledFormSection>
        </FormSectionStack>
      </FormAccess>
    </PageSection>
  );
};
