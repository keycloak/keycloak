import { useTranslation } from "react-i18next";
import { DefaultSwitchControl } from "../../components/SwitchControl";
import { FormGroup } from "@patternfly/react-core";
import { useFormContext, Controller } from "react-hook-form";
import { TimeSelector } from "../../components/time-selector/TimeSelector";
import { SelectControl, HelpItem } from "@keycloak/keycloak-ui-shared";
import { useServerInfo } from "../../context/server-info/ServerInfoProvider";
import { MultiLineInput } from "../../components/multi-line-input/MultiLineInput";

export const JWTAuthorizationGrantAssertionSettings = () => {
  const { t } = useTranslation();
  const { cryptoInfo } = useServerInfo();
  const { control, watch } = useFormContext();
  const linkExistingUserByEmail =
    watch("config.jwtAuthorizationGrantLinkExistingUserByEmail") === "true";

  const asymmetricAlgorithms =
    cryptoInfo?.clientSignatureAsymmetricAlgorithms ?? [];

  return (
    <>
      <DefaultSwitchControl
        name="config.jwtAuthorizationGrantAssertionReuseAllowed"
        label={t("jwtAuthorizationGrantAssertionReuseAllowed")}
        labelIcon={t("jwtAuthorizationGrantAssertionReuseAllowedHelp")}
        stringify
      />

      <FormGroup
        label={t("jwtAuthorizationGrantMaxAllowedAssertionExpiration")}
        fieldId="jwtAuthorizationGrantMaxAllowedAssertionExpiration"
        labelHelp={
          <HelpItem
            helpText={t(
              "jwtAuthorizationGrantMaxAllowedAssertionExpirationHelp",
            )}
            fieldLabelId="jwtAuthorizationGrantMaxAllowedAssertionExpiration"
          />
        }
      >
        <Controller
          name="config.jwtAuthorizationGrantMaxAllowedAssertionExpiration"
          defaultValue={300}
          control={control}
          render={({ field }) => (
            <TimeSelector
              data-testid="jwtAuthorizationGrantMaxAllowedAssertionExpiration"
              value={field.value!}
              onChange={field.onChange}
              units={["second", "minute", "hour"]}
            />
          )}
        />
      </FormGroup>
      <SelectControl
        name="config.jwtAuthorizationGrantAssertionSignatureAlg"
        label={t("jwtAuthorizationGrantAssertionSignatureAlg")}
        labelIcon={t("jwtAuthorizationGrantAssertionSignatureAlgHelp")}
        options={[
          { key: "", value: t("algorithmNotSpecified") },
          ...asymmetricAlgorithms.sort().map((alg) => ({
            key: alg,
            value: alg,
          })),
        ]}
        controller={{
          defaultValue: "",
        }}
      />
      <DefaultSwitchControl
        name="config.jwtAuthorizationGrantLimitAccessTokenExp"
        label={t("jwtAuthorizationGrantLimitAccessTokenExp")}
        labelIcon={t("jwtAuthorizationGrantLimitAccessTokenExpHelp")}
        stringify
      />
      <DefaultSwitchControl
        name="config.jwtAuthorizationGrantLinkExistingUserByEmail"
        label={t("jwtAuthorizationGrantLinkExistingUserByEmail")}
        labelIcon={t("jwtAuthorizationGrantLinkExistingUserByEmailHelp")}
        stringify
      />
      {linkExistingUserByEmail && (
        <FormGroup
          label={t("jwtAuthorizationGrantLinkEmailDomains")}
          fieldId="jwtAuthorizationGrantLinkEmailDomains"
          labelHelp={
            <HelpItem
              helpText={t("jwtAuthorizationGrantLinkEmailDomainsHelp")}
              fieldLabelId="jwtAuthorizationGrantLinkEmailDomains"
            />
          }
        >
          <MultiLineInput
            id="jwtAuthorizationGrantLinkEmailDomains"
            name="config.jwtAuthorizationGrantLinkEmailDomains"
            aria-label={t("jwtAuthorizationGrantLinkEmailDomains")}
            addButtonLabel="addDomain"
            stringify
          />
        </FormGroup>
      )}
    </>
  );
};
