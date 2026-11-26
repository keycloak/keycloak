import { useEnvironment } from "@keycloak/keycloak-ui-shared";
import {
  Button,
  Flex,
  FlexItem,
  Modal,
  ModalBody,
  ModalFooter,
  ModalHeader,
  ModalVariant,
} from "@patternfly/react-core";
import { ExternalLinkAltIcon } from "@patternfly/react-icons";
import { useState } from "react";
import { useTranslation } from "react-i18next";

import { deleteVerifiableCredential } from "../api/methods";
import { UserVerifiableCredentialRepresentation } from "../api/representations";
import { useAccountAlerts } from "../utils/useAccountAlerts";
import { UserAttributesDialog } from "./UserAttributesDialog";
import { IssuedCredentialsModal } from "./IssuedCredentialsModal";

type CredentialActionsProps = {
  credential: UserVerifiableCredentialRepresentation;
  refresh: () => void;
};

type RevokeDialogProps = {
  isOpen: boolean;
  credentialName: string;
  onClose: () => void;
  onConfirm: () => Promise<void>;
  t: (key: string, params?: any) => string;
};

const RevokeDialog = ({
  isOpen,
  credentialName,
  onClose,
  onConfirm,
  t,
}: RevokeDialogProps) => {
  if (!isOpen) return null;

  const modalTitle = t("revokeVerifiableCredentialTitle");

  return (
    <Modal
      variant={ModalVariant.small}
      isOpen
      onClose={onClose}
      aria-label={modalTitle}
    >
      <ModalHeader title={modalTitle} />
      <ModalBody>
        {t("deleteCredentialConfirm", {
          credentialName,
        })}
      </ModalBody>
      <ModalFooter>
        <Button
          key="confirm"
          variant="danger"
          onClick={async () => {
            await onConfirm();
            onClose();
          }}
        >
          {t("doRevoke")}
        </Button>
        <Button key="cancel" variant="link" onClick={onClose}>
          {t("doCancel")}
        </Button>
      </ModalFooter>
    </Modal>
  );
};

export const CredentialActions = ({
  credential,
  refresh,
}: CredentialActionsProps) => {
  const { t } = useTranslation();
  const context = useEnvironment();
  const { addAlert, addError } = useAccountAlerts();
  const [showAttributesDialog, setShowAttributesDialog] = useState(false);
  const [showIssuedCredentialsModal, setShowIssuedCredentialsModal] =
    useState(false);
  const [showRevokeDialog, setShowRevokeDialog] = useState(false);

  const hasUserAttributes =
    credential.userAttributes != null &&
    Object.keys(credential.userAttributes).length > 0;

  const hasManageRole = () => {
    const token = context.keycloak.tokenParsed;
    const accountRoles = token?.resource_access?.["account"]?.roles || [];
    return (
      accountRoles.includes("manage-account") ||
      accountRoles.includes("manage-verifiable-credentials")
    );
  };

  const handleDelete = async () => {
    try {
      await deleteVerifiableCredential(
        context,
        credential.credentialScopeName!,
      );
      addAlert(t("credentialDeletedSuccess"));
      refresh();
    } catch (error) {
      addError("credentialDeleteError", error);
    }
  };

  const handleIssueToWallet = async () => {
    try {
      // Construct the AIA action parameter
      const config = {
        credentialConfigurationId: credential.credentialConfigurationId,
        preAuthorized: false,
      };

      // Base64 encode the config
      const encodedConfig = btoa(JSON.stringify(config));

      // Trigger AIA flow using keycloak.login()
      await context.keycloak.login({
        action: `verifiable_credential_offer:${encodedConfig}`,
      });
    } catch (error) {
      addError("credentialIssuanceError", error);
    }
  };

  return (
    <>
      <RevokeDialog
        isOpen={showRevokeDialog}
        credentialName={credential.credentialScopeName!}
        onClose={() => setShowRevokeDialog(false)}
        onConfirm={handleDelete}
        t={t}
      />
      {showAttributesDialog && hasUserAttributes && (
        <UserAttributesDialog
          credentialScopeName={credential.credentialScopeName!}
          userAttributes={credential.userAttributes!}
          onClose={() => setShowAttributesDialog(false)}
        />
      )}
      {showIssuedCredentialsModal && (
        <IssuedCredentialsModal
          credentialScopeName={credential.credentialScopeName!}
          parentRevision={credential.revision}
          onClose={() => setShowIssuedCredentialsModal(false)}
        />
      )}
      <Flex
        id={`credential-${credential.credentialScopeName}`}
        role="group"
        aria-label={t("action")}
      >
        <FlexItem>
          <Button
            id={`credential-${credential.credentialScopeName}-view-issued`}
            variant="link"
            isInline
            onClick={() => setShowIssuedCredentialsModal(true)}
          >
            {t("viewIssuedCredentials")}
          </Button>
        </FlexItem>
        <FlexItem>
          <Button
            id={`credential-${credential.credentialScopeName}-issue`}
            variant="link"
            isInline
            onClick={handleIssueToWallet}
            icon={<ExternalLinkAltIcon />}
          >
            {t("issueToWallet")}
          </Button>
        </FlexItem>
        {hasManageRole() && (
          <FlexItem>
            <Button
              variant="link"
              isInline
              onClick={() => setShowRevokeDialog(true)}
            >
              {t("doRevoke")}
            </Button>
          </FlexItem>
        )}
      </Flex>
    </>
  );
};
