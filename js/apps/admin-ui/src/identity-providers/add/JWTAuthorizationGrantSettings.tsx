import { useTranslation } from "react-i18next";
import { TextControl, NumberControl } from "@keycloak/keycloak-ui-shared";
import { JWTAuthorizationGrantAssertionSettings } from "./JWTAuthorizationGrantAssertionSettings";
import { Divider } from "@patternfly/react-core";
import { Controller, useFormContext, useWatch } from "react-hook-form";
import { JwksSettings } from "./JwksSettings";
import { useParams } from "react-router-dom";
import type { IdentityProviderParams } from "../routes/IdentityProvider";
import { SwitchField } from "../component/SwitchField";
import { DefaultSwitchControl } from "../../components/SwitchControl";
import { FormGroupField } from "../component/FormGroupField";
import { TimeSelector } from "../../components/time-selector/TimeSelector";
import useIsFeatureEnabled, { Feature } from "../../utils/useIsFeatureEnabled";

export default function JWTAuthorizationGrantSettings() {
  const { t } = useTranslation();
  const { tab } = useParams<IdentityProviderParams>();
  const { control } = useFormContext();
  const isFeatureEnabled = useIsFeatureEnabled();
  const isClientAuthFederatedEnabled = isFeatureEnabled(
    Feature.ClientAuthFederated,
  );
  const supportsClientAssertions = useWatch({
    control,
    name: "config.supportsClientAssertions",
  });

  return (
    <>
      <TextControl
        name="alias"
        label={t("alias")}
        labelIcon={t("aliasHelp")}
        readOnly={tab === "settings"}
        rules={{
          required: t("required"),
        }}
      />
      <TextControl
        name="config.issuer"
        label={t("issuer")}
        rules={{
          required: t("required"),
        }}
      />
      <JwksSettings />
      <JWTAuthorizationGrantAssertionSettings />
      <NumberControl
        name="config.jwtAuthorizationGrantAllowedClockSkew"
        label={t("allowedClockSkew")}
        labelIcon={t("allowedClockSkewHelp")}
        controller={{ defaultValue: 0, rules: { min: 0, max: 2147483 } }}
      />
      {isClientAuthFederatedEnabled && (
        <DefaultSwitchControl
          name="config.supportsClientAssertions"
          label={t("supportsClientAssertions")}
          labelIcon={t("jwtAuthorizationGrantSupportsClientAssertionsHelp")}
          stringify
        />
      )}
      {isClientAuthFederatedEnabled && supportsClientAssertions === "true" && (
        <>
          <SwitchField
            field="config.supportsClientAssertionReuse"
            label="supportsClientAssertionReuse"
          />
          <FormGroupField label="fedClientAssertionMaxExp">
            <Controller
              name="config.fedClientAssertionMaxExp"
              defaultValue={""}
              control={control}
              render={({ field }) => (
                <TimeSelector
                  data-testid="fed-client-assertion-max-expiration-time-input"
                  value={field.value!}
                  onChange={field.onChange}
                  units={["minute", "hour", "day"]}
                />
              )}
            />
          </FormGroupField>
        </>
      )}
      <Divider />
    </>
  );
}
