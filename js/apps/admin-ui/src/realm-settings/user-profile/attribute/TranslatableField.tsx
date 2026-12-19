import KeycloakAdminClient from "@keycloak/keycloak-admin-client";
import RealmRepresentation from "@keycloak/keycloak-admin-client/lib/defs/realmRepresentation";
import { FormErrorText } from "@keycloak/keycloak-ui-shared";
import {
  Alert,
  Button,
  FormHelperText,
  InputGroup,
  InputGroupItem,
  TextArea,
  TextInput,
  ValidatedOptions,
} from "@patternfly/react-core";
import { GlobeRouteIcon } from "@patternfly/react-icons";
import { TFunction } from "i18next";
import { useEffect, useRef } from "react";
import {
  RegisterOptions,
  useController,
  useFormContext,
  useWatch,
} from "react-hook-form";
import { Trans, useTranslation } from "react-i18next";
import { useAccess } from "../../../context/access/Access";
import { useRealm } from "../../../context/realm-context/RealmContext";
import { beerify, debeerify } from "../../../util";
import useToggle from "../../../utils/useToggle";
import { AddTranslationsDialog } from "./AddTranslationsDialog";

export type TranslationForm = {
  locale: string;
  value: string;
};

export type Translation = Record<string, TranslationForm[]>;

export type Translations = {
  translation: Translation;
};

type SaveTranslationsProps = {
  adminClient: KeycloakAdminClient;
  realmName: string;
  translationsData: Translations;
};

export const saveTranslations = async ({
  adminClient,
  realmName,
  translationsData,
}: SaveTranslationsProps) => {
  await Promise.all(
    Object.entries(translationsData.translation)
      .map(([key, translation]) =>
        translation
          .filter((translation) => translation.value.trim() !== "")
          .map((translation) =>
            adminClient.realms.addLocalization(
              {
                realm: realmName,
                selectedLocale: translation.locale,
                key: debeerify(key),
              },
              translation.value,
            ),
          ),
      )
      .flat(),
  );
};

/** True only when the entire value is a `${key}` bundle reference. */
export const isExactBundleKey = (value: unknown): value is string =>
  typeof value === "string" && /^\$\{[^}]+\}$/.test(value);

export const unwrapBundleKey = (value: string) =>
  value.substring(2, value.length - 1);

type TranslatableFieldProps = {
  fieldName: string;
  attributeName?: string;
  prefix?: string;
  predefinedAttributes?: string[];
  inputType?: "text" | "textarea";
  rules?: RegisterOptions;
  /** Injected by FormAccess when the surrounding form is read-only. */
  isDisabled?: boolean;
};

function hasTranslation(value: string, t: TFunction) {
  return t(value) === value && value !== "";
}

export const TranslatableField = ({
  attributeName,
  prefix,
  fieldName,
  predefinedAttributes,
  inputType = "text",
  rules,
  isDisabled = false,
}: TranslatableFieldProps) => {
  const { t } = useTranslation();
  const { realmRepresentation: realm } = useRealm();
  const { hasAccess } = useAccess();
  const { control, getFieldState, setValue, register, unregister } =
    useFormContext();
  const [open, toggle] = useToggle();

  // Localization writes require manage-realm; plain-text edits stay available.
  const canEditTranslations = hasAccess("manage-realm");
  const freeForm = !prefix;
  const attributeValue = useWatch({
    control,
    name: attributeName ?? fieldName,
  });
  const fieldValue = useWatch({ control, name: fieldName });
  const previousBundleKey = useRef<string | undefined>(undefined);

  const { field, fieldState } = useController({
    name: fieldName,
    control,
    rules,
    defaultValue: "",
  });

  const lockedKey =
    !freeForm && attributeValue ? `${prefix}.${attributeValue}` : undefined;
  const freeFormKey =
    freeForm && isExactBundleKey(fieldValue)
      ? unwrapBundleKey(fieldValue)
      : undefined;

  const translationKey = lockedKey ?? freeFormKey ?? "";
  const translationPrefix = translationKey
    ? `translation.${beerify(translationKey)}`
    : "";
  const requiredTranslationName = translationPrefix
    ? `${translationPrefix}.0.value`
    : "";

  useEffect(() => {
    if (freeForm) {
      return;
    }
    if (predefinedAttributes?.includes(attributeValue)) {
      return;
    }
    if (realm.internationalizationEnabled && attributeValue) {
      setValue(fieldName, `\${${prefix}.${attributeValue}}`);
    }
  }, [attributeValue]);

  // Drop pending form translations when the free-form field leaves `${key}` mode
  useEffect(() => {
    if (!freeForm) {
      return;
    }
    const currentKey = isExactBundleKey(fieldValue)
      ? unwrapBundleKey(fieldValue)
      : undefined;
    if (previousBundleKey.current && previousBundleKey.current !== currentKey) {
      unregister(`translation.${beerify(previousBundleKey.current)}`);
    }
    previousBundleKey.current = currentKey;
  }, [fieldValue, freeForm, unregister]);

  function isTranslationRequired(
    value: string,
    t: TFunction,
    realm?: RealmRepresentation,
  ) {
    return (
      !freeForm &&
      realm?.internationalizationEnabled &&
      open &&
      hasTranslation(value, t)
    );
  }

  const Input = inputType === "textarea" ? TextArea : TextInput;
  const validated = fieldState.error
    ? ValidatedOptions.error
    : ValidatedOptions.default;

  return (
    <>
      {requiredTranslationName &&
        isTranslationRequired(attributeValue, t, realm) && (
          <input
            type="hidden"
            data-testid="requiredTranslationName"
            {...register(requiredTranslationName, { required: t("required") })}
          />
        )}
      {open && canEditTranslations && (
        <AddTranslationsDialog
          orgKey={freeForm ? (fieldValue ?? "") : attributeValue}
          translationKey={
            freeForm ? (freeFormKey ?? "") : `${prefix}.${attributeValue}`
          }
          fieldName={fieldName}
          predefinedAttributes={predefinedAttributes}
          freeForm={freeForm}
          plainValue={
            freeForm && !isExactBundleKey(fieldValue) ? fieldValue : undefined
          }
          toggleDialog={toggle}
        />
      )}
      <InputGroup>
        <InputGroupItem isFill>
          <Input
            id={`kc-attribute-${fieldName}`}
            data-testid={freeForm ? fieldName : `attributes-${fieldName}`}
            isDisabled={
              isDisabled || (!freeForm && realm.internationalizationEnabled)
            }
            validated={validated}
            {...field}
            value={field.value ?? ""}
          />
        </InputGroupItem>
        {realm.internationalizationEnabled && (
          <InputGroupItem>
            <Button
              variant="link"
              className="pf-m-plain"
              data-testid={`addAttribute${fieldName}TranslationBtn`}
              aria-label={t("addAttributeTranslation", { fieldName })}
              onClick={toggle}
              isDisabled={isDisabled || !canEditTranslations}
              icon={<GlobeRouteIcon />}
            />
          </InputGroupItem>
        )}
      </InputGroup>
      {fieldState.error?.message && (
        <FormErrorText message={fieldState.error.message} />
      )}
      {realm.internationalizationEnabled && (
        <FormHelperText>
          <Alert
            variant="info"
            isInline
            isPlain
            title={
              <Trans
                i18nKey="addTranslationsModalSubTitle"
                values={{ fieldName: t(fieldName) }}
              >
                You are able to translate the fieldName based on your locale or
                <strong>location</strong>
              </Trans>
            }
          />
          {requiredTranslationName &&
            getFieldState(requiredTranslationName).error && (
              <FormErrorText message={t("required")} />
            )}
        </FormHelperText>
      )}
    </>
  );
};
