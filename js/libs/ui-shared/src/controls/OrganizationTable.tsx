import OrganizationRepresentation from "@keycloak/keycloak-admin-client/lib/defs/organizationRepresentation";
import { Label, LabelGroup, Badge } from "@patternfly/react-core";

import { TableText, cellWidth } from "@patternfly/react-table";
import {
  FunctionComponent,
  PropsWithChildren,
  ReactElement,
  ReactNode,
} from "react";
import { useTranslation } from "react-i18next";
import type { Action, LoaderFunction } from "./table/KeycloakDataTable";
import { KeycloakDataTable } from "./table/KeycloakDataTable";

type OrgDetailLinkProps = {
  link: FunctionComponent<
    PropsWithChildren<{ organization: OrganizationRepresentation }>
  >;
  organization: OrganizationRepresentation;
};

const OrgDetailLink = ({ link, organization }: OrgDetailLinkProps) => {
  const { t } = useTranslation();
  const Component = link;
  return (
    <TableText wrapModifier="truncate">
      <Component organization={organization}>
        {organization.name}
        {!organization.enabled && (
          <Badge
            key={`${organization.id}-disabled`}
            isRead
            className="pf-v6-u-ml-sm"
          >
            {t("disabled")}
          </Badge>
        )}
      </Component>
    </TableText>
  );
};

const Domains = (org: OrganizationRepresentation) => {
  const { t } = useTranslation();
  return (
    <LabelGroup
      numLabels={2}
      expandedText={t("hide")}
      collapsedText={t("showRemaining")}
    >
      {org.domains?.map((dn) => {
        const name = typeof dn === "string" ? dn : dn.name;
        return (
          <Label variant="outline" key={name}>
            {name}
          </Label>
        );
      })}
    </LabelGroup>
  );
};

export type OrganizationTableProps = PropsWithChildren & {
  loader:
    | LoaderFunction<OrganizationRepresentation>
    | OrganizationRepresentation[];
  link: FunctionComponent<
    PropsWithChildren<{ organization: OrganizationRepresentation }>
  >;
  toolbarItem?: ReactNode;
  compactToolbar?: boolean;
  isPaginated?: boolean;
  isSearching?: boolean;
  searchPlaceholderKey?: string;
  onSelect?: (orgs: OrganizationRepresentation[]) => void;
  onDelete?: (org: OrganizationRepresentation) => void;
  deleteLabel?: string;
  actions?: Action<OrganizationRepresentation>[];
  /** When set, adds a membership type column using this cell renderer. */
  membershipTypeRenderer?: (
    org: OrganizationRepresentation & { membershipType?: string },
  ) => ReactElement | string;
};

export const OrganizationTable = ({
  loader,
  toolbarItem,
  compactToolbar,
  isPaginated = false,
  isSearching = false,
  searchPlaceholderKey,
  onSelect,
  onDelete,
  deleteLabel = "delete",
  link,
  children,
  actions,
  membershipTypeRenderer,
}: OrganizationTableProps) => {
  const { t } = useTranslation();

  return (
    <KeycloakDataTable
      loader={loader}
      isPaginated={isPaginated}
      isSearching={isSearching}
      ariaLabelKey="organizationList"
      searchPlaceholderKey={searchPlaceholderKey}
      searchBy="name"
      toolbarItem={toolbarItem}
      compactToolbar={compactToolbar}
      onSelect={onSelect}
      canSelectAll={onSelect !== undefined}
      actions={[
        ...(onDelete ? [{ title: t(deleteLabel), onRowClick: onDelete }] : []),
        ...(actions ?? []),
      ]}
      columns={[
        {
          name: "name",
          displayKey: "name",
          cellRenderer: (row) => (
            <OrgDetailLink link={link} organization={row} />
          ),
        },
        {
          name: "domains",
          displayKey: "domains",
          cellRenderer: Domains,
        },
        {
          name: "description",
          displayKey: "description",
        },
        ...(membershipTypeRenderer
          ? [
              {
                name: "membershipType",
                displayKey: "membershipType",
                transforms: [cellWidth(20)],
                cellRenderer: membershipTypeRenderer,
              },
            ]
          : []),
      ]}
      emptyState={children}
    />
  );
};
