import {
  ListEmptyState,
  PaginatingTableToolbar,
  useFetch,
} from "@keycloak/keycloak-ui-shared";
import {
  Button,
  Content,
  ContentVariants,
  Flex,
  FlexItem,
  Form,
  FormGroup,
  Label,
  Modal,
  ModalBody,
  ModalFooter,
  ModalHeader,
  ModalVariant,
  TextInput,
} from "@patternfly/react-core";
import { SearchIcon } from "@patternfly/react-icons";
import { Table, Tbody, Td, Th, Thead, Tr } from "@patternfly/react-table";
import { useEffect, useRef, useState } from "react";
import { useFormContext } from "react-hook-form";
import { Trans, useTranslation } from "react-i18next";
import { useAdminClient } from "../../../admin-client";
import { useRealm } from "../../../context/realm-context/RealmContext";
import { useWhoAmI } from "../../../context/whoami/WhoAmI";
import { beerify, localeToDisplayName } from "../../../util";
import useLocale from "../../../utils/useLocale";
import { Translation, TranslationForm } from "./TranslatableField";

type AddTranslationsDialogProps = {
  orgKey: string;
  translationKey: string;
  fieldName: string;
  toggleDialog: () => void;
  predefinedAttributes?: string[];
  freeForm?: boolean;
  plainValue?: string;
};

export const AddTranslationsDialog = ({
  orgKey,
  translationKey,
  fieldName,
  toggleDialog,
  predefinedAttributes,
  freeForm = false,
  plainValue,
}: AddTranslationsDialogProps) => {
  const { adminClient } = useAdminClient();
  const { t } = useTranslation();
  const { realm: realmName, realmRepresentation: realm } = useRealm();
  const combinedLocales = useLocale();
  const { whoAmI } = useWhoAmI();
  const [max, setMax] = useState(10);
  const [first, setFirst] = useState(0);
  const [filter, setFilter] = useState("");
  const [translations, setTranslations] = useState<TranslationForm[]>([]);
  const [editableKey, setEditableKey] = useState(translationKey);
  const [committedKey, setCommittedKey] = useState(translationKey.trim());
  const [keyError, setKeyError] = useState(false);
  const [defaultLocaleError, setDefaultLocaleError] = useState(false);
  const sessionKeys = useRef(new Set<string>());
  const fetchedByKey = useRef<Partial<Record<string, TranslationForm[]>>>({});

  const activeKey = freeForm ? committedKey : translationKey;
  const prefix = activeKey ? `translation.${beerify(activeKey)}` : "";

  const { register, setValue, getValues, unregister } = useFormContext();

  useEffect(() => {
    if (freeForm) {
      setEditableKey(translationKey);
      setCommittedKey(translationKey.trim());
    }
    if (translationKey.trim()) {
      sessionKeys.current.add(translationKey.trim());
    }
  }, [freeForm, translationKey]);

  const commitKey = (value: string = editableKey) => {
    const next = value.trim();
    if (next) {
      sessionKeys.current.add(next);
    }
    setCommittedKey(next);
    setKeyError(!next);
  };

  const clearSessionKeysExcept = (keep?: string) => {
    for (const key of sessionKeys.current) {
      if (key && key !== keep) {
        unregister(`translation.${beerify(key)}`);
      }
    }
    sessionKeys.current = new Set(keep ? [keep] : []);
  };

  const restoreFetchedValues = (key: string, rows: TranslationForm[]) => {
    if (!key) {
      return;
    }
    const formPrefix = `translation.${beerify(key)}`;
    rows.forEach((row, rowIndex) => {
      setValue(`${formPrefix}.${rowIndex}.locale`, row.locale || "");
      setValue(`${formPrefix}.${rowIndex}.value`, row.value || "");
    });
  };

  const setupForm = (translation: Translation, key: string) => {
    if (!key) {
      return;
    }
    const formPrefix = `translation.${beerify(key)}`;
    translation[key].forEach((row, rowIndex) => {
      const valueKey = `${formPrefix}.${rowIndex}.value`;
      const existing = getValues(valueKey);
      const fallback =
        row.locale === realm.defaultLocale && plainValue
          ? plainValue
          : t(orgKey) !== orgKey
            ? t(orgKey)
            : "";
      setValue(`${formPrefix}.${rowIndex}.locale`, row.locale || "");
      setValue(
        valueKey,
        (typeof existing === "string" && existing !== ""
          ? existing
          : undefined) ||
          row.value ||
          fallback ||
          "",
      );
    });
  };

  useFetch(
    async () => {
      if (!activeKey) {
        return [] as TranslationForm[];
      }

      const selectedLocales = combinedLocales
        .filter((l) =>
          localeToDisplayName(l, whoAmI.locale)
            ?.toLocaleLowerCase(realm.defaultLocale)
            .includes(filter.toLocaleLowerCase(realm.defaultLocale)),
        )
        .slice(first, first + max + 1);

      const results = await Promise.all(
        selectedLocales.map((selectedLocale) =>
          adminClient.realms.getRealmLocalizationTexts({
            realm: realmName,
            selectedLocale,
          }),
        ),
      );

      return results.map((result, index) => ({
        locale: selectedLocales[index],
        value: result[activeKey],
      }));
    },
    (fetchedData) => {
      setTranslations(fetchedData);
      if (activeKey) {
        fetchedByKey.current[activeKey] = fetchedData.map((row) => ({
          ...row,
        }));
        sessionKeys.current.add(activeKey);
        setupForm({ [activeKey]: fetchedData }, activeKey);
      }
    },
    [combinedLocales, first, max, filter, activeKey],
  );

  const migrateValuesToKey = (fromKey: string, toKey: string) => {
    if (!toKey || fromKey === toKey) {
      return;
    }
    const fromPrefix = fromKey ? `translation.${beerify(fromKey)}` : "";
    const toPrefix = `translation.${beerify(toKey)}`;
    translations.forEach((row, rowIndex) => {
      const value = fromPrefix
        ? getValues(`${fromPrefix}.${rowIndex}.value`)
        : "";
      setValue(`${toPrefix}.${rowIndex}.locale`, row.locale || "");
      setValue(
        `${toPrefix}.${rowIndex}.value`,
        (typeof value === "string" && value) ||
          row.value ||
          (row.locale === realm.defaultLocale && plainValue
            ? plainValue
            : "") ||
          "",
      );
    });
    if (fromKey) {
      unregister(`translation.${beerify(fromKey)}`);
    }
    sessionKeys.current.add(toKey);
  };

  const handleCancel = () => {
    if (freeForm) {
      // Drop everything typed in this session; keep only the original key if any
      clearSessionKeysExcept(translationKey.trim() || undefined);
      if (translationKey.trim()) {
        const snapshot = fetchedByKey.current[translationKey.trim()];
        if (snapshot) {
          restoreFetchedValues(translationKey.trim(), snapshot);
        }
      }
    } else if (activeKey) {
      const snapshot = fetchedByKey.current[activeKey];
      if (snapshot) {
        restoreFetchedValues(activeKey, snapshot);
      }
    }
    toggleDialog();
  };

  const ensureRowsForKey = async (key: string, previousKey: string) => {
    if (translations.length > 0 && previousKey === key) {
      return translations;
    }

    const selectedLocales = combinedLocales.slice(0, max + 1);
    const results = await Promise.all(
      selectedLocales.map((selectedLocale) =>
        adminClient.realms.getRealmLocalizationTexts({
          realm: realmName,
          selectedLocale,
        }),
      ),
    );
    const rows: TranslationForm[] = results.map((result, index) => ({
      locale: selectedLocales[index],
      value: result[key] ?? "",
    }));
    setTranslations(rows);
    fetchedByKey.current[key] = rows.map((row) => ({ ...row }));

    if (previousKey && previousKey !== key && translations.length > 0) {
      migrateValuesToKey(previousKey, key);
    } else {
      setupForm({ [key]: rows }, key);
    }
    setCommittedKey(key);
    sessionKeys.current.add(key);
    return rows;
  };

  const handleOk = async () => {
    const key = freeForm ? editableKey.trim() : translationKey;
    if (freeForm && !key) {
      setKeyError(true);
      return;
    }

    const previousKey = committedKey;
    const rows = freeForm
      ? await ensureRowsForKey(key, previousKey)
      : translations;

    const formPrefix = `translation.${beerify(key)}`;
    const defaultIndex = rows.findIndex(
      (row) => row.locale === realm.defaultLocale,
    );
    const defaultValue =
      defaultIndex >= 0
        ? getValues(`${formPrefix}.${defaultIndex}.value`)
        : undefined;
    if (typeof defaultValue !== "string" || defaultValue.trim() === "") {
      setDefaultLocaleError(true);
      return;
    }

    if (freeForm) {
      clearSessionKeysExcept(key);
      setValue(fieldName, `\${${key}}`);
    }
    toggleDialog();
  };

  const keyDisplayValue = predefinedAttributes?.includes(orgKey)
    ? `\${${orgKey}}`
    : `\${${activeKey}}`;

  return (
    <Modal
      variant={ModalVariant.medium}
      isOpen
      onClose={handleCancel}
      aria-label={t("addTranslationsModalTitle")}
    >
      <ModalHeader title={t("addTranslationsModalTitle")} />
      <ModalBody>
        <Flex
          direction={{ default: "column" }}
          spaceItems={{ default: "spaceItemsNone" }}
        >
          <FlexItem>
            <Trans
              i18nKey="addTranslationsModalTitle"
              values={{ fieldName: t(fieldName) }}
            >
              You are able to translate the fieldName based on your locale or
              <strong>location</strong>
            </Trans>
          </FlexItem>
          <FlexItem>
            <Form id="add-translation" data-testid="addTranslationForm">
              <FormGroup label={t("translationKey")} fieldId="translationKey">
                {freeForm ? (
                  <TextInput
                    id="translationKey"
                    label={t("translationKey")}
                    data-testid="translation-key"
                    value={editableKey}
                    onChange={(_event, value) => {
                      setEditableKey(value);
                      setKeyError(false);
                    }}
                    onBlur={() => commitKey()}
                    onKeyDown={(event) => {
                      if (event.key === "Enter") {
                        event.preventDefault();
                        commitKey();
                      }
                    }}
                    validated={keyError ? "error" : "default"}
                  />
                ) : (
                  <TextInput
                    id="translationKey"
                    label={t("translationKey")}
                    data-testid="translation-key"
                    isDisabled
                    value={keyDisplayValue}
                  />
                )}
              </FormGroup>
              <FlexItem>
                <Content>
                  <Content
                    className="pf-v6-u-font-size-sm pf-v6-u-font-weight-bold"
                    component={ContentVariants.p}
                  >
                    {t("translationsTableHeading")}
                  </Content>
                </Content>
                <PaginatingTableToolbar
                  count={translations.length}
                  first={first}
                  max={max}
                  onNextClick={setFirst}
                  onPreviousClick={setFirst}
                  onPerPageSelect={(first, max) => {
                    setFirst(first);
                    setMax(max);
                  }}
                  inputGroupName={"search"}
                  inputGroupOnEnter={(search) => {
                    setFilter(search);
                    setFirst(0);
                    setMax(10);
                  }}
                  inputGroupPlaceholder={t("searchForLanguage")}
                >
                  {translations.length === 0 && filter && (
                    <ListEmptyState
                      hasIcon
                      icon={SearchIcon}
                      isSearchVariant
                      message={t("noSearchResults")}
                      instructions={t("noLanguagesSearchResultsInstructions")}
                    />
                  )}
                  {translations.length !== 0 && prefix && (
                    <Table
                      aria-label={t("addTranslationsDialogRowsTable")}
                      data-testid="add-translations-dialog-rows-table"
                    >
                      <Thead>
                        <Tr>
                          <Th className="pf-v6-u-py-lg">
                            {t("supportedLanguagesTableColumnName")}
                          </Th>
                          <Th className="pf-v6-u-py-lg">
                            {t("translationTableColumnName")}
                          </Th>
                        </Tr>
                      </Thead>
                      <Tbody>
                        {translations
                          .slice(0, max)
                          .map((translation, index) => (
                            <Tr key={index}>
                              <Td
                                dataLabel={t(
                                  "supportedLanguagesTableColumnName",
                                )}
                              >
                                {localeToDisplayName(
                                  translation.locale,
                                  whoAmI.locale,
                                )}
                                {translation.locale === realm.defaultLocale && (
                                  <Label className="pf-v6-u-ml-xs" color="blue">
                                    {t("defaultLanguage")}
                                  </Label>
                                )}
                              </Td>
                              <Td dataLabel={t("translationTableColumnName")}>
                                <TextInput
                                  id={`${prefix}.${index}.value`}
                                  data-testid={`translation-value-${index}`}
                                  validated={
                                    defaultLocaleError &&
                                    translation.locale === realm.defaultLocale
                                      ? "error"
                                      : "default"
                                  }
                                  {...register(`${prefix}.${index}.value`, {
                                    required: {
                                      value:
                                        translation.locale ===
                                        realm.defaultLocale,
                                      message: t("required"),
                                    },
                                    onChange: () =>
                                      setDefaultLocaleError(false),
                                  })}
                                />
                              </Td>
                            </Tr>
                          ))}
                      </Tbody>
                    </Table>
                  )}
                </PaginatingTableToolbar>
              </FlexItem>
            </Form>
          </FlexItem>
        </Flex>
      </ModalBody>
      <ModalFooter>
        <Button
          key="ok"
          data-testid="okTranslationBtn"
          variant="primary"
          type="button"
          form="add-translation"
          onClick={handleOk}
        >
          {t("addTranslationDialogOkBtn")}
        </Button>
        <Button
          key="cancel"
          data-testid="cancelTranslationBtn"
          variant="link"
          onClick={handleCancel}
        >
          {t("cancel")}
        </Button>
      </ModalFooter>
    </Modal>
  );
};
