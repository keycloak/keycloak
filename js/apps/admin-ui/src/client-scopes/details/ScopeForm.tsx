import type ClientScopeRepresentation from "@keycloak/keycloak-admin-client/lib/defs/clientScopeRepresentation";
import type { KeyMetadataRepresentation } from "@keycloak/keycloak-admin-client/lib/defs/keyMetadataRepresentation";
import {
  ActionGroup,
  Alert,
  Button,
  Divider,
  FormHelperText,
  HelperText,
  HelperTextItem,
  Title,
} from "@patternfly/react-core";
import { useEffect, useMemo, useState } from "react";
import { FormProvider, useForm, useWatch } from "react-hook-form";
import { useTranslation } from "react-i18next";
import { Link } from "react-router-dom";
import {
  FormSubmitButton,
  SelectControl,
  TextAreaControl,
  TextControl,
  useFetch,
} from "@keycloak/keycloak-ui-shared";

import { TimeSelectorControl } from "../../components/time-selector/TimeSelectorControl";
import { toHumanFormat } from "../../components/time-selector/TimeSelector";
import { useAdminClient } from "../../admin-client";
import { getProtocolName } from "../../clients/utils";
import { DefaultSwitchControl } from "../../components/SwitchControl";
import {
  ClientScope,
  allClientScopeTypes,
  ClientScopeDefaultOptionalType,
} from "../../components/client-scope/ClientScopeTypes";
import { FormAccess } from "../../components/form/FormAccess";
import { useAccess } from "../../context/access/Access";
import { useRealm } from "../../context/realm-context/RealmContext";
import {
  useLoginProviders,
  useServerInfo,
} from "../../context/server-info/ServerInfoProvider";
import { convertAttributeNameToForm, convertToFormValues } from "../../util";
import useIsFeatureEnabled, { Feature } from "../../utils/useIsFeatureEnabled";
import { toClientScopes } from "../routes/ClientScopes";
import { removeEmptyOid4vcAttributes } from "./oid4vciAttributes";

const OID4VC_PROTOCOL = "oid4vc";
const VC_FORMAT_JWT_VC = "jwt_vc_json";
const VC_FORMAT_SD_JWT = "dc+sd-jwt";
const VC_FORMAT_MSO_MDOC = "mso_mdoc";
const VC_FORMAT_JWT_VC_TYP = "vc+jwt";
const VC_FORMAT_SD_JWT_TYP = "dc+sd-jwt";
const VC_EXPIRY_DEFAULT_SECONDS = 31536000; // 1 year (matches VC_EXPIRY_IN_SECONDS_DEFAULT)
const VC_REFRESH_INTERVAL_DEFAULT_SECONDS = 604800; // 7 days (matches VC_REFRESH_INTERVAL_IN_SECONDS_DEFAULT)
const VC_REFRESH_IDLE_TIMEOUT_DEFAULT_SECONDS = 2592000; // 30 days (matches VC_REFRESH_IDLE_TIMEOUT_IN_SECONDS_DEFAULT)
const VC_FORMAT_OPTIONS = [
  {
    key: VC_FORMAT_SD_JWT,
    value: `SD-JWT VC (${VC_FORMAT_SD_JWT})`,
  },
  {
    key: VC_FORMAT_JWT_VC,
    value: `JWT VC (${VC_FORMAT_JWT_VC})`,
  },
  {
    key: VC_FORMAT_MSO_MDOC,
    value: `ISO mDoc (${VC_FORMAT_MSO_MDOC})`,
  },
] as const;

// Allowed values for OID4VCI cryptographic binding methods and proof types.
// Keep these in sync with server-side support in CredentialScopeModel / ProofType.
const ALLOWED_CRYPTO_BINDING_METHODS_JSON = ["jwk"] as const;
const ALLOWED_CRYPTO_BINDING_METHODS_MDOC = ["cose_key"] as const;
const ALLOWED_PROOF_TYPES = ["jwt", "attestation"] as const;

// Validation function for comma-separated lists
const validateCommaSeparatedList = (value: string | undefined) => {
  if (!value || value.trim() === "") {
    return true;
  }
  if (value.includes(", ") || value.includes(" ,")) {
    return "Comma-separated list must not contain spaces around commas";
  }
  const entries = value.split(",");
  const hasEmptyEntries = entries.some((entry) => entry.trim() === "");
  if (hasEmptyEntries) {
    return "Comma-separated list contains empty entries";
  }
  return true;
};

type ScopeFormProps = {
  clientScope?: ClientScopeRepresentation;
  save: (clientScope: ClientScopeDefaultOptionalType) => void;
};

export const ScopeForm = ({ clientScope, save }: ScopeFormProps) => {
  const { t, i18n } = useTranslation();
  const { adminClient } = useAdminClient();
  const form = useForm<ClientScopeDefaultOptionalType>({ mode: "onChange" });
  const { control, handleSubmit, setValue, trigger, formState } = form;
  const { isDirty, isValid } = formState;
  const { realm, realmRepresentation } = useRealm();

  const providers = useLoginProviders();
  const serverInfo = useServerInfo();
  const isFeatureEnabled = useIsFeatureEnabled();
  const isParameterizedScopesEnabled = isFeatureEnabled(
    Feature.ParameterizedScopes,
  );

  // Get available hash algorithms from server info
  const hashAlgorithms = serverInfo.providers?.hash.providers
    ? Object.keys(serverInfo.providers.hash.providers).map((alg) =>
        alg.toLowerCase(),
      )
    : [];

  // Get available asymmetric signature algorithms from server info
  const asymmetricAlgorithms = useMemo(
    () => serverInfo.cryptoInfo?.clientSignatureAsymmetricAlgorithms ?? [],
    [serverInfo],
  );

  const asymmetricSigAlgOptions = useMemo(() => {
    const mappedOptions = asymmetricAlgorithms.map((alg) => ({
      key: alg,
      value: alg,
    }));

    return [{ key: "", value: t("useDefaultAlg") }, ...mappedOptions];
  }, [asymmetricAlgorithms, t]);

  // Fetch realm keys for signing_key_id dropdown
  const [realmKeys, setRealmKeys] = useState<KeyMetadataRepresentation[]>([]);

  useFetch(
    async () => {
      const keysMetadata = await adminClient.realms.getKeys({ realm });
      return keysMetadata.keys || [];
    },
    setRealmKeys,
    [],
  );

  // Prepare key options for SelectControl
  // Filter only active keys suitable for signing credentials AND using asymmetric algorithms
  const keyOptions = useMemo(() => {
    const options = [{ key: "", value: t("useDefaultKey") }];
    if (realmKeys.length > 0) {
      const keyOptions = realmKeys
        .filter(
          (key) =>
            key.kid &&
            key.status === "ACTIVE" &&
            key.algorithm &&
            asymmetricAlgorithms.includes(key.algorithm),
        )
        .map((key) => ({
          key: key.kid!,
          value: `${key.kid} (${key.algorithm})`,
        }));
      options.push(...keyOptions);
    }
    return options;
  }, [realmKeys, asymmetricAlgorithms, t]);

  const displayOnConsentScreen: string = useWatch({
    control,
    name: convertAttributeNameToForm("attributes.display.on.consent.screen"),
    defaultValue:
      clientScope?.attributes?.["display.on.consent.screen"] ?? "true",
  });

  const parameterizedScope = useWatch({
    control,
    name: convertAttributeNameToForm<ClientScopeDefaultOptionalType>(
      "attributes.is.parameterized.scope",
    ),
    defaultValue: "false",
  });

  const parameterTypeFieldName =
    convertAttributeNameToForm<ClientScopeDefaultOptionalType>(
      "attributes.parameterized.scope.type",
    );

  const parameterType: string = useWatch({
    control,
    name: parameterTypeFieldName,
    defaultValue:
      clientScope?.attributes?.["parameterized.scope.type"] ?? "string",
  });

  const scopeName = useWatch({ control, name: "name", defaultValue: "" }) ?? "";

  const isParameterized =
    isParameterizedScopesEnabled && parameterizedScope === "true";
  const isParameterizedScopeWithFeatureDisabled =
    !isParameterizedScopesEnabled &&
    clientScope?.attributes?.["is.parameterized.scope"] === "true";
  const { hasAccess } = useAccess();
  const canManageRealm = hasAccess("manage-realm");
  const scopeTypeOptions = allClientScopeTypes.filter((key) => {
    if (isParameterized && key === "default") return false;
    if (!canManageRealm && !clientScope) return key === "none";
    return true;
  });

  const selectedProtocol = useWatch({
    control,
    name: "protocol",
  });
  const vcFormatFieldName =
    convertAttributeNameToForm<ClientScopeDefaultOptionalType>(
      "attributes.vc.format",
    );
  const cryptoBindingMethodsFieldName =
    convertAttributeNameToForm<ClientScopeDefaultOptionalType>(
      "attributes.vc.cryptographic_binding_methods_supported",
    );
  const expiryFieldName =
    convertAttributeNameToForm<ClientScopeDefaultOptionalType>(
      "attributes.vc.expiry_in_seconds",
    );
  const refreshIntervalFieldName =
    convertAttributeNameToForm<ClientScopeDefaultOptionalType>(
      "attributes.vc.refresh_interval_in_seconds",
    );
  const refreshIdleTimeoutFieldName =
    convertAttributeNameToForm<ClientScopeDefaultOptionalType>(
      "attributes.vc.refresh_idle_timeout_in_seconds",
    );

  const credentialLifetime = useWatch({ control, name: expiryFieldName });
  const credentialRefreshInterval = useWatch({
    control,
    name: refreshIntervalFieldName,
  });

  // The refresh interval and idle timeout rules read other fields' values, so
  // re-validate them whenever the lifetime or the interval changes.
  useEffect(() => {
    void trigger([refreshIntervalFieldName, refreshIdleTimeoutFieldName]);
  }, [
    credentialLifetime,
    credentialRefreshInterval,
    refreshIntervalFieldName,
    refreshIdleTimeoutFieldName,
    trigger,
  ]);

  const selectedFormat = useWatch({
    control,
    name: vcFormatFieldName,
    defaultValue: clientScope?.attributes?.["vc.format"] ?? VC_FORMAT_SD_JWT,
  });
  const selectedTokenJwsType = useWatch({
    control,
    name: convertAttributeNameToForm<ClientScopeDefaultOptionalType>(
      "attributes.vc.credential_build_config.token_jws_type",
    ),
    defaultValue:
      clientScope?.attributes?.["vc.credential_build_config.token_jws_type"] ??
      "",
  });

  const isOid4vcProtocol = selectedProtocol === OID4VC_PROTOCOL;
  const isOid4vcEnabled =
    isFeatureEnabled(Feature.OpenId4VCI) &&
    realmRepresentation.verifiableCredentialsEnabled;
  const isMdocEnabled = isFeatureEnabled(Feature.OpenId4VCIMdoc);
  const allowedCryptoBindingMethods: readonly string[] =
    selectedFormat === VC_FORMAT_MSO_MDOC
      ? ALLOWED_CRYPTO_BINDING_METHODS_MDOC
      : ALLOWED_CRYPTO_BINDING_METHODS_JSON;
  const allowedCryptoBindingMethodsText =
    allowedCryptoBindingMethods.join(", ");
  const credentialBuilderProviders = useMemo(
    () => serverInfo.providers?.["credentialBuilder"]?.providers ?? {},
    [serverInfo.providers],
  );
  const vcFormatOptions = useMemo(() => {
    const availableProviderFormats = Object.keys(credentialBuilderProviders);
    const fallbackFormats = [
      VC_FORMAT_SD_JWT,
      VC_FORMAT_JWT_VC,
      ...(isMdocEnabled ? [VC_FORMAT_MSO_MDOC] : []),
    ];
    const availableFormats =
      availableProviderFormats.length > 0
        ? availableProviderFormats
        : fallbackFormats;

    return VC_FORMAT_OPTIONS.filter((option) =>
      availableFormats.includes(option.key),
    );
  }, [credentialBuilderProviders, isMdocEnabled]);
  const isNotSaml = selectedProtocol != "saml";

  const readFormSeconds = (attribute: string) => {
    const value = form.getValues(
      convertAttributeNameToForm<ClientScopeDefaultOptionalType>(attribute),
    );
    if (typeof value === "number") {
      return Number.isFinite(value) ? value : undefined;
    }
    if (typeof value === "string" && value !== "") {
      const parsed = parseInt(value, 10);
      return Number.isFinite(parsed) ? parsed : undefined;
    }
    return undefined;
  };

  const resolveCredentialLifetime = () => {
    const rawLifetime = form.getValues(
      convertAttributeNameToForm<ClientScopeDefaultOptionalType>(
        "attributes.vc.expiry_in_seconds",
      ),
    );
    // A cleared field is submitted as null, so the backend falls back to its one-year
    // default; only an untouched (undefined) field may still read the saved attribute.
    if (typeof rawLifetime === "string" && rawLifetime.trim() === "") {
      return VC_EXPIRY_DEFAULT_SECONDS;
    }
    const lifetimeFromForm = readFormSeconds("attributes.vc.expiry_in_seconds");
    if (lifetimeFromForm !== undefined) {
      return lifetimeFromForm;
    }
    const expiryAttr = clientScope?.attributes?.["vc.expiry_in_seconds"];
    const lifetimeFromAttr =
      typeof expiryAttr === "string" && expiryAttr !== ""
        ? parseInt(expiryAttr, 10)
        : undefined;

    return (
      (Number.isFinite(lifetimeFromAttr) ? lifetimeFromAttr : undefined) ??
      VC_EXPIRY_DEFAULT_SECONDS
    );
  };

  const computeRefreshIntervalDefault = () =>
    Math.min(VC_REFRESH_INTERVAL_DEFAULT_SECONDS, resolveCredentialLifetime());

  const resolveRefreshInterval = () =>
    readFormSeconds("attributes.vc.refresh_interval_in_seconds") ??
    computeRefreshIntervalDefault();

  const computeRefreshIdleTimeoutDefault = () =>
    Math.min(
      resolveCredentialLifetime(),
      Math.max(
        VC_REFRESH_IDLE_TIMEOUT_DEFAULT_SECONDS,
        2 * resolveRefreshInterval(),
      ),
    );
  const recommendedTokenJwsType =
    selectedFormat === VC_FORMAT_SD_JWT
      ? VC_FORMAT_SD_JWT_TYP
      : selectedFormat === VC_FORMAT_JWT_VC
        ? VC_FORMAT_JWT_VC_TYP
        : undefined;
  const showTokenJwsTypeWarning =
    Boolean(selectedTokenJwsType?.trim()) &&
    Boolean(recommendedTokenJwsType) &&
    selectedTokenJwsType.trim() !== recommendedTokenJwsType;

  const bindingRequired = useWatch({
    control,
    name: convertAttributeNameToForm<ClientScopeDefaultOptionalType>(
      "attributes.vc.binding_required",
    ),
    defaultValue: clientScope?.attributes?.["vc.binding_required"] ?? "false",
  });

  const keyAttestationRequired = useWatch({
    control,
    name: convertAttributeNameToForm<ClientScopeDefaultOptionalType>(
      "attributes.vc.key_attestations_required",
    ),
    defaultValue:
      clientScope?.attributes?.["vc.key_attestations_required"] ?? "false",
  });

  useEffect(() => {
    if (bindingRequired === "true") {
      void trigger(cryptoBindingMethodsFieldName);
    }
  }, [bindingRequired, cryptoBindingMethodsFieldName, selectedFormat, trigger]);

  const isSigningKeySelected = useWatch({
    control,
    name: convertAttributeNameToForm<ClientScopeDefaultOptionalType>(
      "attributes.vc.signing_key_id",
    ),
    defaultValue: clientScope?.attributes?.["vc.signing_key_id"] ?? "",
  });

  const parameterizedScopeTypeInfos = serverInfo.parameterizedScopeTypes || [];
  const scopeTypeNames = parameterizedScopeTypeInfos.map((t) => t.name);
  const scopeTypeDefaults = Object.fromEntries(
    parameterizedScopeTypeInfos.map((t) => [t.name, t.repeatable]),
  );

  useEffect(() => {
    convertToFormValues(clientScope ?? {}, setValue);
  }, [clientScope, setValue]);

  // When switching to OID4VCI on a new-scope form, force "Include in token scope" to ON.
  // The field defaults to "false" for other protocols and RHF retains that value across
  // protocol changes (shouldUnregister is false), so we must set it explicitly.
  useEffect(() => {
    if (!clientScope) {
      setValue(
        convertAttributeNameToForm<ClientScopeDefaultOptionalType>(
          "attributes.include.in.token.scope",
        ),
        isOid4vcProtocol ? "true" : "false",
      );
    }
  }, [isOid4vcProtocol, clientScope, setValue]);

  useEffect(() => {
    if (isParameterizedScopeWithFeatureDisabled) {
      setValue(
        convertAttributeNameToForm<ClientScopeDefaultOptionalType>(
          "attributes.is.parameterized.scope",
        ),
        "false",
        { shouldDirty: true, shouldValidate: true },
      );
    }
  }, [setValue, isParameterizedScopeWithFeatureDisabled]);

  useEffect(() => {
    if (isSigningKeySelected) {
      const selectedKeyInfo = realmKeys.find(
        (k) => k.kid === isSigningKeySelected,
      );
      if (selectedKeyInfo?.algorithm) {
        setValue(
          convertAttributeNameToForm<ClientScopeDefaultOptionalType>(
            "attributes.vc.credential_signing_alg",
          ),
          selectedKeyInfo.algorithm,
          { shouldDirty: true },
        );
      }
    }
  }, [isSigningKeySelected, realmKeys, setValue]);

  const isCustomType = parameterType === "custom";

  const regexpFieldName =
    convertAttributeNameToForm<ClientScopeDefaultOptionalType>(
      "attributes.parameterized.scope.regexp",
    );

  const repeatableFieldName =
    convertAttributeNameToForm<ClientScopeDefaultOptionalType>(
      "attributes.parameterized.scope.repeatable",
    );

  const allowUserDataAccessFieldName =
    convertAttributeNameToForm<ClientScopeDefaultOptionalType>(
      "attributes.parameterized.scope.allow.user.data",
    );

  useEffect(() => {
    if (parameterizedScope === "true" && isCustomType) {
      const current = (form.getValues(regexpFieldName) as string) || "";
      if (!current) {
        setValue(regexpFieldName, ".+", { shouldDirty: true });
      }
    }
  }, [parameterType, parameterizedScope]);

  useEffect(() => {
    if (parameterizedScope === "true" && parameterType) {
      const defaultRepeatable = scopeTypeDefaults[parameterType] ?? true;
      setValue(repeatableFieldName, String(defaultRepeatable));
    }
  }, [parameterType]);

  /* Form-level validation handles correctness; here we only normalize known optional
       OID4VC fields when empty. If new attributes are added, extend
       OID4VC_ATTRIBUTE_KEYS (and related validation) so they participate in cleanup. */
  const onSubmit = (values: ClientScopeDefaultOptionalType) => {
    const isOid4vc = values.protocol === OID4VC_PROTOCOL;
    const cleaned = isOid4vc
      ? removeEmptyOid4vcAttributes(values, clientScope !== undefined)
      : values;
    save(cleaned);
  };

  return (
    <FormAccess
      role="manage-clients"
      onSubmit={handleSubmit(onSubmit)}
      isHorizontal
    >
      <FormProvider {...form}>
        <TextControl
          name="name"
          label={t("name")}
          labelIcon={t("scopeNameHelp")}
          rules={{
            required: t("required"),
          }}
        />
        {isParameterizedScopeWithFeatureDisabled && (
          <Alert
            variant="warning"
            isInline
            isPlain
            title={t("parameterizedScopeDisabledInfo")}
          />
        )}
        {isParameterizedScopesEnabled && (
          <>
            <DefaultSwitchControl
              name={convertAttributeNameToForm<ClientScopeDefaultOptionalType>(
                "attributes.is.parameterized.scope",
              )}
              label={t("parameterizedScope")}
              labelIcon={t("parameterizedScopeHelp")}
              onChange={(event, value) => {
                if (value && form.getValues("type") === ClientScope.default) {
                  setValue("type", ClientScope.optional, { shouldDirty: true });
                }
              }}
              stringify
            />
            {parameterizedScope === "true" && (
              <>
                <Title headingLevel="h2" size="lg">
                  {t("parameterizedScopeSettings")}
                </Title>
                <SelectControl
                  id="kc-parameter-type"
                  name={parameterTypeFieldName}
                  label={t("parameterizedScopeType")}
                  labelIcon={t("parameterizedScopeTypeHelp")}
                  controller={{ defaultValue: "string" }}
                  options={scopeTypeNames.map((key) => ({
                    key,
                    value: t(`parameterizedScopeType.${key}`),
                  }))}
                />
                {isCustomType && (
                  <TextControl
                    name={regexpFieldName}
                    label={t("parameterizedScopeFormat")}
                    labelIcon={t("parameterizedScopeFormatHelp")}
                    helperText={`${scopeName}:${form.watch(regexpFieldName) ?? ""}`}
                    rules={{
                      required: t("required"),
                      validate: (value) => {
                        if (value.includes("(") || value.includes(")")) {
                          return t("regexGroupsNotAllowed");
                        }
                        return true;
                      },
                    }}
                  />
                )}
                <DefaultSwitchControl
                  name={repeatableFieldName}
                  defaultValue={String(
                    scopeTypeDefaults[parameterType] ?? true,
                  )}
                  label={t("repeatableScope")}
                  labelIcon={t("repeatableScopeHelp")}
                  stringify
                />
                {parameterType === "username" && (
                  <DefaultSwitchControl
                    name={allowUserDataAccessFieldName}
                    defaultValue="false"
                    label={t("allowUserDataAccess")}
                    labelIcon={t("allowUserDataAccessHelp")}
                    stringify
                  />
                )}
                <Divider className="pf-v5-u-mb-sm" />
              </>
            )}
          </>
        )}
        <TextAreaControl
          name="description"
          label={t("description")}
          labelIcon={t("scopeDescriptionHelp")}
          rules={{
            maxLength: {
              value: 255,
              message: t("maxLength"),
            },
          }}
        />
        <SelectControl
          id="kc-type"
          name="type"
          label={t("type")}
          labelIcon={t("scopeTypeHelp")}
          isDisabled={!canManageRealm && !!clientScope}
          controller={{ defaultValue: allClientScopeTypes[0] }}
          options={scopeTypeOptions.map((key) => ({
            key,
            value: t(`clientScopeType.${key}`),
          }))}
        />
        {!clientScope && (
          <SelectControl
            id="kc-protocol"
            name="protocol"
            label={t("protocol")}
            labelIcon={t("protocolHelp")}
            controller={{ defaultValue: providers[0] }}
            options={providers
              .filter((option) =>
                option === OID4VC_PROTOCOL ? isOid4vcEnabled : true,
              )
              .map((option) => ({
                key: option,
                value: getProtocolName(t, option),
              }))}
          />
        )}
        <DefaultSwitchControl
          name={convertAttributeNameToForm<ClientScopeDefaultOptionalType>(
            "attributes.display.on.consent.screen",
          )}
          defaultValue={displayOnConsentScreen}
          label={t("displayOnConsentScreen")}
          labelIcon={t("displayOnConsentScreenHelp")}
          stringify
        />
        {displayOnConsentScreen === "true" && (
          <>
            {isParameterizedScopesEnabled && (
              <DefaultSwitchControl
                name={convertAttributeNameToForm<ClientScopeDefaultOptionalType>(
                  "attributes.always.display.consent",
                )}
                defaultValue="false"
                label={t("alwaysDisplayConsent")}
                labelIcon={t("alwaysDisplayConsentHelp")}
                stringify
              />
            )}
            <TextAreaControl
              name={convertAttributeNameToForm<ClientScopeDefaultOptionalType>(
                "attributes.consent.screen.text",
              )}
              label={t("consentScreenText")}
              labelIcon={t("consentScreenTextHelp")}
            />
          </>
        )}
        <DefaultSwitchControl
          name={convertAttributeNameToForm<ClientScopeDefaultOptionalType>(
            "attributes.include.in.token.scope",
          )}
          defaultValue={isOid4vcProtocol ? "true" : "false"}
          label={t("includeInTokenScope")}
          labelIcon={t("includeInTokenScopeHelp")}
          stringify
        />
        {isNotSaml && (
          <DefaultSwitchControl
            name={convertAttributeNameToForm<ClientScopeDefaultOptionalType>(
              "attributes.include.in.openid.provider.metadata",
            )}
            defaultValue="true"
            label={t("includeInOpenIdProviderMetadata")}
            labelIcon={t("includeInOpenIdProviderMetadataHelp")}
            stringify
          />
        )}
        <TextControl
          name={convertAttributeNameToForm<ClientScopeDefaultOptionalType>(
            "attributes.gui.order",
          )}
          label={t("guiOrder")}
          labelIcon={t("guiOrderHelp")}
          type="number"
          min={0}
        />

        {isOid4vcProtocol && isOid4vcEnabled && (
          <>
            <TextControl
              name={convertAttributeNameToForm<ClientScopeDefaultOptionalType>(
                "attributes.vc.credential_configuration_id",
              )}
              label={t("credentialConfigurationId")}
              labelIcon={t("credentialConfigurationIdHelp")}
            />
            <TextControl
              name={convertAttributeNameToForm<ClientScopeDefaultOptionalType>(
                "attributes.vc.credential_identifier",
              )}
              label={t("credentialIdentifier")}
              labelIcon={t("credentialIdentifierHelp")}
            />
            <DefaultSwitchControl
              name={convertAttributeNameToForm<ClientScopeDefaultOptionalType>(
                "attributes.vc.policy.offer.required",
              )}
              defaultValue={
                clientScope?.attributes?.["vc.policy.offer.required"] ?? "false"
              }
              label={t("credentialOfferRequired")}
              labelIcon={t("credentialOfferRequiredHelp")}
              stringify
            />
            <TextControl
              name={convertAttributeNameToForm<ClientScopeDefaultOptionalType>(
                "attributes.vc.issuer_did",
              )}
              label={t("issuerDid")}
              labelIcon={t("issuerDidHelp")}
            />
            <TimeSelectorControl
              name={expiryFieldName}
              label={t("credentialLifetime")}
              labelIcon={t("credentialLifetimeHelp")}
              units={["second", "minute", "hour", "day"]}
              min={1}
              controller={{
                defaultValue: VC_EXPIRY_DEFAULT_SECONDS,
                rules: { min: 1 },
              }}
            />
            <TimeSelectorControl
              name={refreshIntervalFieldName}
              label={t("credentialRefreshInterval")}
              labelIcon={t("credentialRefreshIntervalHelp")}
              units={["second", "minute", "hour", "day"]}
              min={1}
              controller={{
                defaultValue: computeRefreshIntervalDefault(),
                rules: {
                  min: 1,
                  validate: {
                    notGreaterThanLifetime: (value) => {
                      if (value === "" || value == null) {
                        return true;
                      }
                      const lifetime =
                        readFormSeconds("attributes.vc.expiry_in_seconds") ??
                        VC_EXPIRY_DEFAULT_SECONDS;
                      const interval =
                        typeof value === "number" ? value : parseInt(value, 10);

                      if (isNaN(interval)) {
                        return true;
                      }
                      return (
                        interval <= lifetime ||
                        t("refreshIntervalCannotExceedLifetime", {
                          interval: toHumanFormat(interval, i18n.language),
                          lifetime: toHumanFormat(lifetime, i18n.language),
                        })
                      );
                    },
                  },
                },
              }}
            />
            <TimeSelectorControl
              name={refreshIdleTimeoutFieldName}
              label={t("credentialRefreshIdleTimeout")}
              labelIcon={t("credentialRefreshIdleTimeoutHelp")}
              units={["second", "minute", "hour", "day"]}
              min={1}
              controller={{
                defaultValue: computeRefreshIdleTimeoutDefault(),
                rules: {
                  min: 1,
                  validate: {
                    notGreaterThanLifetime: (value) => {
                      if (value === "" || value == null) {
                        return true;
                      }
                      const lifetime =
                        readFormSeconds("attributes.vc.expiry_in_seconds") ??
                        VC_EXPIRY_DEFAULT_SECONDS;
                      const idle =
                        typeof value === "number" ? value : parseInt(value, 10);

                      if (isNaN(idle)) {
                        return true;
                      }
                      return (
                        idle <= lifetime ||
                        t("refreshIdleTimeoutCannotExceedLifetime", {
                          idle: toHumanFormat(idle, i18n.language),
                          lifetime: toHumanFormat(lifetime, i18n.language),
                        })
                      );
                    },
                    notSmallerThanRefreshInterval: (value) => {
                      if (value === "" || value == null) {
                        return true;
                      }
                      const idle =
                        typeof value === "number" ? value : parseInt(value, 10);
                      const interval = resolveRefreshInterval();

                      if (isNaN(idle)) {
                        return true;
                      }
                      return (
                        idle >= interval ||
                        t(
                          "refreshIdleTimeoutMustNotBeSmallerThanRefreshInterval",
                          {
                            idle: toHumanFormat(idle, i18n.language),
                            interval: toHumanFormat(interval, i18n.language),
                          },
                        )
                      );
                    },
                  },
                },
              }}
            />
            <SelectControl
              id="kc-vc-format"
              name={vcFormatFieldName}
              label={t("supportedFormats")}
              labelIcon={t("supportedFormatsHelp")}
              controller={{ defaultValue: VC_FORMAT_SD_JWT }}
              options={vcFormatOptions}
            />
            <TextControl
              name={convertAttributeNameToForm<ClientScopeDefaultOptionalType>(
                "attributes.vc.credential_build_config.token_jws_type",
              )}
              label={t("tokenJwsType")}
              labelIcon={t("tokenJwsTypeHelp")}
              defaultValue={
                clientScope?.attributes?.[
                  "vc.credential_build_config.token_jws_type"
                ] ?? ""
              }
            />
            {showTokenJwsTypeWarning && (
              <FormHelperText>
                <HelperText>
                  <HelperTextItem variant="warning">
                    {t("tokenJwsTypeFormatWarning", {
                      recommended: recommendedTokenJwsType,
                    })}
                  </HelperTextItem>
                </HelperText>
              </FormHelperText>
            )}
            {realmKeys.length > 0 && (
              <SelectControl
                id="kc-signing-key-id"
                name={convertAttributeNameToForm<ClientScopeDefaultOptionalType>(
                  "attributes.vc.signing_key_id",
                )}
                label={t("signingKeyId")}
                labelIcon={t("signingKeyIdHelp")}
                controller={{
                  defaultValue:
                    clientScope?.attributes?.["vc.signing_key_id"] ?? "",
                }}
                options={keyOptions}
              />
            )}
            {asymmetricSigAlgOptions.length > 0 && (
              <SelectControl
                id="kc-credential-signing-alg"
                name={convertAttributeNameToForm<ClientScopeDefaultOptionalType>(
                  "attributes.vc.credential_signing_alg",
                )}
                label={t("credentialSigningAlgorithm")}
                labelIcon={t("credentialSigningAlgorithmHelp")}
                controller={{
                  defaultValue:
                    clientScope?.attributes?.["vc.credential_signing_alg"] ??
                    "",
                }}
                options={asymmetricSigAlgOptions}
                isDisabled={!!isSigningKeySelected}
              />
            )}
            {hashAlgorithms.length > 0 && (
              <SelectControl
                id="kc-hash-algorithm"
                name={convertAttributeNameToForm<ClientScopeDefaultOptionalType>(
                  "attributes.vc.credential_build_config.hash_algorithm",
                )}
                label={t("hashAlgorithm")}
                labelIcon={t("hashAlgorithmHelp")}
                controller={{
                  defaultValue:
                    clientScope?.attributes?.[
                      "vc.credential_build_config.hash_algorithm"
                    ] ?? "sha-256",
                }}
                options={hashAlgorithms.map((alg) => ({
                  key: alg,
                  value: alg,
                }))}
              />
            )}
            <DefaultSwitchControl
              name={convertAttributeNameToForm<ClientScopeDefaultOptionalType>(
                "attributes.vc.binding_required",
              )}
              defaultValue={
                clientScope?.attributes?.["vc.binding_required"] ?? "false"
              }
              label={t("bindingRequired")}
              labelIcon={t("bindingRequiredHelp")}
              stringify
            />
            {bindingRequired === "true" && (
              <>
                <TextControl
                  name={cryptoBindingMethodsFieldName}
                  label={t("cryptographicBindingMethodsSupported")}
                  labelIcon={t("cryptographicBindingMethodsSupportedHelp")}
                  rules={{
                    validate: (value: string | undefined) => {
                      if (!value || value.trim() === "") {
                        return t("required");
                      }

                      const listValidation = validateCommaSeparatedList(value);
                      if (listValidation !== true) {
                        return listValidation;
                      }

                      const entries = value.split(",");
                      const invalid = entries.filter(
                        (entry) =>
                          !allowedCryptoBindingMethods.includes(entry.trim()),
                      );
                      if (invalid.length > 0) {
                        return t(
                          "cryptographicBindingMethodsSupportedInvalid",
                          {
                            invalid: invalid.join(","),
                            allowed: allowedCryptoBindingMethodsText,
                          },
                        );
                      }

                      return true;
                    },
                  }}
                />
                <TextControl
                  name={convertAttributeNameToForm<ClientScopeDefaultOptionalType>(
                    "attributes.vc.binding_required_proof_types",
                  )}
                  label={t("bindingSupportedProofTypes")}
                  labelIcon={t("bindingSupportedProofTypesHelp")}
                  rules={{
                    validate: (value: string | undefined) => {
                      if (!value || value.trim() === "") {
                        return t("required");
                      }

                      const listValidation = validateCommaSeparatedList(value);
                      if (listValidation !== true) {
                        return listValidation;
                      }

                      const entries = value.split(",");
                      const invalid = entries.filter(
                        (entry) =>
                          !ALLOWED_PROOF_TYPES.includes(
                            entry.trim() as (typeof ALLOWED_PROOF_TYPES)[number],
                          ),
                      );
                      if (invalid.length > 0) {
                        return t("bindingSupportedProofTypesInvalid", {
                          invalid: invalid.join(","),
                        });
                      }

                      return true;
                    },
                  }}
                />
                <DefaultSwitchControl
                  name={convertAttributeNameToForm<ClientScopeDefaultOptionalType>(
                    "attributes.vc.key_attestations_required",
                  )}
                  defaultValue={
                    clientScope?.attributes?.["vc.key_attestations_required"] ??
                    "false"
                  }
                  label={t("keyAttestationsRequired")}
                  labelIcon={t("keyAttestationsRequiredHelp")}
                  stringify
                />
                {keyAttestationRequired === "true" && (
                  <>
                    <TextControl
                      name={convertAttributeNameToForm<ClientScopeDefaultOptionalType>(
                        "attributes.vc.key_attestations_required.key_storage",
                      )}
                      label={t("keyAttestationKeyStorage")}
                      labelIcon={t("keyAttestationKeyStorageHelp")}
                      rules={{ validate: validateCommaSeparatedList }}
                    />
                    <TextControl
                      name={convertAttributeNameToForm<ClientScopeDefaultOptionalType>(
                        "attributes.vc.key_attestations_required.user_authentication",
                      )}
                      label={t("keyAttestationUserAuthentication")}
                      labelIcon={t("keyAttestationUserAuthenticationHelp")}
                      rules={{ validate: validateCommaSeparatedList }}
                    />
                  </>
                )}
              </>
            )}
            <TextAreaControl
              name={convertAttributeNameToForm<ClientScopeDefaultOptionalType>(
                "attributes.vc.display",
              )}
              label={t("credentialDisplay")}
              labelIcon={t("credentialDisplayHelp")}
              rules={{
                validate: (value: string | undefined) => {
                  if (!value || value.trim() === "") {
                    return true;
                  }
                  try {
                    JSON.parse(value);
                    return true;
                  } catch {
                    return "Invalid JSON format";
                  }
                },
              }}
            />
            {(selectedFormat === VC_FORMAT_JWT_VC ||
              selectedFormat === VC_FORMAT_SD_JWT) && (
              <TextControl
                name={convertAttributeNameToForm<ClientScopeDefaultOptionalType>(
                  "attributes.vc.supported_credential_types",
                )}
                label={t("supportedCredentialTypes")}
                labelIcon={t("supportedCredentialTypesHelp")}
                rules={{
                  validate: validateCommaSeparatedList,
                }}
              />
            )}
            {(selectedFormat === VC_FORMAT_SD_JWT ||
              selectedFormat === VC_FORMAT_MSO_MDOC) && (
              <TextControl
                name={convertAttributeNameToForm<ClientScopeDefaultOptionalType>(
                  "attributes.vc.verifiable_credential_type",
                )}
                label={t("verifiableCredentialType")}
                labelIcon={t("verifiableCredentialTypeHelp")}
              />
            )}
            {selectedFormat === VC_FORMAT_SD_JWT && (
              <TextControl
                name={convertAttributeNameToForm<ClientScopeDefaultOptionalType>(
                  "attributes.vc.credential_build_config.sd_jwt.visible_claims",
                )}
                label={t("visibleClaims")}
                labelIcon={t("visibleClaimsHelp")}
                defaultValue={
                  clientScope?.attributes?.[
                    "vc.credential_build_config.sd_jwt.visible_claims"
                  ] ?? "id,iat,nbf,exp,jti"
                }
                rules={{
                  validate: validateCommaSeparatedList,
                }}
              />
            )}
          </>
        )}

        <ActionGroup>
          <FormSubmitButton
            data-testid="save"
            formState={formState}
            allowNonDirty={isParameterizedScopeWithFeatureDisabled}
            isDisabled={
              !(isDirty || isParameterizedScopeWithFeatureDisabled) || !isValid
            }
          >
            {t("save")}
          </FormSubmitButton>
          <Button
            variant="link"
            component={(props) => (
              <Link {...props} to={toClientScopes({ realm })}></Link>
            )}
          >
            {t("cancel")}
          </Button>
        </ActionGroup>
      </FormProvider>
    </FormAccess>
  );
};
