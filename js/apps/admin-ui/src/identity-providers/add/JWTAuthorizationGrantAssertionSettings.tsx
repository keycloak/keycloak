import { useTranslation } from "react-i18next";
import { DefaultSwitchControl } from "../../components/SwitchControl";
import { FormGroup } from "@patternfly/react-core";
import { useFormContext, useWatch, Controller } from "react-hook-form";
import { TimeSelector } from "../../components/time-selector/TimeSelector";
import {
  SelectControl,
  HelpItem,
  TextControl,
} from "@keycloak/keycloak-ui-shared";
import { useServerInfo } from "../../context/server-info/ServerInfoProvider";

export const JWTAuthorizationGrantAssertionSettings = () => {
  const { t } = useTranslation();
  const { cryptoInfo } = useServerInfo();
  const { control } = useFormContext();
  const assertionReuseAllowed = useWatch({
    control,
    name: "config.jwtAuthorizationGrantAssertionReuseAllowed",
  });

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
      {assertionReuseAllowed !== "true" && (
        <TextControl
          name="config.jwtAuthorizationGrantAssertionIdClaim"
          label={t("jwtAuthorizationGrantAssertionIdClaim")}
          labelIcon={t("jwtAuthorizationGrantAssertionIdClaimHelp")}
          placeholder="jti"
        />
      )}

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
    </>
  );
};
