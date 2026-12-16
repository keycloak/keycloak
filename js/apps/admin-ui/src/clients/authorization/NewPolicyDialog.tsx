import { useTranslation } from "react-i18next";
import {
  Content,
  ContentVariants,
  Modal,
  ModalBody,
  ModalHeader,
  ModalVariant,
} from "@patternfly/react-core";
import { Table, Tbody, Td, Th, Thead, Tr } from "@patternfly/react-table";

import type PolicyProviderRepresentation from "@keycloak/keycloak-admin-client/lib/defs/policyProviderRepresentation";
import { isValidComponentType } from "./policy/validPolicyTypes";
import { useMemo } from "react";
import useLocaleSort, { mapByKey } from "../../utils/useLocaleSort";

type NewPolicyDialogProps = {
  policyProviders?: PolicyProviderRepresentation[];
  toggleDialog: () => void;
  onSelect: (provider: PolicyProviderRepresentation) => void;
};

export const NewPolicyDialog = ({
  policyProviders,
  onSelect,
  toggleDialog,
}: NewPolicyDialogProps) => {
  const { t } = useTranslation();
  const localeSort = useLocaleSort();

  const sortedPolicies = useMemo(
    () =>
      policyProviders ? localeSort(policyProviders, mapByKey("name")) : [],
    [policyProviders],
  );

  return (
    <Modal
      aria-label={t("createPolicy")}
      variant={ModalVariant.medium}
      isOpen
      onClose={toggleDialog}
    >
      <ModalHeader>
        <Content>
          <Content component={ContentVariants.h1}>
            {t("chooseAPolicyType")}
          </Content>
          <Content component="p">{t("chooseAPolicyTypeInstructions")}</Content>
        </Content>
      </ModalHeader>
      <ModalBody>
        <Table aria-label={t("policies")} variant="compact">
          <Thead>
            <Tr>
              <Th>{t("name")}</Th>
              <Th>{t("description")}</Th>
            </Tr>
          </Thead>
          <Tbody>
            {sortedPolicies.map((provider) => (
              <Tr
                key={provider.type}
                data-testid={provider.type}
                onRowClick={() => onSelect(provider)}
                isClickable
              >
                <Td dataLabel={t("name")}>{provider.name}</Td>
                <Td dataLabel={t("description")} style={{ textWrap: "wrap" }}>
                  {isValidComponentType(provider.type!)
                    ? t(`policyProvider.${provider.type}`)
                    : provider.description}
                </Td>
              </Tr>
            ))}
          </Tbody>
        </Table>
      </ModalBody>
    </Modal>
  );
};
