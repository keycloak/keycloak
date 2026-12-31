import type ClientRepresentation from "@keycloak/keycloak-admin-client/lib/defs/clientRepresentation";
import { useAlerts, useFetch } from "@keycloak/keycloak-ui-shared";
import {
  AlertVariant,
  ButtonVariant,
  Divider,
  DropdownItem,
  Label,
  Tab,
  TabTitleText,
  Tooltip,
} from "@patternfly/react-core";
import { InfoCircleIcon } from "@patternfly/react-icons";
import { cloneDeep, isEqual, set, sortBy } from "lodash-es";
import { useEffect, useMemo, useRef, useState } from "react";
import { Controller, FormProvider, useForm, useWatch } from "react-hook-form";
import { useTranslation } from "react-i18next";
import { useNavigate } from "react-router-dom";
import { AdminPageContent } from "../components/page/AdminPage";
import { AdminTabs } from "../components/routable-tabs/AdminTabs";
import { useAdminClient } from "../admin-client";
import {
  ConfirmDialogModal,
  useConfirmDialog,
} from "../components/confirm-dialog/ConfirmDialog";
import { DownloadDialog } from "../components/download-dialog/DownloadDialog";
import type { KeyValueType } from "../components/key-value-form/key-value-convert";
import { KeycloakSpinner } from "@keycloak/keycloak-ui-shared";
import { PermissionsTab } from "../components/permission-tab/PermissionTab";
import { RolesList } from "../components/roles-list/RolesList";
import {
  RoutableTabs,
  useRoutableTab,
} from "../components/routable-tabs/RoutableTabs";
import {
  ViewHeader,
  ViewHeaderBadge,
} from "../components/view-header/ViewHeader";
import { useAccess } from "../context/access/Access";
import { useRealm } from "../context/realm-context/RealmContext";
import {
  convertAttributeNameToForm,
  convertFormValuesToObject,
  convertToFormValues,
  exportClient,
} from "../util";
import useIsFeatureEnabled, { Feature } from "../utils/useIsFeatureEnabled";
import { useParams } from "../utils/useParams";
import useToggle from "../utils/useToggle";
import { AdvancedTab } from "./AdvancedTab";
import { ClientSessions } from "./ClientSessions";
import { ClientSettings } from "./ClientSettings";
import { ClientAttributesTab } from "./attributes/ClientAttributesTab";
import {
  toClientFormModel,
  toClientToSave,
  toCustomAttributeFieldErrors,
  toSavedClient,
  validateCustomAttributes,
} from "./attributes/clientAttributes";
import { SsfTab } from "./ssf/SsfTab";
import { AuthorizationEvaluate } from "./authorization/AuthorizationEvaluate";
import { AuthorizationExport } from "./authorization/AuthorizationExport";
import { AuthorizationPermissions } from "./authorization/Permissions";
import { AuthorizationPolicies } from "./authorization/Policies";
import { AuthorizationResources } from "./authorization/Resources";
import { AuthorizationScopes } from "./authorization/Scopes";
import { AuthorizationSettings } from "./authorization/Settings";
import { Credentials } from "./credentials/Credentials";
import { Keys } from "./keys/Keys";
import { SamlKeys } from "./keys/SamlKeys";
import {
  AuthorizationTab,
  toAuthorizationTab,
} from "./routes/AuthenticationTab";
import { ClientParams, ClientTab, toClient } from "./routes/Client";
import { toClientRole } from "./routes/ClientRole";
import { ClientScopesTab, toClientScopesTab } from "./routes/ClientScopeTab";
import { SsfClientTab, toSsfClientTab } from "./routes/ClientSsfTab";
import { toClients } from "./routes/Clients";
import { toCreateRole } from "./routes/NewRole";
import { ClientScopes } from "./scopes/ClientScopes";
import { EvaluateScopes } from "./scopes/EvaluateScopes";
import { ServiceAccount } from "./service-account/ServiceAccount";
import { getProtocolName, isRealmClient } from "./utils";
import { UserEvents } from "../events/UserEvents";
import { useIsAdminPermissionsClient } from "../utils/useIsAdminPermissionsClient";
import { AdminEvents } from "../events/AdminEvents";

type ClientDetailHeaderProps = {
  onChange: (value: boolean) => void;
  value: boolean | undefined;
  save: () => void;
  client: ClientRepresentation;
  toggleDownloadDialog: () => void;
  toggleDeleteDialog: () => void;
};

const ClientDetailHeader = ({
  onChange,
  value,
  save,
  client,
  toggleDownloadDialog,
  toggleDeleteDialog,
}: ClientDetailHeaderProps) => {
  const { t } = useTranslation();
  const [toggleDisableDialog, DisableConfirm] = useConfirmDialog({
    titleKey: "disableConfirmClientTitle",
    messageKey: "disableConfirmClient",
    continueButtonLabel: "disable",
    onConfirm: () => {
      onChange(!value);
      save();
    },
  });

  const badges = useMemo<ViewHeaderBadge[]>(() => {
    const protocolName = getProtocolName(
      t,
      client.protocol ?? "openid-connect",
    );

    const text = client.bearerOnly ? (
      <Tooltip
        data-testid="bearer-only-explainer-tooltip"
        content={t("explainBearerOnly")}
      >
        <Label
          data-testid="bearer-only-explainer-label"
          icon={<InfoCircleIcon />}
        >
          {protocolName}
        </Label>
      </Tooltip>
    ) : (
      <Label>{protocolName}</Label>
    );

    return [{ text }];
  }, [client, t]);

  const { hasAccess } = useAccess();
  const isManager = hasAccess("manage-clients") || client.access?.configure;

  const dropdownItems = [
    <DropdownItem key="download" onClick={toggleDownloadDialog}>
      {t("downloadAdapterConfig")}
    </DropdownItem>,
    <DropdownItem key="export" onClick={() => exportClient(client)}>
      {t("export")}
    </DropdownItem>,
    ...(!isRealmClient(client) && isManager
      ? [
          <Divider key="divider" />,
          <DropdownItem
            data-testid="delete-client"
            key="delete"
            onClick={toggleDeleteDialog}
          >
            {t("delete")}
          </DropdownItem>,
        ]
      : []),
  ];

  return (
    <>
      <DisableConfirm />
      <ViewHeader
        titleKey={client.clientId!}
        subKey="clientsExplain"
        badges={badges}
        divider={false}
        isReadOnly={!isManager}
        helpTextKey="enableDisable"
        dropdownItems={dropdownItems}
        isEnabled={value}
        onToggle={(value) => {
          if (!value) {
            toggleDisableDialog();
          } else {
            onChange(value);
            save();
          }
        }}
      />
    </>
  );
};

const reconcileCertificateAttributes = (
  submittedClient: ClientRepresentation,
  clientAtSubmission: ClientRepresentation | undefined,
  latestClient: ClientRepresentation | undefined,
) => {
  const submittedAttributes = (submittedClient.attributes ??= {});
  const submittedAtClick = clientAtSubmission?.attributes ?? {};
  const latestAttributes = latestClient?.attributes ?? {};
  const suffixes = [".certificate", ".public.key", ".kid"];
  const attributePrefixes = new Set<string>();
  [...Object.keys(submittedAtClick), ...Object.keys(latestAttributes)].forEach(
    (name) => {
      const suffix = suffixes.find((candidate) => name.endsWith(candidate));
      if (suffix) {
        attributePrefixes.add(name.slice(0, -suffix.length));
      }
    },
  );

  for (const attributePrefix of attributePrefixes) {
    const relatedAttributes = [
      `${attributePrefix}.certificate`,
      `${attributePrefix}.public.key`,
      `${attributePrefix}.kid`,
    ];
    if (
      relatedAttributes.every((attribute) =>
        isEqual(submittedAtClick[attribute], latestAttributes[attribute]),
      )
    ) {
      continue;
    }

    for (const attribute of relatedAttributes) {
      if (latestAttributes[attribute] === undefined) {
        delete submittedAttributes[attribute];
      } else {
        submittedAttributes[attribute] = latestAttributes[attribute];
      }
    }
  }

  for (const attribute of ["jwks.string", "use.jwks.string"]) {
    if (isEqual(submittedAtClick[attribute], latestAttributes[attribute])) {
      continue;
    }
    if (latestAttributes[attribute] === undefined) {
      delete submittedAttributes[attribute];
    } else {
      submittedAttributes[attribute] = latestAttributes[attribute];
    }
  }
};

export type SaveOptions = {
  confirmed?: boolean;
  messageKey?: string;
  formValues?: Record<string, string>;
  submission?: SaveSubmission;
};

export type FormFields = Omit<
  ClientRepresentation,
  "authorizationSettings" | "resources"
> & { customAttributes?: KeyValueType[] };

type SaveSubmission = {
  formValuesAtSubmission: FormFields;
  submittedFormValues: FormFields;
  clientAtSubmission: ClientRepresentation | undefined;
};

const clientMutationQueues = new Map<string, Promise<void>>();

const runQueuedClientOperation = async <T,>(
  realm: string,
  clientId: string,
  mutation: () => Promise<T>,
) => {
  const queueKey = JSON.stringify([realm, clientId]);
  const previousMutation =
    clientMutationQueues.get(queueKey) ?? Promise.resolve();
  let releaseMutation!: () => void;
  const currentMutation = new Promise<void>((resolve) => {
    releaseMutation = resolve;
  });
  clientMutationQueues.set(queueKey, currentMutation);

  await previousMutation;
  try {
    return await mutation();
  } finally {
    releaseMutation();
    if (clientMutationQueues.get(queueKey) === currentMutation) {
      clientMutationQueues.delete(queueKey);
    }
  }
};

export default function ClientDetails() {
  const { realm } = useRealm();
  const { clientId } = useParams<ClientParams>();

  return <ClientDetailsForm key={`${realm}:${clientId}`} />;
}

function ClientDetailsForm() {
  const { adminClient } = useAdminClient();

  const { t } = useTranslation();
  const { addAlert, addError } = useAlerts();
  const { realm, realmRepresentation } = useRealm();
  const { hasAccess } = useAccess();
  const isFeatureEnabled = useIsFeatureEnabled();

  const hasManageAuthorization = hasAccess("manage-authorization");
  const hasViewAuthorization = hasAccess("view-authorization");
  const hasManageClients = hasAccess("manage-clients");
  const hasViewClients = hasAccess("view-clients");
  const hasViewUsers = hasAccess("view-users");
  const permissionsEnabled =
    isFeatureEnabled(Feature.AdminFineGrainedAuthz) &&
    (hasManageAuthorization || hasViewAuthorization);

  const navigate = useNavigate();

  const [downloadDialogOpen, toggleDownloadDialogOpen] = useToggle();
  const [pendingSave, setPendingSave] = useState<SaveSubmission>();
  const closeAuthenticatorDialog = () => {
    setPendingSave(undefined);
  };

  const form = useForm<FormFields>();
  const { clientId } = useParams<ClientParams>();
  const [key, setKey] = useState(0);
  const refresh = () => setKey(key + 1);

  const isAdminPermissionsClient = useIsAdminPermissionsClient(clientId);

  const clientAuthenticatorType = useWatch({
    control: form.control,
    name: "clientAuthenticatorType",
    defaultValue: "client-secret",
  });

  const ssfEnabled = useWatch({
    control: form.control,
    name: convertAttributeNameToForm<FormFields>("attributes.ssf.enabled"),
  });

  const ssfAllowEmitEvents = useWatch({
    control: form.control,
    name: convertAttributeNameToForm<FormFields>(
      "attributes.ssf.allowEmitEvents",
    ),
  });
  const showSsfEmitEventsTab = ssfAllowEmitEvents?.toString() === "true";

  // Gate every SSF surface on three conditions: server feature flag,
  // realm-level transmitter toggle, and per-client opt-in. Missing any
  // one means SSF endpoints aren't available — surfacing the tab would
  // crash on the first API call (the original bug from the review).
  const isSsfFeatureEnabled = isFeatureEnabled(Feature.Ssf);
  const isSsfRealmEnabled =
    realmRepresentation.attributes?.["ssf.transmitterEnabled"] === "true";
  const showSsfTab =
    isSsfFeatureEnabled &&
    isSsfRealmEnabled &&
    ssfEnabled?.toString() === "true";

  const [client, setClient] = useState<ClientRepresentation>();
  const clientRef = useRef(client);
  const isMounted = useRef(true);

  useEffect(() => {
    isMounted.current = true;
    return () => {
      isMounted.current = false;
    };
  }, []);

  const updateClient = (
    update:
      | ClientRepresentation
      | ((
          current: ClientRepresentation | undefined,
        ) => ClientRepresentation | undefined),
  ) => {
    const updatedClient =
      typeof update === "function" ? update(clientRef.current) : update;
    clientRef.current = updatedClient;
    if (isMounted.current) {
      setClient(updatedClient);
    }
  };

  const runClientMutation = <T,>(mutation: () => Promise<T>) =>
    runQueuedClientOperation(realm, clientId, mutation);

  const loader = async () => {
    const roles = await adminClient.clients.listRoles({ id: clientId });
    return sortBy(roles, (role) => role.name?.toUpperCase());
  };

  const tab = (tab: ClientTab) =>
    toClient({
      realm,
      clientId,
      tab,
    });

  const settingsTab = useRoutableTab(tab("settings"));
  const keysTab = useRoutableTab(tab("keys"));
  const credentialsTab = useRoutableTab(tab("credentials"));
  const rolesTab = useRoutableTab(tab("roles"));
  const clientScopesTab = useRoutableTab(tab("clientScopes"));
  const authorizationTab = useRoutableTab(tab("authorization"));
  const serviceAccountTab = useRoutableTab(tab("serviceAccount"));
  const sessionsTab = useRoutableTab(tab("sessions"));
  const permissionsTab = useRoutableTab(tab("permissions"));
  const advancedTab = useRoutableTab(tab("advanced"));
  const attributesTab = useRoutableTab(tab("attributes"));
  const ssfTab = useRoutableTab(tab("ssf"));
  const eventsTab = useRoutableTab(tab("events"));

  const [activeEventsTab, setActiveEventsTab] = useState("userEvents");

  const clientScopesTabRoute = (tab: ClientScopesTab) =>
    toClientScopesTab({
      realm,
      clientId,
      tab,
    });

  const clientScopesSetupTab = useRoutableTab(clientScopesTabRoute("setup"));
  const clientScopesEvaluateTab = useRoutableTab(
    clientScopesTabRoute("evaluate"),
  );

  const ssfTabRoute = (tab: SsfClientTab) =>
    toSsfClientTab({
      realm,
      clientId,
      tab,
    });
  const ssfReceiverTab = useRoutableTab(ssfTabRoute("receiver"));
  const ssfStreamTab = useRoutableTab(ssfTabRoute("stream"));
  const ssfSubjectsTab = useRoutableTab(ssfTabRoute("subjects"));
  const ssfEventSearchTab = useRoutableTab(ssfTabRoute("event-search"));
  const ssfEmitEventsTab = useRoutableTab(ssfTabRoute("emit-events"));

  const authorizationTabRoute = (tab: AuthorizationTab) =>
    toAuthorizationTab({
      realm,
      clientId,
      tab,
    });

  const authorizationSettingsTab = useRoutableTab(
    authorizationTabRoute("settings"),
  );
  const authorizationResourcesTab = useRoutableTab(
    authorizationTabRoute("resources"),
  );
  const authorizationScopesTab = useRoutableTab(
    authorizationTabRoute("scopes"),
  );
  const authorizationPoliciesTab = useRoutableTab(
    authorizationTabRoute("policies"),
  );
  const authorizationPermissionsTab = useRoutableTab(
    authorizationTabRoute("permissions"),
  );
  const authorizationEvaluateTab = useRoutableTab(
    authorizationTabRoute("evaluate"),
  );
  const authorizationExportTab = useRoutableTab(
    authorizationTabRoute("export"),
  );

  const [toggleDeleteDialog, DeleteConfirm] = useConfirmDialog({
    titleKey: "clientDeleteConfirmTitle",
    messageKey: "clientDeleteConfirm",
    continueButtonLabel: "delete",
    continueButtonVariant: ButtonVariant.danger,
    onConfirm: async () => {
      try {
        await adminClient.clients.del({ id: clientId });
        addAlert(t("clientDeletedSuccess"), AlertVariant.success);
        void navigate(toClients({ realm }));
      } catch (error) {
        addError("clientDeleteError", error);
      }
    },
  });

  const setupForm = (client: ClientRepresentation) => {
    const { formClient, customAttributes } = toClientFormModel(client);
    convertToFormValues(formClient, form.setValue);
    form.setValue("customAttributes", customAttributes);
    if (client.attributes?.["acr.loa.map"]) {
      form.setValue(
        convertAttributeNameToForm("attributes.acr.loa.map"),
        // @ts-ignore
        Object.entries(JSON.parse(client.attributes["acr.loa.map"])).flatMap(
          ([key, value]) => ({ key, value }),
        ),
      );
    }
    // reset dirty as for reason it is not resetting
    form.reset(form.getValues(), { keepDirty: false });
  };

  const reapplyFormEdits = (
    formValuesAtSubmission: FormFields,
    currentFormValues: FormFields,
  ) => {
    Object.entries(currentFormValues).forEach(([name, value]) => {
      if (name === "attributes") {
        if (
          Array.isArray(value) ||
          Array.isArray(formValuesAtSubmission.attributes)
        ) {
          if (!isEqual(formValuesAtSubmission.attributes, value)) {
            form.setValue("attributes" as never, value as never, {
              shouldDirty: true,
            });
          }
          return;
        }
        const submittedAttributes = formValuesAtSubmission.attributes ?? {};
        const currentAttributes = value as Record<string, unknown> | undefined;
        if (!currentAttributes) {
          return;
        }
        Object.entries(currentAttributes).forEach(
          ([attributeName, attributeValue]) => {
            if (!isEqual(submittedAttributes[attributeName], attributeValue)) {
              form.setValue(
                `attributes.${attributeName}` as never,
                attributeValue as never,
                { shouldDirty: true },
              );
            }
          },
        );
      } else if (
        !isEqual(
          (formValuesAtSubmission as Record<string, unknown>)[name],
          value,
        )
      ) {
        form.setValue(name as never, value as never, { shouldDirty: true });
      }
    });
  };

  useFetch(
    () =>
      runQueuedClientOperation(realm, clientId, () =>
        adminClient.clients.findOne({ id: clientId, realm }),
      ),
    (fetchedClient) => {
      if (!fetchedClient) {
        throw new Error(t("notFound"));
      }
      updateClient(cloneDeep(fetchedClient));
      setupForm(fetchedClient);
    },
    [clientId, key],
  );

  const save = async (
    {
      confirmed = false,
      messageKey = "clientSaveSuccess",
      formValues,
      submission,
    }: SaveOptions = {
      confirmed: false,
      messageKey: "clientSaveSuccess",
    },
  ): Promise<boolean> => {
    const formValuesAtSubmission = cloneDeep(
      submission?.formValuesAtSubmission ?? form.getValues(),
    );
    const submittedFormValues = cloneDeep(formValuesAtSubmission);
    if (submission) {
      Object.assign(
        submittedFormValues,
        cloneDeep(submission.submittedFormValues),
      );
    }
    Object.entries(formValues ?? {}).forEach(([name, value]) => {
      set(submittedFormValues, name, value);
    });
    const clientAtSubmission = cloneDeep(
      submission?.clientAtSubmission ?? clientRef.current,
    );
    const formValidation = submission ? Promise.resolve(true) : form.trigger();

    return runClientMutation(async () => {
      if (!(await formValidation)) {
        return false;
      }

      const currentClient = clientRef.current;
      if (!currentClient) {
        return false;
      }

      const { customAttributes = [], ...submittedClientValues } =
        submittedFormValues;
      const violations = validateCustomAttributes(
        customAttributes,
        currentClient.attributes,
      );
      if (violations.length > 0) {
        toCustomAttributeFieldErrors(violations).forEach(
          ({ name, messageKey }) =>
            form.setError(name, { type: "manual", message: t(messageKey) }),
        );
        addAlert(t("customAttributesInvalid"), AlertVariant.danger);
        return false;
      }

      if (
        !clientRef.current?.publicClient &&
        clientRef.current?.clientAuthenticatorType !==
          submittedFormValues.clientAuthenticatorType &&
        !confirmed
      ) {
        setPendingSave({
          formValuesAtSubmission,
          submittedFormValues,
          clientAtSubmission,
        });
        return false;
      }

      const values = convertFormValuesToObject(submittedClientValues);

      const submittedClient =
        convertFormValuesToObject<ClientRepresentation>(values);

      if (submittedClient.attributes?.["acr.loa.map"]) {
        submittedClient.attributes["acr.loa.map"] = JSON.stringify(
          Object.fromEntries(
            (submittedClient.attributes["acr.loa.map"] as KeyValueType[])
              .filter(({ key }) => key !== "")
              .map(({ key, value }) => [key, value]),
          ),
        );
      }

      try {
        const newClient = toClientToSave(
          currentClient,
          submittedClient,
          customAttributes,
        );
        reconcileCertificateAttributes(
          newClient,
          clientAtSubmission,
          clientRef.current,
        );

        newClient.clientId = newClient.clientId?.trim();

        const settingsAttributes = { ...newClient.attributes };
        for (const prefix of [
          "jwt.credential",
          "saml.signing",
          "saml.encryption",
        ]) {
          for (const suffix of ["certificate", "public.key", "kid"]) {
            delete settingsAttributes[`${prefix}.${suffix}`];
          }
        }
        delete settingsAttributes["jwks.string"];
        delete settingsAttributes["use.jwks.string"];
        await adminClient.clients.update(
          { id: clientId, realm },
          { ...newClient, attributes: settingsAttributes },
        );
        if (!isMounted.current) {
          return false;
        }
        const currentFormValues = cloneDeep(form.getValues());
        const savedClient = toSavedClient(newClient);
        setupForm(savedClient);
        reapplyFormEdits(formValuesAtSubmission, currentFormValues);
        setPendingSave(undefined);
        updateClient(savedClient);
        addAlert(t(messageKey), AlertVariant.success);
        return true;
      } catch (error) {
        setPendingSave(undefined);
        if (!isMounted.current) {
          return false;
        }
        addError("clientSaveError", error);
        return false;
      }
    });
  };

  if (!client) {
    return <KeycloakSpinner />;
  }

  return (
    <>
      <ConfirmDialogModal
        continueButtonLabel="yes"
        cancelButtonLabel="no"
        titleKey={t("changeAuthenticatorConfirmTitle", {
          clientAuthenticatorType:
            pendingSave?.submittedFormValues.clientAuthenticatorType ??
            clientAuthenticatorType,
        })}
        open={pendingSave !== undefined}
        toggleDialog={closeAuthenticatorDialog}
        onConfirm={() => {
          const submission = pendingSave;
          setPendingSave(undefined);
          return save({ confirmed: true, submission });
        }}
        onCancel={() => setPendingSave(undefined)}
      >
        <>
          {t("changeAuthenticatorConfirm", {
            clientAuthenticatorType:
              pendingSave?.submittedFormValues.clientAuthenticatorType ??
              clientAuthenticatorType,
          })}
        </>
      </ConfirmDialogModal>
      <DeleteConfirm />
      {downloadDialogOpen && (
        <DownloadDialog
          id={client.id!}
          protocol={client.protocol}
          open
          toggleDialog={toggleDownloadDialogOpen}
        />
      )}
      <Controller
        name="enabled"
        control={form.control}
        defaultValue={true}
        render={({ field }) => (
          <ClientDetailHeader
            value={field.value}
            onChange={field.onChange}
            client={client}
            save={save}
            toggleDeleteDialog={toggleDeleteDialog}
            toggleDownloadDialog={toggleDownloadDialogOpen}
          />
        )}
      />
      <AdminPageContent>
        <FormProvider {...form}>
          <RoutableTabs
            data-testid="client-tabs"
            aria-label="client-tabs"
            mountOnEnter
          >
            <Tab
              id="settings"
              data-testid="clientSettingsTab"
              title={<TabTitleText>{t("settings")}</TabTitleText>}
              {...settingsTab}
            >
              <ClientSettings
                client={client}
                save={() => save()}
                reset={() => setupForm(client)}
              />
            </Tab>
            {((!client.publicClient && !isRealmClient(client)) ||
              client.protocol === "saml") && (
              <Tab
                id="keys"
                data-testid="keysTab"
                title={<TabTitleText>{t("keys")}</TabTitleText>}
                {...keysTab}
              >
                {client.protocol === "openid-connect" && (
                  <Keys
                    clientId={clientId}
                    realm={realm}
                    save={save}
                    refresh={refresh}
                    runClientMutation={runClientMutation}
                    updateClientCredentialInfo={(attributePrefix, info) => {
                      updateClient((current) => {
                        if (!current) {
                          return current;
                        }
                        const attributes = { ...current.attributes };
                        for (const [suffix, value] of [
                          ["certificate", info.certificate],
                          ["public.key", info.publicKey],
                          ["kid", info.kid],
                        ] as const) {
                          const name = `${attributePrefix}.${suffix}`;
                          if (value === undefined) {
                            delete attributes[name];
                          } else {
                            attributes[name] = value;
                          }
                        }
                        if (info.jwks === undefined) {
                          delete attributes["jwks.string"];
                          delete attributes["use.jwks.string"];
                        } else {
                          attributes["jwks.string"] = info.jwks;
                          attributes["use.jwks.string"] = "true";
                        }
                        return { ...current, attributes };
                      });
                    }}
                    hasConfigureAccess={client.access?.configure}
                  />
                )}
                {client.protocol === "saml" && (
                  <SamlKeys
                    clientId={clientId}
                    realm={realm}
                    save={() => save()}
                    saveWithValues={save}
                    runClientMutation={runClientMutation}
                    hasConfigureAccess={client.access?.configure}
                    updateClientCertificateAttribute={(
                      attributePrefix,
                      certificate,
                    ) => {
                      updateClient((current) => {
                        if (!current) {
                          return current;
                        }
                        const attributes = { ...current.attributes };
                        attributes[`${attributePrefix}.certificate`] =
                          certificate;
                        delete attributes[`${attributePrefix}.public.key`];
                        delete attributes[`${attributePrefix}.kid`];
                        return { ...current, attributes };
                      });
                    }}
                  />
                )}
              </Tab>
            )}
            {!client.publicClient &&
              !isRealmClient(client) &&
              (hasViewClients ||
                client.access?.configure ||
                client.access?.view) && (
                <Tab
                  id="credentials"
                  title={<TabTitleText>{t("credentials")}</TabTitleText>}
                  {...credentialsTab}
                >
                  <Credentials
                    key={key}
                    client={client}
                    save={save}
                    refresh={refresh}
                  />
                </Tab>
              )}
            <Tab
              id="roles"
              data-testid="rolesTab"
              title={<TabTitleText>{t("roles")}</TabTitleText>}
              {...rolesTab}
            >
              <RolesList
                loader={loader}
                paginated={false}
                messageBundle="client"
                toCreate={toCreateRole({ realm, clientId: client.id! })}
                toDetail={(roleId) =>
                  toClientRole({
                    realm,
                    clientId: client.id!,
                    id: roleId,
                    tab: "details",
                  })
                }
                isReadOnly={!(hasManageClients || client.access?.configure)}
              />
            </Tab>
            {!isRealmClient(client) && !client.bearerOnly && (
              <Tab
                id="clientScopes"
                data-testid="clientScopesTab"
                title={<TabTitleText>{t("clientScopes")}</TabTitleText>}
                {...clientScopesTab}
              >
                <RoutableTabs
                  defaultLocation={toClientScopesTab({
                    realm,
                    clientId,
                    tab: "setup",
                  })}
                  mountOnEnter
                  unmountOnExit
                >
                  <Tab
                    id="setup"
                    data-testid="clientScopesSetupTab"
                    title={<TabTitleText>{t("setup")}</TabTitleText>}
                    {...clientScopesSetupTab}
                  >
                    <ClientScopes
                      clientName={client.clientId!}
                      clientId={clientId}
                      protocol={client!.protocol!}
                      fineGrainedAccess={client!.access?.manage}
                    />
                  </Tab>
                  <Tab
                    id="evaluate"
                    data-testid="clientScopesEvaluateTab"
                    title={<TabTitleText>{t("evaluate")}</TabTitleText>}
                    {...clientScopesEvaluateTab}
                  >
                    <EvaluateScopes
                      clientId={clientId}
                      protocol={client!.protocol!}
                    />
                  </Tab>
                </RoutableTabs>
              </Tab>
            )}
            {client!.authorizationServicesEnabled &&
              !isAdminPermissionsClient &&
              (hasManageAuthorization || hasViewAuthorization) && (
                <Tab
                  id="authorization"
                  data-testid="authorizationTab"
                  title={<TabTitleText>{t("authorization")}</TabTitleText>}
                  {...authorizationTab}
                >
                  <RoutableTabs
                    mountOnEnter
                    unmountOnExit
                    defaultLocation={toAuthorizationTab({
                      realm,
                      clientId,
                      tab: "settings",
                    })}
                  >
                    <Tab
                      id="settings"
                      data-testid="authorizationSettings"
                      title={<TabTitleText>{t("settings")}</TabTitleText>}
                      {...authorizationSettingsTab}
                    >
                      <AuthorizationSettings clientId={clientId} />
                    </Tab>
                    <Tab
                      id="resources"
                      data-testid="authorizationResources"
                      title={<TabTitleText>{t("resources")}</TabTitleText>}
                      {...authorizationResourcesTab}
                    >
                      <AuthorizationResources
                        clientId={clientId}
                        isDisabled={!hasManageAuthorization}
                      />
                    </Tab>
                    <Tab
                      id="scopes"
                      data-testid="authorizationScopes"
                      title={<TabTitleText>{t("scopes")}</TabTitleText>}
                      {...authorizationScopesTab}
                    >
                      <AuthorizationScopes
                        clientId={clientId}
                        isDisabled={!hasManageAuthorization}
                      />
                    </Tab>
                    <Tab
                      id="policies"
                      data-testid="authorizationPolicies"
                      title={<TabTitleText>{t("policies")}</TabTitleText>}
                      {...authorizationPoliciesTab}
                    >
                      <AuthorizationPolicies
                        clientId={clientId}
                        isDisabled={!hasManageAuthorization}
                      />
                    </Tab>
                    <Tab
                      id="permissions"
                      data-testid="authorizationPermissions"
                      title={<TabTitleText>{t("permissions")}</TabTitleText>}
                      {...authorizationPermissionsTab}
                    >
                      <AuthorizationPermissions
                        clientId={clientId}
                        isDisabled={!hasManageAuthorization}
                      />
                    </Tab>
                    {hasViewUsers && (
                      <Tab
                        id="evaluate"
                        data-testid="authorizationEvaluate"
                        title={<TabTitleText>{t("evaluate")}</TabTitleText>}
                        {...authorizationEvaluateTab}
                      >
                        <AuthorizationEvaluate client={client} save={save} />
                      </Tab>
                    )}
                    {hasAccess("manage-authorization") && (
                      <Tab
                        id="export"
                        data-testid="authorizationExport"
                        title={<TabTitleText>{t("export")}</TabTitleText>}
                        {...authorizationExportTab}
                      >
                        <AuthorizationExport />
                      </Tab>
                    )}
                  </RoutableTabs>
                </Tab>
              )}
            {client!.serviceAccountsEnabled && hasViewUsers && (
              <Tab
                id="serviceAccount"
                data-testid="serviceAccountTab"
                title={<TabTitleText>{t("serviceAccount")}</TabTitleText>}
                {...serviceAccountTab}
              >
                <ServiceAccount client={client} />
              </Tab>
            )}
            <Tab
              id="sessions"
              data-testid="sessionsTab"
              title={<TabTitleText>{t("sessions")}</TabTitleText>}
              {...sessionsTab}
            >
              <ClientSessions client={client} />
            </Tab>
            {permissionsEnabled &&
              (hasManageClients || client.access?.manage) && (
                <Tab
                  id="permissions"
                  data-testid="permissionsTab"
                  title={<TabTitleText>{t("permissions")}</TabTitleText>}
                  {...permissionsTab}
                >
                  <PermissionsTab id={client.id!} type="clients" />
                </Tab>
              )}
            <Tab
              id="advanced"
              data-testid="advancedTab"
              title={<TabTitleText>{t("advanced")}</TabTitleText>}
              {...advancedTab}
            >
              <AdvancedTab save={save} client={client} />
            </Tab>
            {!isRealmClient(client) && (
              <Tab
                id="attributes"
                data-testid="attributesTab"
                title={<TabTitleText>{t("attributes")}</TabTitleText>}
                {...attributesTab}
              >
                <ClientAttributesTab
                  save={save}
                  reset={() => setupForm(client)}
                  isReadOnly={!(hasManageClients || client.access?.configure)}
                />
              </Tab>
            )}
            {client.protocol === "openid-connect" &&
              !client.publicClient &&
              showSsfTab && (
                <Tab
                  id="ssf"
                  data-testid="ssfTab"
                  title={<TabTitleText>{t("ssf")}</TabTitleText>}
                  {...ssfTab}
                >
                  <RoutableTabs
                    defaultLocation={ssfTabRoute("receiver")}
                    mountOnEnter
                    unmountOnExit
                  >
                    <Tab
                      id="ssfReceiverTab"
                      data-testid="ssfReceiverTab"
                      title={<TabTitleText>{t("ssfTabReceiver")}</TabTitleText>}
                      {...ssfReceiverTab}
                    >
                      <SsfTab
                        save={save}
                        client={client}
                        activeTab="receiver"
                      />
                    </Tab>
                    <Tab
                      id="ssfStreamTab"
                      data-testid="ssfStreamTab"
                      title={<TabTitleText>{t("ssfTabStream")}</TabTitleText>}
                      {...ssfStreamTab}
                    >
                      <SsfTab save={save} client={client} activeTab="stream" />
                    </Tab>
                    <Tab
                      id="ssfSubjectsTab"
                      data-testid="ssfSubjectsTab"
                      title={<TabTitleText>{t("ssfTabSubjects")}</TabTitleText>}
                      {...ssfSubjectsTab}
                    >
                      <SsfTab
                        save={save}
                        client={client}
                        activeTab="subjects"
                      />
                    </Tab>
                    <Tab
                      id="ssfEventSearchTab"
                      data-testid="ssfEventSearchTab"
                      title={
                        <TabTitleText>{t("ssfTabEventSearch")}</TabTitleText>
                      }
                      {...ssfEventSearchTab}
                    >
                      <SsfTab
                        save={save}
                        client={client}
                        activeTab="event-search"
                      />
                    </Tab>
                    {showSsfEmitEventsTab && (
                      <Tab
                        id="ssfEmitEventsTab"
                        data-testid="ssfEmitEventsTab"
                        title={
                          <TabTitleText>{t("ssfTabEmitEvents")}</TabTitleText>
                        }
                        {...ssfEmitEventsTab}
                      >
                        <SsfTab
                          save={save}
                          client={client}
                          activeTab="emit-events"
                        />
                      </Tab>
                    )}
                  </RoutableTabs>
                </Tab>
              )}
            {hasAccess("view-events") && (
              <Tab
                data-testid="events-tab"
                title={<TabTitleText>{t("events")}</TabTitleText>}
                {...eventsTab}
              >
                <AdminTabs
                  activeKey={activeEventsTab}
                  onSelect={(_, key) => setActiveEventsTab(key as string)}
                >
                  <Tab
                    eventKey="userEvents"
                    title={<TabTitleText>{t("userEvents")}</TabTitleText>}
                  >
                    <UserEvents client={client.clientId} />
                  </Tab>
                  <Tab
                    eventKey="adminEvents"
                    title={<TabTitleText>{t("adminEvents")}</TabTitleText>}
                  >
                    <AdminEvents resourcePath={`clients/${client.id}`} />
                  </Tab>
                </AdminTabs>
              </Tab>
            )}
          </RoutableTabs>
        </FormProvider>
      </AdminPageContent>
    </>
  );
}
