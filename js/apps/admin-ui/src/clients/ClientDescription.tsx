import { HelpItem, TextControl } from "@keycloak/keycloak-ui-shared";
import { FormGroup } from "@patternfly/react-core";
import { useTranslation } from "react-i18next";

import { FormAccess } from "../components/form/FormAccess";
import { DefaultSwitchControl } from "../components/SwitchControl";
import { TranslatableField } from "../realm-settings/user-profile/attribute/TranslatableField";

type ClientDescriptionProps = {
  protocol?: string;
  hasConfigureAccess?: boolean;
};

export const ClientDescription = ({
  hasConfigureAccess: configure,
}: ClientDescriptionProps) => {
  const { t } = useTranslation();
  return (
    <FormAccess role="manage-clients" fineGrainedAccess={configure} unWrap>
      <TextControl
        name="clientId"
        label={t("clientId")}
        labelIcon={t("clientIdHelp")}
        rules={{ required: t("required") }}
      />
      <FormGroup
        label={t("name")}
        fieldId="kc-attribute-name"
        labelHelp={
          <HelpItem helpText={t("clientNameHelp")} fieldLabelId="name" />
        }
      >
        <TranslatableField fieldName="name" />
      </FormGroup>
      <FormGroup
        label={t("description")}
        fieldId="kc-attribute-description"
        labelHelp={
          <HelpItem
            helpText={t("clientDescriptionHelp")}
            fieldLabelId="description"
          />
        }
      >
        <TranslatableField
          fieldName="description"
          inputType="textarea"
          rules={{
            maxLength: {
              value: 255,
              message: t("maxLength", { length: 255 }),
            },
          }}
        />
      </FormGroup>
      <DefaultSwitchControl
        name="alwaysDisplayInConsole"
        label={t("alwaysDisplayInUI")}
        labelIcon={t("alwaysDisplayInUIHelp")}
      />
    </FormAccess>
  );
};
