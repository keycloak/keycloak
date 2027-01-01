import type CertificateRepresentation from "@keycloak/keycloak-admin-client/lib/defs/certificateRepresentation";
import { TextControl, useAlerts, useFetch } from "@keycloak/keycloak-ui-shared";
import {
  ActionGroup,
  AlertVariant,
  Button,
  Card,
  CardBody,
  CardHeader,
  CardTitle,
  PageSection,
  Content,
} from "@patternfly/react-core";
import { SyncAltIcon } from "@patternfly/react-icons";
import { useState } from "react";
import { useFormContext, useWatch } from "react-hook-form";
import { useTranslation } from "react-i18next";
import { useAdminClient } from "../../admin-client";
import { FormAccess } from "../../components/form/FormAccess";
import { DefaultSwitchControl } from "../../components/SwitchControl";
import { convertAttributeNameToForm } from "../../util";
import useToggle from "../../utils/useToggle";
import { FormFields } from "../ClientDetails";
import { KeyInfoArea } from "./Certificate";
import { ImportFile, ImportKeyDialog } from "./ImportKeyDialog";

type KeysProps = {
  save: () => void;
  refresh: () => void;
  clientId: string;
  realm?: string;
  runClientMutation?: <T>(mutation: () => Promise<T>) => Promise<T>;
  updateClientCredentialInfo?: (
    attributePrefix: string,
    info: CertificateRepresentation,
  ) => void;
  hasConfigureAccess?: boolean;
};

const attr = "jwt.credential";

export const Keys = ({
  clientId,
  save,
  refresh: refreshParent,
  realm,
  runClientMutation,
  updateClientCredentialInfo,
  hasConfigureAccess,
}: KeysProps) => {
  const { adminClient } = useAdminClient();
  const effectiveRealm = realm ?? adminClient.realmName;
  const runMutation = <T,>(mutation: () => Promise<T>) =>
    runClientMutation ? runClientMutation(mutation) : mutation();

  const { t } = useTranslation();
  const {
    control,
    setValue,
    formState: { isDirty },
  } = useFormContext<FormFields>();
  const { addAlert, addError } = useAlerts();

  const [keyInfo, setKeyInfo] = useState<CertificateRepresentation>();
  const [openImportKeys, toggleOpenImportKeys, setOpenImportKeys] = useToggle();
  const [key, setKey] = useState(0);
  const refresh = () => {
    setKey(key + 1);
    refreshParent();
  };

  const useJwksUrl = useWatch({
    control,
    name: convertAttributeNameToForm<FormFields>("attributes.use.jwks.url"),
    defaultValue: "false",
  });

  useFetch(
    async () => {
      try {
        return await adminClient.clients.getKeyInfo({
          id: clientId,
          attr,
          realm: effectiveRealm,
        });
      } catch (error) {
        addError("getKeyInfoError", error);
        return {} as CertificateRepresentation;
      }
    },
    (info) => setKeyInfo(info),
    [clientId, effectiveRealm, key],
  );

  const importKey = async (importFile: ImportFile) => {
    try {
      const formData = new FormData();
      const { file, ...rest } = importFile;

      for (const [key, value] of Object.entries(rest)) {
        formData.append(key, value);
      }

      formData.append("file", file);
      await runMutation(async () => {
        const uploaded = await adminClient.clients.uploadCertificate(
          { id: clientId, attr, realm: effectiveRealm },
          formData,
        );
        const info: CertificateRepresentation = uploaded.jwks
          ? { jwks: uploaded.jwks }
          : uploaded;
        for (const [suffix, value] of [
          ["certificate", info.certificate],
          ["public.key", info.publicKey],
          ["kid", info.kid],
        ] as const) {
          setValue(
            convertAttributeNameToForm<FormFields>(
              `attributes.${attr}.${suffix}`,
            ),
            value as never,
            { shouldDirty: false },
          );
        }
        setValue(
          convertAttributeNameToForm<FormFields>("attributes.jwks.string"),
          info.jwks as never,
          { shouldDirty: false },
        );
        setValue(
          convertAttributeNameToForm<FormFields>("attributes.use.jwks.string"),
          (info.jwks ? "true" : undefined) as never,
          { shouldDirty: false },
        );
        updateClientCredentialInfo?.(attr, info);
      });
      addAlert(t("importSuccess"), AlertVariant.success);
      if (updateClientCredentialInfo) {
        setKey((current) => current + 1);
      } else {
        refresh();
      }
    } catch (error) {
      addError("importError", error);
    }
  };

  return (
    <PageSection hasBodyWrapper={false} className="keycloak__form">
      {openImportKeys && (
        <ImportKeyDialog toggleDialog={toggleOpenImportKeys} save={importKey} />
      )}
      <Card>
        <CardHeader>
          <CardTitle>{t("jwksUrlConfig")}</CardTitle>
        </CardHeader>
        <CardBody>
          <Content>
            <Content component="p">{t("keysIntro")}</Content>
          </Content>
        </CardBody>
        <CardBody>
          <FormAccess
            role="manage-clients"
            fineGrainedAccess={hasConfigureAccess}
            isHorizontal
          >
            <DefaultSwitchControl
              name={convertAttributeNameToForm("attributes.use.jwks.url")}
              label={t("useJwksUrl")}
              labelIcon={t("useJwksUrlHelp")}
              stringify
            />
            {useJwksUrl !== "true" &&
              (keyInfo ? (
                <KeyInfoArea keyInfo={keyInfo} />
              ) : (
                "No public key configured"
              ))}
            {useJwksUrl === "true" && (
              <TextControl
                name={convertAttributeNameToForm("attributes.jwks.url")}
                label={t("jwksUrl")}
                labelIcon={t("jwksUrlHelp")}
                type="url"
              />
            )}
            <ActionGroup>
              <Button
                data-testid="saveKeys"
                onClick={save}
                isDisabled={!isDirty}
              >
                {t("save")}
              </Button>
              <Button
                data-testid="import"
                variant="secondary"
                onClick={() => setOpenImportKeys(true)}
                isDisabled={useJwksUrl === "true"}
              >
                {t("import")}
              </Button>
              <Button
                icon={<SyncAltIcon />}
                data-testid="reload"
                variant="secondary"
                onClick={refresh}
                isDisabled={useJwksUrl === "true"}
              >
                {t("refresh")}
              </Button>
            </ActionGroup>
          </FormAccess>
        </CardBody>
      </Card>
    </PageSection>
  );
};
