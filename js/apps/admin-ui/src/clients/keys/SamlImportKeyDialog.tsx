import { useAlerts } from "@keycloak/keycloak-ui-shared";
import {
  AlertVariant,
  Button,
  ButtonVariant,
  Modal,
  ModalBody,
  ModalFooter,
  ModalHeader,
  ModalVariant,
} from "@patternfly/react-core";
import { FormProvider, useForm } from "react-hook-form";
import { useTranslation } from "react-i18next";
import { useAdminClient } from "../../admin-client";
import { KeyForm } from "./GenerateKeyDialog";
import type { KeyTypes } from "./SamlKeys";
import {
  runClientMutationDirectly,
  submitForm,
  type ClientMutationRunner,
  type SamlKeysDialogForm,
} from "./SamlKeysDialog";

type SamlImportKeyDialogProps = {
  id: string;
  realm?: string;
  attr: KeyTypes;
  onClose: () => void;
  onImported: (certificate: string) => void;
  runClientMutation?: ClientMutationRunner;
};

export const SamlImportKeyDialog = ({
  id,
  realm,
  attr,
  onClose,
  onImported,
  runClientMutation = runClientMutationDirectly,
}: SamlImportKeyDialogProps) => {
  const { adminClient } = useAdminClient();

  const { t } = useTranslation();
  const form = useForm<SamlKeysDialogForm>();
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
        onImported(certificate.certificate!);
      });
      addAlert(t("importSuccess"), AlertVariant.success);
    } catch (error) {
      addError("importError", error);
      throw error;
    }
  };

  const close = () => {
    if (!isSubmitting) {
      onClose();
    }
  };

  return (
    <Modal variant={ModalVariant.small} isOpen={true} onClose={close}>
      <ModalHeader title={t("importKey")} />
      <ModalBody>
        <FormProvider {...form}>
          <KeyForm useFile hasPem />
        </FormProvider>
      </ModalBody>
      <ModalFooter>
        <Button
          key="import"
          data-testid="confirm"
          isDisabled={!isValid || isSubmitting}
          onClick={async () => {
            try {
              await handleSubmit(async (values) => {
                await submit(values);
                onClose();
              })();
            } catch {
              // Keep the dialog open; submit has already shown the import error.
            }
          }}
        >
          {t("import")}
        </Button>
        <Button
          key="cancel"
          data-testid="cancel"
          variant={ButtonVariant.link}
          isDisabled={isSubmitting}
          onClick={close}
        >
          {t("cancel")}
        </Button>
      </ModalFooter>
    </Modal>
  );
};
