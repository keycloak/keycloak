import type UserRepresentation from "@keycloak/keycloak-admin-client/lib/defs/userRepresentation";
import {
  Button,
  Label,
  Modal,
  ModalBody,
  ModalFooter,
  ModalHeader,
  ModalVariant,
} from "@patternfly/react-core";
import { InfoCircleIcon } from "@patternfly/react-icons";
import { differenceBy } from "lodash-es";
import { useState } from "react";
import { useTranslation } from "react-i18next";
import { useAdminClient } from "../admin-client";
import { useAlerts } from "@keycloak/keycloak-ui-shared";
import { ListEmptyState } from "@keycloak/keycloak-ui-shared";
import { KeycloakDataTable } from "@keycloak/keycloak-ui-shared";
import { emptyFormatter } from "../util";

type MemberModalProps = {
  membersQuery: (first?: number, max?: number) => Promise<UserRepresentation[]>;
  onAdd: (users: UserRepresentation[]) => Promise<void>;
  onClose: () => void;
  onBack?: () => void;
  orgId?: string;
  titleKey?: string;
  description?: string;
  confirmLabelKey?: string;
  filterEmptyEmail?: boolean;
};

const UserDetail = (user: UserRepresentation) => {
  const { t } = useTranslation();
  return (
    <>
      {user.username}{" "}
      {!user.enabled && (
        <Label color="red" icon={<InfoCircleIcon />}>
          {t("disabled")}
        </Label>
      )}
    </>
  );
};

export const MemberModal = ({
  membersQuery,
  onAdd,
  onClose,
  onBack,
  orgId,
  titleKey = "addMember",
  description,
  confirmLabelKey = "add",
  filterEmptyEmail = false,
}: MemberModalProps) => {
  const { adminClient } = useAdminClient();

  const { t } = useTranslation();
  const { addError } = useAlerts();
  const [selectedRows, setSelectedRows] = useState<UserRepresentation[]>([]);

  const loader = async (first?: number, max?: number, search?: string) => {
    const members = await membersQuery(first, max);
    const params: { [name: string]: string | number } = {
      first: first!,
      max: max! + members.length,
      search: search || "",
    };

    const usersQuery = orgId
      ? async (params: { [name: string]: string | number }) => {
          return await adminClient.organizations.listMembers({
            orgId,
            ...params,
          });
        }
      : async (params: { [name: string]: string | number }) => {
          return await adminClient.users.find({ ...params });
        };

    try {
      const users = await usersQuery(params);
      const filtered = differenceBy(users, members, "id");
      return (
        filterEmptyEmail ? filtered.filter((u) => u.email) : filtered
      ).slice(0, max);
    } catch (error) {
      addError("noUsersFoundError", error);
      return [];
    }
  };

  return (
    <Modal
      variant={ModalVariant.large}
      isOpen
      onClose={onClose}
      aria-label={t(titleKey)}
    >
      <ModalHeader title={t(titleKey)} description={description} />
      <ModalBody>
        <KeycloakDataTable
          hasNoFooterToolbarPadding
          loader={loader}
          isPaginated
          ariaLabelKey="titleUsers"
          searchPlaceholderKey="searchForUser"
          canSelectAll
          onSelect={(rows) => setSelectedRows([...rows])}
          emptyState={
            <ListEmptyState
              message={t("noUsersFound")}
              instructions={t("emptyInstructions")}
            />
          }
          columns={[
            {
              name: "username",
              displayKey: "username",
              cellRenderer: UserDetail,
            },
            {
              name: "email",
              displayKey: "email",
              cellFormatters: [emptyFormatter()],
            },
            {
              name: "lastName",
              displayKey: "lastName",
              cellFormatters: [emptyFormatter()],
            },
            {
              name: "firstName",
              displayKey: "firstName",
              cellFormatters: [emptyFormatter()],
            },
          ]}
        />
      </ModalBody>
      <ModalFooter>
        {onBack && (
          <Button
            data-testid="back"
            key="back"
            variant="secondary"
            onClick={onBack}
          >
            {t("back")}
          </Button>
        )}
        <Button
          data-testid="add"
          key="confirm"
          variant="primary"
          onClick={async () => {
            await onAdd(selectedRows);
            onClose();
          }}
        >
          {t(confirmLabelKey)}
        </Button>
        <Button
          data-testid="cancel"
          key="cancel"
          variant="link"
          onClick={onClose}
        >
          {t("cancel")}
        </Button>
      </ModalFooter>
    </Modal>
  );
};
