import type CredentialRepresentation from "@keycloak/keycloak-admin-client/lib/defs/credentialRepresentation";
import {
  AlertVariant,
  Button,
  Form,
  Flex,
  InputGroup,
  InputGroupItem,
  TextInput,
} from "@patternfly/react-core";
import { CheckIcon, PencilAltIcon, TimesIcon } from "@patternfly/react-icons";
import { useForm } from "react-hook-form";
import { useTranslation } from "react-i18next";
import { useAdminClient } from "../../admin-client";
import { useAlerts } from "@keycloak/keycloak-ui-shared";

type UserLabelForm = {
  userLabel: string;
};

type InlineLabelEditProps = {
  userId: string;
  credential: CredentialRepresentation;
  isEditable: boolean;
  toggle: () => void;
};

export const InlineLabelEdit = ({
  userId,
  credential,
  isEditable,
  toggle,
}: InlineLabelEditProps) => {
  const { adminClient } = useAdminClient();

  const { t } = useTranslation();
  const { register, handleSubmit } = useForm<UserLabelForm>();

  const { addAlert, addError } = useAlerts();

  const saveUserLabel = async (userLabel: UserLabelForm) => {
    try {
      await adminClient.users.updateCredentialLabel(
        {
          id: userId,
          credentialId: credential.id!,
        },
        userLabel.userLabel || "",
      );
      addAlert(t("updateCredentialUserLabelSuccess"), AlertVariant.success);
      toggle();
    } catch (error) {
      addError("updateCredentialUserLabelError", error);
    }
  };

  if (!isEditable) {
    return (
      <Flex
        alignItems={{ default: "alignItemsCenter" }}
        gap={{ default: "gapXs" }}
      >
        {credential.userLabel}
        <Button
          aria-label={t("editUserLabel")}
          variant="plain"
          onClick={toggle}
          data-testid="editUserLabelBtn"
          icon={<PencilAltIcon />}
        />
      </Flex>
    );
  }

  return (
    <Form onSubmit={handleSubmit(saveUserLabel)}>
      <InputGroup>
        <InputGroupItem isFill>
          <TextInput
            data-testid="userLabelFld"
            defaultValue={credential.userLabel}
            aria-label={t("userLabel")}
            {...register("userLabel")}
          />
        </InputGroupItem>
        <InputGroupItem>
          <Button
            data-testid="editUserLabelAcceptBtn"
            variant="plain"
            aria-label={t("acceptBtn")}
            type="submit"
            icon={<CheckIcon />}
          />
        </InputGroupItem>
        <InputGroupItem>
          <Button
            data-testid="editUserLabelCancelBtn"
            variant="plain"
            aria-label={t("cancelBtn")}
            onClick={toggle}
            icon={<TimesIcon />}
          />
        </InputGroupItem>
      </InputGroup>
    </Form>
  );
};
