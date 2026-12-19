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

type DraftByKey = Partial<Record<string, Partial<Record<string, string>>>>;

type DialogSnapshot = {
  keepKey?: string;
  valuesByKey: Record<string, TranslationForm[] | undefined>;
  draftByKey: DraftByKey;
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
  // Locale values survive filter/pagination so default-locale validation stays accurate.
  const draftByLocale = useRef<
    Partial<Record<string, Partial<Record<string, string>>>>
  >({});
  const openSnapshot = useRef<DialogSnapshot | null>(null);

  const activeKey = freeForm ? committedKey : translationKey;
  const prefix = activeKey ? `translation.${beerify(activeKey)}` : "";

  const { register, setValue, getValues, unregister } = useFormContext();

  const readFormRows = (key: string): TranslationForm[] | undefined => {
    if (!key) {
      return undefined;
    }
    const rows = getValues(`translation.${beerify(key)}`);
    return Array.isArray(rows) ? (rows as TranslationForm[]) : undefined;
  };

  const captureDraftFromRows = (key: string, rows: TranslationForm[]) => {
    if (!key) {
      return;
    }
    const draft = { ...(draftByLocale.current[key] ?? {}) };
    for (const row of rows) {
      if (row.locale) {
        draft[row.locale] = row.value;
      }
    }
    draftByLocale.current[key] = draft;
  };

  const setDraftValue = (key: string, locale: string, value: string) => {
    if (!key || !locale) {
      return;
    }
    draftByLocale.current[key] = {
      ...(draftByLocale.current[key] ?? {}),
      [locale]: value,
    };
  };

  const migrateDraft = (fromKey: string, toKey: string) => {
    if (!fromKey || !toKey || fromKey === toKey) {
      return;
    }
    draftByLocale.current[toKey] = {
      ...(draftByLocale.current[fromKey] ?? {}),
      ...(draftByLocale.current[toKey] ?? {}),
    };
    delete draftByLocale.current[fromKey];
  };

  const getDefaultLocaleValue = (key: string): string | undefined => {
    const defaultLocale = realm.defaultLocale;
    if (!defaultLocale || !key) {
      return undefined;
    }
    const fromDraft = draftByLocale.current[key]?.[defaultLocale];
    if (typeof fromDraft === "string") {
      return fromDraft;
    }
    const formRows = readFormRows(key);
    const hit = formRows?.find((row) => row.locale === defaultLocale);
    return hit && typeof hit.value === "string" ? hit.value : undefined;
  };

  useEffect(() => {
    if (freeForm) {
      setEditableKey(translationKey);
      setCommittedKey(translationKey.trim());
    }
    if (translationKey.trim()) {
      sessionKeys.current.add(translationKey.trim());
    }
  }, [freeForm, translationKey]);

  // Snapshot confirmed form state once when the dialog opens so Cancel can restore it.
  useEffect(() => {
    if (openSnapshot.current !== null) {
      return;
    }
    const keepKey = translationKey.trim() || undefined;
    const valuesByKey: Record<string, TranslationForm[] | undefined> = {};
    if (keepKey) {
      const raw = getValues(`translation.${beerify(keepKey)}`);
      const rows = Array.isArray(raw) ? (raw as TranslationForm[]) : undefined;
      valuesByKey[keepKey] = rows?.map((row) => ({ ...row }));
      if (rows) {
        captureDraftFromRows(keepKey, rows);
      }
    }
    openSnapshot.current = {
      keepKey,
      valuesByKey,
      draftByKey: structuredClone(draftByLocale.current),
    };
  }, [translationKey, getValues]);

  const clearSessionKeysExcept = (keep?: string) => {
    for (const key of sessionKeys.current) {
      if (key && key !== keep) {
        unregister(`translation.${beerify(key)}`);
        delete draftByLocale.current[key];
      }
    }
    sessionKeys.current = new Set(keep ? [keep] : []);
  };

  const restoreRows = (key: string, rows: TranslationForm[]) => {
    if (!key) {
      return;
    }
    const formPrefix = `translation.${beerify(key)}`;
    rows.forEach((row, rowIndex) => {
      setValue(`${formPrefix}.${rowIndex}.locale`, row.locale || "");
      setValue(`${formPrefix}.${rowIndex}.value`, row.value || "");
    });
    captureDraftFromRows(key, rows);
  };

  const migrateValuesToKey = (fromKey: string, toKey: string) => {
    if (!toKey || fromKey === toKey) {
      return;
    }
    const fromPrefix = fromKey ? `translation.${beerify(fromKey)}` : "";
    const toPrefix = `translation.${beerify(toKey)}`;
    const fromDraft = draftByLocale.current[fromKey] ?? {};
    const locales =
      translations.length > 0
        ? translations
        : Object.entries(fromDraft).map(([locale, value]) => ({
            locale,
            value: value ?? "",
          }));

    locales.forEach((row, rowIndex) => {
      const drafted = row.locale ? fromDraft[row.locale] : undefined;
      const value = fromPrefix
        ? getValues(`${fromPrefix}.${rowIndex}.value`)
        : drafted || "";
      const nextValue =
        (typeof value === "string" && value) ||
        drafted ||
        row.value ||
        (row.locale === realm.defaultLocale && plainValue ? plainValue : "") ||
        "";
      setValue(`${toPrefix}.${rowIndex}.locale`, row.locale || "");
      setValue(`${toPrefix}.${rowIndex}.value`, nextValue);
      if (row.locale) {
        setDraftValue(toKey, row.locale, nextValue);
      }
    });
    if (fromKey) {
      unregister(`translation.${beerify(fromKey)}`);
    }
    sessionKeys.current.add(toKey);
  };

  const setupForm = (translation: Translation, key: string) => {
    if (!key) {
      return;
    }
    const formPrefix = `translation.${beerify(key)}`;
    translation[key].forEach((row, rowIndex) => {
      const valueKey = `${formPrefix}.${rowIndex}.value`;
      const existing = getValues(valueKey);
      const fromDraft = row.locale
        ? draftByLocale.current[key]?.[row.locale]
        : undefined;
      const fallback =
        row.locale === realm.defaultLocale && plainValue
          ? plainValue
          : t(orgKey) !== orgKey
            ? t(orgKey)
            : "";
      const value =
        (typeof existing === "string" && existing !== ""
          ? existing
          : undefined) ||
        (typeof fromDraft === "string" && fromDraft !== ""
          ? fromDraft
          : undefined) ||
        row.value ||
        fallback ||
        "";
      setValue(`${formPrefix}.${rowIndex}.locale`, row.locale || "");
      setValue(valueKey, value);
      if (row.locale) {
        setDraftValue(key, row.locale, value);
      }
    });
  };

  const commitKey = (value: string = editableKey) => {
    const next = value.trim();
    const previous = committedKey;
    if (next) {
      sessionKeys.current.add(next);
    }
    if (previous && next && previous !== next) {
      migrateValuesToKey(previous, next);
      migrateDraft(previous, next);
    }
    setCommittedKey(next);
    setKeyError(!next);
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

  const handleCancel = () => {
    const snapshot = openSnapshot.current;
    const keepKey = snapshot?.keepKey;

    if (freeForm) {
      clearSessionKeysExcept(keepKey);
    } else if (activeKey && activeKey !== keepKey) {
      unregister(`translation.${beerify(activeKey)}`);
    }

    if (snapshot) {
      draftByLocale.current = structuredClone(snapshot.draftByKey);
      for (const [key, rows] of Object.entries(snapshot.valuesByKey)) {
        if (key && rows) {
          restoreRows(key, rows);
        }
      }
    } else if (keepKey) {
      const serverRows = fetchedByKey.current[keepKey];
      if (serverRows) {
        restoreRows(keepKey, serverRows);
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

    if (previousKey && previousKey !== key) {
      migrateValuesToKey(previousKey, key);
      migrateDraft(previousKey, key);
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
    if (freeForm) {
      await ensureRowsForKey(key, previousKey);
    }

    // Only require a default translation when a default locale is configured.
    // Resolve it from the draft map so filter/pagination cannot hide it.
    if (realm.defaultLocale) {
      const defaultValue = getDefaultLocaleValue(key);
      if (typeof defaultValue !== "string" || defaultValue.trim() === "") {
        setDefaultLocaleError(true);
        return;
      }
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
                  hasNoFooterToolbarPadding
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
                                      value: Boolean(
                                        realm.defaultLocale &&
                                          translation.locale ===
                                            realm.defaultLocale,
                                      ),
                                      message: t("required"),
                                    },
                                    onChange: (event) => {
                                      setDefaultLocaleError(false);
                                      if (activeKey && translation.locale) {
                                        setDraftValue(
                                          activeKey,
                                          translation.locale,
                                          event.target.value,
                                        );
                                      }
                                    },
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
