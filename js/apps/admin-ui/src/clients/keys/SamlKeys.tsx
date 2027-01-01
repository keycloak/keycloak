import type CertificateRepresentation from "@keycloak/keycloak-admin-client/lib/defs/certificateRepresentation";
import { FormPanel, HelpItem, useFetch } from "@keycloak/keycloak-ui-shared";
import {
  ActionGroup,
  Button,
  Card,
  CardBody,
  Form,
  FormGroup,
  PageSection,
  Switch,
  Content,
} from "@patternfly/react-core";
import { Fragment, useRef, useState } from "react";
import { Controller, useFormContext } from "react-hook-form";
import { useTranslation } from "react-i18next";
import { useAdminClient } from "../../admin-client";
import { useConfirmDialog } from "../../components/confirm-dialog/ConfirmDialog";
import { FormAccess } from "../../components/form/FormAccess";
import { convertAttributeNameToForm } from "../../util";
import type { FormFields, SaveOptions } from "../ClientDetails";
import { Certificate } from "./Certificate";
import { SamlImportKeyDialog } from "./SamlImportKeyDialog";
import {
  runClientMutationDirectly,
  SamlKeysDialog,
  type ClientMutationRunner,
} from "./SamlKeysDialog";

type SamlKeysProps = {
  clientId: string;
  save: () => void | boolean | Promise<void | boolean>;
  realm?: string;
  saveWithValues?: (
    options: SaveOptions,
  ) => void | boolean | Promise<void | boolean>;
  runClientMutation?: ClientMutationRunner;
  hasConfigureAccess?: boolean;
  updateClientCertificateAttribute?: (
    attributePrefix: string,
    certificate: string,
  ) => void;
};

type KeyMapping = {
  name: string;
  title: string;
  key: string;
  relatedKeys: string[];
};

const KEYS = ["saml.signing", "saml.encryption"] as const;
export type KeyTypes = (typeof KEYS)[number];

const KEYS_MAPPING: { [key in KeyTypes]: KeyMapping } = {
  "saml.signing": {
    name: convertAttributeNameToForm("attributes.saml.client.signature"),
    title: "signingKeysConfig",
    key: "clientSignature",
    relatedKeys: [],
  },
  "saml.encryption": {
    name: convertAttributeNameToForm("attributes.saml.encrypt"),
    title: "encryptionKeysConfig",
    key: "encryptAssertions",
    relatedKeys: [
      convertAttributeNameToForm("attributes.saml.encryption.algorithm"),
      convertAttributeNameToForm("attributes.saml.encryption.keyAlgorithm"),
      convertAttributeNameToForm("attributes.saml.encryption.digestMethod"),
      convertAttributeNameToForm(
        "attributes.saml.encryption.maskGenerationFunction",
      ),
    ],
  },
};

type KeySectionProps = {
  clientId: string;
  keyInfo?: CertificateRepresentation;
  attr: KeyTypes;
  onChanged: (key: KeyTypes) => void;
  onDisable: (key: KeyTypes) => void;
  onImport: (key: KeyTypes) => void;
  save: () => void;
  hasConfigureAccess?: boolean;
};

const KeySection = ({
  keyInfo,
  attr,
  onChanged,
  onDisable,
  onImport,
  save,
  hasConfigureAccess,
}: KeySectionProps) => {
  const { t } = useTranslation();
  const { control, watch } = useFormContext<FormFields>();
  const title = KEYS_MAPPING[attr].title;
  const key = KEYS_MAPPING[attr].key;
  const name = KEYS_MAPPING[attr].name;

  const section = watch(name as keyof FormFields);

  const useMetadataDescriptorUrl = watch(
    convertAttributeNameToForm<FormFields>(
      "attributes.saml.useMetadataDescriptorUrl",
    ),
    "false",
  );

  return (
    <>
      <FormPanel title={t(title)} className="kc-form-panel__panel">
        <Content className="pf-v6-u-pb-lg">
          <Content component="p">{t(`${title}Explain`)}</Content>
        </Content>
        <FormAccess
          role="manage-clients"
          fineGrainedAccess={hasConfigureAccess}
          isHorizontal
        >
          <FormGroup
            labelHelp={
              <HelpItem helpText={t(`${key}Help`)} fieldLabelId={key} />
            }
            label={t(key)}
            fieldId={key}
            hasNoPaddingTop
          >
            <Controller
              name={name as keyof FormFields}
              control={control}
              defaultValue="false"
              render={({ field }) => (
                <Switch
                  data-testid={key}
                  id={key}
                  label={t("on")}
                  isChecked={field.value === "true"}
                  onChange={(_event, value) => {
                    const v = value.toString();
                    if (v === "true" && useMetadataDescriptorUrl === "true") {
                      field.onChange(v);
                      save();
                    } else if (v === "true") {
                      onChanged(attr);
                    } else {
                      onDisable(attr);
                    }
                  }}
                  aria-label={t(key)}
                />
              )}
            />
          </FormGroup>
        </FormAccess>
      </FormPanel>
      {useMetadataDescriptorUrl !== "true" && section === "true" && (
        <Card>
          <CardBody className="kc-form-panel__body">
            <Form isHorizontal>
              {useMetadataDescriptorUrl !== "true" && keyInfo?.certificate && (
                <Certificate
                  helpTextKey={`saml${key}CertificateHelp`}
                  keyInfo={keyInfo}
                />
              )}
              <FormAccess
                role="manage-clients"
                fineGrainedAccess={hasConfigureAccess}
                unWrap
              >
                <ActionGroup>
                  <Button variant="secondary" onClick={() => onImport(attr)}>
                    {t("importKey")}
                  </Button>
                </ActionGroup>
              </FormAccess>
            </Form>
          </CardBody>
        </Card>
      )}
    </>
  );
};

export const SamlKeys = ({
  clientId,
  save,
  realm,
  saveWithValues,
  runClientMutation = runClientMutationDirectly,
  hasConfigureAccess,
  updateClientCertificateAttribute,
}: SamlKeysProps) => {
  const { adminClient } = useAdminClient();

  const { t } = useTranslation();
  const [isChanged, setIsChanged] = useState<KeyTypes>();
  const [keyInfo, setKeyInfo] = useState<CertificateRepresentation[]>();
  const [selectedType, setSelectedType] = useState<KeyTypes>();
  const [openImport, setImportOpen] = useState<KeyTypes>();
  const [refresh, setRefresh] = useState(0);

  const { getValues, setValue } = useFormContext();
  const fallbackFormValues = useRef<Record<string, unknown> | undefined>(
    undefined,
  );

  const restoreFallbackFormValues = () => {
    Object.entries(fallbackFormValues.current ?? {}).forEach(
      ([name, value]) => {
        setValue(name, value as never, { shouldDirty: true });
      },
    );
    fallbackFormValues.current = undefined;
  };

  const updateImportedCertificate = (
    attributePrefix: KeyTypes,
    certificate: string,
  ) => {
    setValue(
      convertAttributeNameToForm<FormFields>(
        `attributes.${attributePrefix}.certificate`,
      ),
      certificate,
    );
    for (const suffix of ["public.key", "kid"]) {
      setValue(
        convertAttributeNameToForm<FormFields>(
          `attributes.${attributePrefix}.${suffix}`,
        ),
        undefined as never,
      );
    }
    updateClientCertificateAttribute?.(attributePrefix, certificate);
    setRefresh((current) => current + 1);
  };

  useFetch(
    () =>
      Promise.all(
        KEYS.map((attr) =>
          adminClient.clients.getKeyInfo({
            id: clientId,
            attr,
            ...(realm ? { realm } : {}),
          }),
        ),
      ),
    (info) => setKeyInfo(info),
    [clientId, realm, refresh],
  );

  const key = selectedType ? KEYS_MAPPING[selectedType].key : "";
  const [toggleDisableDialog, DisableConfirm] = useConfirmDialog({
    titleKey: t("disableSigning", {
      key: t(key),
    }),
    messageKey: t("disableSigningExplain", {
      key: t(key),
    }),
    continueButtonLabel: "yes",
    cancelButtonLabel: "no",
    onConfirm: () => {
      setValue(KEYS_MAPPING[selectedType!].name, "false");
      for (const key of KEYS_MAPPING[selectedType!].relatedKeys) {
        setValue(key, ""); // remove related attributes when disabled
      }
      void save();
    },
  });

  return (
    <PageSection hasBodyWrapper={false} className="keycloak__form">
      {isChanged && (
        <SamlKeysDialog
          id={clientId}
          realm={realm}
          attr={isChanged}
          localeKey={key}
          runClientMutation={runClientMutation}
          hasExistingCertificate={Boolean(
            keyInfo?.[KEYS.indexOf(isChanged)]?.certificate,
          )}
          onCertificateImported={(certificate) =>
            updateImportedCertificate(isChanged, certificate)
          }
          onClose={async () => {
            const formValues: Record<string, string> = {
              [KEYS_MAPPING[selectedType!].name]: "true",
            };
            for (const key of KEYS_MAPPING[selectedType!].relatedKeys) {
              formValues[key] = "";
            }
            let saved: void | boolean;
            if (saveWithValues) {
              saved = await saveWithValues({ formValues });
            } else {
              const names = [
                KEYS_MAPPING[selectedType!].name,
                ...KEYS_MAPPING[selectedType!].relatedKeys,
              ];
              fallbackFormValues.current = Object.fromEntries(
                names.map((name) => [name, getValues(name)]),
              );
              Object.entries(formValues).forEach(([name, value]) => {
                setValue(name, value, { shouldDirty: true });
              });
              try {
                saved = await save();
              } catch (error) {
                restoreFallbackFormValues();
                throw error;
              }
              if (saved === false) {
                restoreFallbackFormValues();
                return false;
              }
              fallbackFormValues.current = undefined;
            }
            if (saved === false) {
              return false;
            }
            setIsChanged(undefined);
            setRefresh((current) => current + 1);
            return true;
          }}
          onCancel={() => {
            restoreFallbackFormValues();
            setIsChanged(undefined);
          }}
        />
      )}
      <DisableConfirm />
      {KEYS.map((attr, index) => (
        <Fragment key={attr}>
          {openImport === attr && (
            <SamlImportKeyDialog
              id={clientId}
              realm={realm}
              attr={attr}
              runClientMutation={runClientMutation}
              onClose={() => setImportOpen(undefined)}
              onImported={(certificate) => {
                updateImportedCertificate(attr, certificate);
              }}
            />
          )}
          <KeySection
            clientId={clientId}
            keyInfo={keyInfo?.[index]}
            attr={attr}
            onChanged={(type) => {
              setIsChanged(type);
              setSelectedType(type);
            }}
            onDisable={(type) => {
              setSelectedType(type);
              toggleDisableDialog();
            }}
            onImport={() => setImportOpen(attr)}
            save={save}
            hasConfigureAccess={hasConfigureAccess}
          />
        </Fragment>
      ))}
    </PageSection>
  );
};
