import {
  Alert,
  Button,
  ButtonVariant,
  Modal,
  ModalBody,
  ModalFooter,
  ModalHeader,
} from "@patternfly/react-core";
import type { KeyTypes } from "./SamlKeys";

/** @deprecated Client private keys are no longer exported from Keycloak. */
export const ExportSamlKeyDialog = ({
  close,
}: {
  clientId: string;
  close: () => void;
  keyType: KeyTypes;
}) => (
  <Modal variant="medium" isOpen onClose={close}>
    <ModalHeader title="Client key export removed" />
    <ModalBody>
      <Alert variant="warning" title="Manage the private key outside Keycloak">
        Generate and store the private key in your application, then import only
        its certificate into Keycloak.
      </Alert>
    </ModalBody>
    <ModalFooter>
      <Button variant={ButtonVariant.primary} onClick={close}>
        Close
      </Button>
    </ModalFooter>
  </Modal>
);
