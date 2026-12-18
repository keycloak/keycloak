import OrganizationDomainRepresentation from "@keycloak/keycloak-admin-client/lib/defs/organizationDomainRepresentation";
import OrganizationRepresentation from "@keycloak/keycloak-admin-client/lib/defs/organizationRepresentation";
import {
  FormErrorText,
  HelpItem,
  TextAreaControl,
  TextControl,
} from "@keycloak/keycloak-ui-shared";
import { FormGroup } from "@patternfly/react-core";
import { useEffect } from "react";
import { useFormContext, useWatch } from "react-hook-form";
import { useTranslation } from "react-i18next";
import { AttributeForm } from "../components/key-value-form/AttributeForm";
import { keyValueToArray } from "../components/key-value-form/key-value-convert";
import { MultiLineInput } from "../components/multi-line-input/MultiLineInput";

export type OrganizationFormType = AttributeForm &
  Omit<OrganizationRepresentation, "domains" | "attributes"> & {
    domains?: string[];
    serverDomains?: OrganizationDomainRepresentation[];
  };

export const convertToOrg = (
  org: OrganizationFormType,
): OrganizationRepresentation => {
  const { serverDomains, ...rest } = org;
  return {
    ...rest,
    domains: org.domains
      ? org.domains
          .filter((d) => d.trim() !== "")
          .map((d) => ({ name: d.trim(), verified: false }))
      : serverDomains,
    attributes: keyValueToArray(org.attributes),
  };
};

// Mirrors OrganizationsValidation on the server: an alias cannot contain ASCII
// spaces, control characters or backslashes, and "*" alone is reserved.
const ALIAS_INVALID_CHARS = /[\p{Cc} \\]/u;
const RESERVED_ALIAS = "*";

export const toAlias = (name: string): string =>
  name
    .trim()
    .replace(/\s+/g, "-")
    .replace(/[\p{Cc}\\]/gu, "");

export const isValidAlias = (alias: string): boolean =>
  alias !== RESERVED_ALIAS && !ALIAS_INVALID_CHARS.test(alias);

// An empty alias makes the server use the name as the alias, so the name is
// what gets validated then.
export const isAcceptedAlias = (
  alias: string | undefined,
  name: string | undefined,
): boolean => isValidAlias(alias || name || "");

type OrganizationFormProps = {
  readOnly?: boolean;
  showDomains?: boolean;
};

export const OrganizationForm = ({
  readOnly = false,
  showDomains = false,
}: OrganizationFormProps) => {
  const { t } = useTranslation();
  const {
    setValue,
    getValues,
    formState: { errors },
  } = useFormContext();
  const name = useWatch({ name: "name" });

  useEffect(() => {
    if (!readOnly) {
      setValue("alias", typeof name === "string" ? toAlias(name) : name, {
        shouldValidate: true,
      });
    }
  }, [name, readOnly]);

  return (
    <>
      <TextControl
        label={t("name")}
        name="name"
        rules={{ required: t("required") }}
      />
      <TextControl
        label={t("alias")}
        name="alias"
        labelIcon={t("organizationAliasHelp")}
        isDisabled={readOnly}
        rules={
          readOnly
            ? undefined
            : {
                validate: (value: string | undefined) =>
                  isAcceptedAlias(value, getValues("name")) ||
                  t("organizationAliasInvalid"),
              }
        }
      />
      {showDomains && (
        <FormGroup
          label={t("domain")}
          fieldId="domain"
          labelHelp={
            <HelpItem
              helpText={t("organizationDomainHelp")}
              fieldLabelId="domain"
            />
          }
        >
          <MultiLineInput
            id="domain"
            name="domains"
            aria-label={t("domain")}
            addButtonLabel="addDomain"
          />
          {errors["domains"]?.message && (
            <FormErrorText message={errors["domains"].message.toString()} />
          )}
        </FormGroup>
      )}
      <TextControl
        label={t("redirectUrl")}
        name="redirectUrl"
        labelIcon={t("organizationRedirectUrlHelp")}
      />
      <TextAreaControl name="description" label={t("description")} />
    </>
  );
};
