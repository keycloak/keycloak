import KeycloakAdminClient from "@keycloak/keycloak-admin-client";
import type CertificateRepresentation from "@keycloak/keycloak-admin-client/lib/defs/certificateRepresentation";
import {
  Alert,
  AlertVariant,
  Button,
  ButtonVariant,
  Modal,
  ModalVariant,
  Text,
  TextContent,
  Title,
} from "@patternfly/react-core";
import { FormProvider, useForm } from "react-hook-form";
import { useState } from "react";
import { useTranslation } from "react-i18next";
import { useAdminClient } from "../../admin-client";
import { useAlerts } from "@keycloak/keycloak-ui-shared";
import { KeyForm } from "./GenerateKeyDialog";
import type { KeyTypes } from "./SamlKeys";

type SamlKeysDialogProps = {
  id: string;
  realm?: string;
  attr: KeyTypes;
  localeKey: string;
  onClose: () => void | boolean | Promise<void | boolean>;
  onCancel: () => void;
  runClientMutation?: ClientMutationRunner;
  onCertificateImported?: (certificate: string) => void;
};

export type ClientMutationRunner = <T>(
  mutation: () => Promise<T>,
) => Promise<T>;

export const runClientMutationDirectly: ClientMutationRunner = (mutation) =>
  mutation();

export type SamlKeysDialogForm = {
  file: File;
  format: string;
  keyAlias: string;
  storePassword: string;
  keyPassword: string;
};

export const submitForm = async (
  adminClient: KeycloakAdminClient,
  form: SamlKeysDialogForm,
  id: string,
  attr: KeyTypes,
  realm?: string,
): Promise<CertificateRepresentation> => {
  const formData = new FormData();
  const { file, ...rest } = form;
  Object.entries(rest).forEach(([key, value]) =>
    formData.append(key === "format" ? "keystoreFormat" : key, value),
  );
  formData.append("file", file);

  const certificate = await adminClient.clients.uploadCertificate(
    { id, attr, ...(realm ? { realm } : {}) },
    formData,
  );
  if (!certificate.certificate) {
    throw new Error("The uploaded file does not contain an X.509 certificate");
  }
  return certificate;
};

export const SamlKeysDialog = ({
  id,
  realm,
  attr,
  localeKey,
  onClose,
  onCancel,
  runClientMutation = runClientMutationDirectly,
  onCertificateImported,
}: SamlKeysDialogProps) => {
  const { adminClient } = useAdminClient();

  const { t } = useTranslation();
  const [isSavingClient, setIsSavingClient] = useState(false);
  const [certificateUploaded, setCertificateUploaded] = useState(false);
  const form = useForm<SamlKeysDialogForm>({ mode: "onChange" });
  const {
    handleSubmit,
    formState: { isValid, isSubmitting },
  } = form;

  const { addAlert, addError } = useAlerts();

  const submit = async (form: SamlKeysDialogForm) => {
    try {
      await runClientMutation(async () => {
        const certificate = await submitForm(
          adminClient,
          form,
          id,
          attr,
          realm,
        );
        onCertificateImported?.(certificate.certificate!);
        setCertificateUploaded(true);
      });
      addAlert(t("importSuccess"), AlertVariant.success);
    } catch (error) {
      addError("importError", error);
      throw error;
    }
  };

  const cancel = () => {
    if (!isSubmitting && !isSavingClient) {
      onCancel();
    }
  };

  return (
    <Modal
      variant={ModalVariant.medium}
      aria-label={t("enableClientSignatureRequiredModal")}
      header={
        <TextContent>
          <Title headingLevel="h1">
            {t("enableClientSignatureRequired", {
              key: t(localeKey),
            })}
          </Title>
          <Text>
            {t("enableClientSignatureRequiredExplain", {
              key: t(localeKey),
            })}
          </Text>
        </TextContent>
      }
      isOpen={true}
      onClose={cancel}
      actions={[
        <Button
          id="modal-confirm"
          key="confirm"
          data-testid="confirm"
          variant="primary"
          isDisabled={
            (!certificateUploaded && !isValid) || isSubmitting || isSavingClient
          }
          onClick={async () => {
            setIsSavingClient(true);
            try {
              const saveClient = async () => {
                const canClose = await onClose();
                if (canClose === false) {
                  return;
                }
              };

              if (!certificateUploaded) {
                await handleSubmit(async (values) => {
                  await submit(values);
                  await saveClient();
                })();
              } else {
                await saveClient();
              }
            } catch {
              // Keep the dialog open; submit has already shown the import error.
            } finally {
              setIsSavingClient(false);
            }
          }}
        >
          {t("confirm")}
        </Button>,
        <Button
          id="modal-cancel"
          key="cancel"
          data-testid="cancel"
          variant={ButtonVariant.link}
          isDisabled={isSubmitting || isSavingClient}
          onClick={cancel}
        >
          {t("cancel")}
        </Button>,
      ]}
    >
      <FormProvider {...form}>
        {certificateUploaded && (
          <Alert
            variant={AlertVariant.info}
            title={t("certificateImportedEnableRetryTitle")}
          >
            {t("certificateImportedEnableRetry")}
          </Alert>
        )}
        {!certificateUploaded && <KeyForm useFile hasPem />}
      </FormProvider>
    </Modal>
  );
};
