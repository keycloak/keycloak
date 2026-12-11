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

type UserAttributesDialogProps = {
  credentialScopeName: string;
  userAttributes: Record<string, string[]>;
  onClose: () => void;
};

export const UserAttributesDialog = ({
  credentialScopeName,
  userAttributes,
  onClose,
}: UserAttributesDialogProps) => {
  const { t } = useTranslation();

  return (
    <Modal
      variant={ModalVariant.medium}
      isOpen
      onClose={onClose}
      aria-label={t("credentialUserAttributesFor", { credentialScopeName })}
    >
      <ModalHeader
        title={t("credentialUserAttributesFor", { credentialScopeName })}
      />
      <ModalBody>
        <Table
          aria-label={t("credentialUserAttributes")}
          variant={TableVariant.compact}
        >
          <Thead>
            <Tr>
              <Th>{t("credentialAttributeName")}</Th>
              <Th>{t("credentialAttributeValue")}</Th>
            </Tr>
          </Thead>
          <Tbody>
            {Object.entries(userAttributes).map(([key, values]) => (
              <Tr key={key}>
                <Td dataLabel={t("credentialAttributeName")}>{key}</Td>
                <Td dataLabel={t("credentialAttributeValue")}>
                  {values.join(", ")}
                </Td>
              </Tr>
            ))}
          </Tbody>
        </Table>
      </ModalBody>
    </Modal>
  );
};
