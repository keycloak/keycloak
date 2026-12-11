import {
  Alert,
  Button,
  ButtonVariant,
  Modal,
  ModalVariant,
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
  <Modal
    variant={ModalVariant.medium}
    title="Client key export removed"
    isOpen
    onClose={close}
    actions={[
      <Button key="close" variant={ButtonVariant.primary} onClick={close}>
        Close
      </Button>,
    ]}
  >
    <Alert variant="warning" title="Manage the private key outside Keycloak">
      Generate and store the private key in your application, then import only
      its certificate into Keycloak.
    </Alert>
  </Modal>
);
