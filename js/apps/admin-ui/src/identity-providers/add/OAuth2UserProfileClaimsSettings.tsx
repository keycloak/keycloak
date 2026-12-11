import { useTranslation } from "react-i18next";
import { TextControl, TitledFormSection } from "@keycloak/keycloak-ui-shared";

export const UserProfileClaimsSettings = () => {
  const { t } = useTranslation();

  return (
    <TitledFormSection title={t("userProfileClaims")}>
      <TextControl
        name="config.userIDClaim"
        label={t("userIDClaim")}
        labelIcon={t("userIDClaimHelp")}
        rules={{
          required: t("required"),
        }}
        defaultValue={"sub"}
      />
      <TextControl
        name="config.userNameClaim"
        label={t("userNameClaim")}
        labelIcon={t("userNameClaimHelp")}
        rules={{
          required: t("required"),
        }}
        defaultValue={"preferred_username"}
      />
      <TextControl
        name="config.emailClaim"
        label={t("emailClaim")}
        labelIcon={t("emailClaimHelp")}
        rules={{
          required: t("required"),
        }}
        defaultValue={"email"}
      />
      <TextControl
        name="config.fullNameClaim"
        label={t("fullNameClaim")}
        labelIcon={t("fullNameClaimHelp")}
        defaultValue={"name"}
      />
      <TextControl
        name="config.givenNameClaim"
        label={t("givenNameClaim")}
        labelIcon={t("givenNameClaimHelp")}
        defaultValue={"given_name"}
      />
      <TextControl
        name="config.familyNameClaim"
        label={t("familyNameClaim")}
        labelIcon={t("familyNameClaimHelp")}
        defaultValue={"family_name"}
      />
    </TitledFormSection>
  );
};
