import {
  AlertVariant,
  Button,
  ButtonVariant,
  PageSection,
  Switch,
} from "@patternfly/react-core";
import {
  Action,
  KeycloakDataTable,
  ListEmptyState,
  useAlerts,
} from "@keycloak/keycloak-ui-shared";
import WorkflowRepresentation from "@keycloak/keycloak-admin-client/lib/defs/workflowRepresentation";
import { createContext, useContext, useState } from "react";
import { useTranslation } from "react-i18next";
import { Link, useNavigate } from "react-router-dom";
import { useAdminClient } from "../admin-client";
import { ViewHeader } from "../components/view-header/ViewHeader";
import { useRealm } from "../context/realm-context/RealmContext";
import helpUrls from "../help-urls";
import { useConfirmDialog } from "../components/confirm-dialog/ConfirmDialog";
import { toWorkflowDetail } from "./routes/WorkflowDetail";

type WorkflowToggleContextValue = {
  togglingWorkflowId?: string;
  toggleEnabled: (workflow: WorkflowRepresentation) => void;
};

const WorkflowToggleContext = createContext<WorkflowToggleContextValue>({
  toggleEnabled: () => undefined,
});

const WorkflowEnabledSwitch = (workflow: WorkflowRepresentation) => {
  const { t } = useTranslation();
  const { togglingWorkflowId, toggleEnabled } = useContext(
    WorkflowToggleContext,
  );

  return (
    <Switch
      id={`toggle-enabled-${workflow.id}`}
      data-testid={`toggle-enabled-${workflow.name}`}
      label={t("enabled")}
      labelOff={t("disabled")}
      isChecked={workflow.enabled ?? true}
      isDisabled={togglingWorkflowId !== undefined}
      aria-busy={togglingWorkflowId === workflow.id}
      onChange={() => toggleEnabled(workflow)}
    />
  );
};

export default function WorkflowsSection() {
  const { adminClient } = useAdminClient();

  const { realm } = useRealm();
  const { t } = useTranslation();
  const navigate = useNavigate();
  const { addAlert, addError } = useAlerts();

  const [refreshSignal, setRefreshSignal] = useState(0);
  const [togglingWorkflowId, setTogglingWorkflowId] = useState<string>();

  const loader = async () => {
    try {
      const workflows = await adminClient.workflows.find();
      return workflows.sort(
        (a: WorkflowRepresentation, b: WorkflowRepresentation) => {
          const nameA = a.name ?? "";
          const nameB = b.name ?? "";
          return nameA.localeCompare(nameB);
        },
      );
    } finally {
      // Keep switches disabled until the post-toggle reload finishes.
      setTogglingWorkflowId(undefined);
    }
  };

  const toggleEnabled = async (workflow: WorkflowRepresentation) => {
    const enabled = !(workflow.enabled ?? true);
    const workflowToUpdate = { ...workflow, enabled };
    setTogglingWorkflowId(workflow.id);
    try {
      await adminClient.workflows.update(
        { id: workflow.id! },
        workflowToUpdate,
      );

      addAlert(
        workflowToUpdate.enabled ? t("workflowEnabled") : t("workflowDisabled"),
        AlertVariant.success,
      );
      setRefreshSignal((signal) => signal + 1);
    } catch (error) {
      addError("workflowUpdateError", error);
      setTogglingWorkflowId(undefined);
    }
  };

  const [selectedWorkflow, setSelectedWorkflow] =
    useState<WorkflowRepresentation>();

  const refresh = () => setRefreshSignal((signal) => signal + 1);

  const [toggleDeleteDialog, DeleteConfirm] = useConfirmDialog({
    titleKey: "workflowDeleteConfirm",
    messageKey: t("workflowDeleteConfirmDialog", {
      selectedRoleName: selectedWorkflow ? selectedWorkflow!.name : "",
    }),
    continueButtonLabel: "delete",
    continueButtonVariant: ButtonVariant.danger,
    onConfirm: async () => {
      try {
        await adminClient.workflows.delById({ id: selectedWorkflow!.id! });
        setSelectedWorkflow(undefined);
        addAlert(t("workflowDeletedSuccess"), AlertVariant.success);
        refresh();
      } catch (error) {
        addError("workflowDeleteError", error);
      }
    },
  });

  return (
    <WorkflowToggleContext.Provider
      value={{ togglingWorkflowId, toggleEnabled }}
    >
      <ViewHeader
        titleKey="titleWorkflows"
        subKey="workflowsExplain"
        helpUrl={helpUrls.workflowsUrl}
      />
      <PageSection variant="light" padding={{ default: "noPadding" }}>
        <DeleteConfirm />
        <KeycloakDataTable
          loader={{ signal: refreshSignal, loader }}
          toolbarItem={
            <Button
              data-testid="create-workflow"
              component={(props) => (
                <Link
                  {...props}
                  to={toWorkflowDetail({ realm, mode: "create", id: "new" })}
                />
              )}
            >
              {t("createWorkflow")}
            </Button>
          }
          columns={[
            {
              name: "name",
              displayKey: "name",
              cellRenderer: (row: WorkflowRepresentation) => (
                <Link
                  to={toWorkflowDetail({ realm, mode: "update", id: row.id! })}
                >
                  {row.name}
                </Link>
              ),
            },
            {
              name: "id",
              displayKey: "id",
            },
            {
              name: "status",
              displayKey: "status",
              cellRenderer: WorkflowEnabledSwitch,
            },
          ]}
          actions={[
            {
              title: t("delete"),
              onRowClick: (workflow) => {
                setSelectedWorkflow(workflow);
                toggleDeleteDialog();
              },
            } as Action<WorkflowRepresentation>,
            {
              title: t("copy"),
              onRowClick: (workflow) => {
                setSelectedWorkflow(workflow);
                void navigate(
                  toWorkflowDetail({ realm, mode: "copy", id: workflow.id! }),
                );
              },
            } as Action<WorkflowRepresentation>,
          ]}
          ariaLabelKey="workflows"
          emptyState={
            <ListEmptyState
              message={t("emptyWorkflows")}
              instructions={t("emptyWorkflowsInstructions")}
              primaryActionText={t("createWorkflow")}
              onPrimaryAction={() =>
                void navigate(
                  toWorkflowDetail({ realm, mode: "create", id: "new" }),
                )
              }
            />
          }
        />
      </PageSection>
    </WorkflowToggleContext.Provider>
  );
}
