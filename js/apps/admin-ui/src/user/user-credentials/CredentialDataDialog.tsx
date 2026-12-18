import { useTranslation } from "react-i18next";
import {
  Modal,
  ModalBody,
  ModalHeader,
  ModalVariant,
} from "@patternfly/react-core";
import {
  Table,
  TableVariant,
  Tbody,
  Td,
  Th,
  Thead,
  Tr,
} from "@patternfly/react-table";

type CredentialDataDialogProps = {
  title: string;
  credentialData: [string, string][];
  onClose: () => void;
};

export const CredentialDataDialog = ({
  title,
  credentialData,
  onClose,
}: CredentialDataDialogProps) => {
  const { t } = useTranslation();
  return (
    <Modal
      variant={ModalVariant.medium}
      data-testid="passwordDataDialog"
      isOpen
      onClose={onClose}
    >
      <ModalHeader title={title} />
      <ModalBody>
        <Table
          aria-label={title}
          data-testid="password-data-dialog"
          variant={TableVariant.compact}
        >
          <Thead>
            <Tr>
              <Th>{t("showPasswordDataName")}</Th>
              <Th>{t("showPasswordDataValue")}</Th>
            </Tr>
          </Thead>
          <Tbody>
            {credentialData.map((cred, index) => {
              return (
                <Tr key={index}>
                  <Td dataLabel={t("showPasswordDataName")}>{cred[0]}</Td>
                  <Td dataLabel={t("showPasswordDataValue")}>{cred[1]}</Td>
                </Tr>
              );
            })}
          </Tbody>
        </Table>
      </ModalBody>
    </Modal>
  );
};
