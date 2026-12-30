import type UserRepresentation from "@keycloak/keycloak-admin-client/lib/defs/userRepresentation";
import {
  FormErrorText,
  HelpItem,
  useFetch,
} from "@keycloak/keycloak-ui-shared";
import {
  Label,
  LabelGroup,
  Button,
  FormGroup,
  MenuToggle,
  Select,
  SelectList,
  SelectOption,
  Spinner,
  TextInputGroup,
  TextInputGroupMain,
  TextInputGroupUtilities,
} from "@patternfly/react-core";

import { TimesIcon } from "@patternfly/react-icons";
import { debounce } from "lodash-es";
import { useEffect, useMemo, useRef, useState } from "react";
import { Controller, useFormContext } from "react-hook-form";
import { useTranslation } from "react-i18next";
import { useAdminClient } from "../../admin-client";
import useToggle from "../../utils/useToggle";
import { MissingPolicyReference } from "../MissingPolicyReference";
import type { ComponentProps } from "../dynamic/components";

type UserSelectVariant = "typeaheadMulti" | "typeahead";

type UserSelectProps = Omit<ComponentProps, "convertToName"> & {
  variant?: UserSelectVariant;
  isRequired?: boolean;
  showMissing?: boolean;
};

const USER_SEARCH_LIMIT = 20;
const SHOW_MORE = "show-more";

// The search also matches email and first/last name, so show them alongside
// the username to explain why a user was matched.
const describeUser = ({ firstName, lastName, email }: UserRepresentation) =>
  [[firstName, lastName].filter(Boolean).join(" "), email]
    .filter(Boolean)
    .join(" · ") || undefined;

export const UserSelect = ({
  name,
  label,
  helpText,
  defaultValue,
  isRequired,
  variant = "typeaheadMulti",
  showMissing = false,
}: UserSelectProps) => {
  const { adminClient } = useAdminClient();

  const { t } = useTranslation();
  const {
    control,
    getValues,
    formState: { errors },
  } = useFormContext();
  const values: string[] | undefined = getValues(name!);

  const [open, toggleOpen, setOpen] = useToggle();
  const [selectedUsers, setSelectedUsers] = useState<UserRepresentation[]>([]);
  const [pageUsers, setPageUsers] = useState<UserRepresentation[]>([]);
  const [exactMatch, setExactMatch] = useState<UserRepresentation>();
  const [first, setFirst] = useState(0);
  const [hasMore, setHasMore] = useState(false);
  const [loadingMore, setLoadingMore] = useState(false);
  const [inputValue, setInputValue] = useState("");
  const [search, setSearch] = useState("");
  const textInputRef = useRef<HTMLInputElement>(null);

  const debounceFn = useMemo(
    () =>
      debounce((value: string) => {
        setFirst(0);
        setHasMore(false);
        setLoadingMore(false);
        setPageUsers([]);
        setExactMatch(undefined);
        setSearch(value);
      }, 500),
    [],
  );

  useFetch(
    async () => {
      if (!values) {
        return [];
      }

      const foundUsers = await Promise.all(
        values.map(async (id) => {
          const user = await adminClient.users.findOne({ id });
          return user ?? (showMissing ? { id } : null);
        }),
      );

      return foundUsers.filter((user) => user !== null);
    },
    (users) => {
      setSelectedUsers(users);
      if (variant !== "typeaheadMulti") {
        setInputValue(users[0]?.username || "");
      }
    },
    [values],
  );

  useFetch(
    () =>
      adminClient.users.find({
        search,
        first,
        max: USER_SEARCH_LIMIT + 1,
      }),
    (page) => {
      const more = page.length > USER_SEARCH_LIMIT;
      const nextUsers = more ? page.slice(0, USER_SEARCH_LIMIT) : page;
      setPageUsers((current) =>
        first === 0 ? nextUsers : [...current, ...nextUsers],
      );
      setHasMore(more);
      setLoadingMore(false);
    },
    [search, first],
  );

  useFetch(
    () =>
      search
        ? adminClient.users.find({ username: search, exact: true, max: 1 })
        : Promise.resolve<UserRepresentation[]>([]),
    (matches) => setExactMatch(matches.at(0)),
    [search],
  );

  useEffect(() => {
    if (!values || values.length === 0) {
      setSelectedUsers([]);
      setInputValue("");
    }
  }, [values]);

  const searchedUsers = useMemo(() => {
    if (!exactMatch) {
      return pageUsers;
    }
    return [
      exactMatch,
      ...pageUsers.filter((user) => user.id !== exactMatch.id),
    ];
  }, [exactMatch, pageUsers]);

  const users = useMemo(
    () => [...selectedUsers, ...searchedUsers],
    [selectedUsers, searchedUsers],
  );

  const convert = (users: UserRepresentation[]) =>
    users.map((option) => (
      <SelectOption
        key={option.id}
        value={option.id}
        selected={values?.includes(option.id!)}
        description={describeUser(option)}
      >
        {option.username}
      </SelectOption>
    ));

  return (
    <FormGroup
      label={t(label!)}
      isRequired={isRequired}
      labelHelp={
        <HelpItem
          helpText={
            <>
              <p>{helpText}</p>
              <p className="pf-v6-u-mt-sm">{t("userSelectSearchHelp")}</p>
            </>
          }
          fieldLabelId={t(label!)}
        />
      }
      fieldId={name!}
    >
      <Controller
        name={name!}
        defaultValue={defaultValue}
        control={control}
        rules={
          isRequired && variant === "typeaheadMulti"
            ? { validate: (value) => value.length > 0 }
            : { required: isRequired }
        }
        render={({ field }) => (
          <Select
            id={name!}
            isScrollable
            maxMenuHeight="300px"
            onOpenChange={toggleOpen}
            toggle={(ref) => (
              <MenuToggle
                data-testid={name!}
                ref={ref}
                variant="typeahead"
                onClick={toggleOpen}
                isExpanded={open}
                isFullWidth
                status={errors[name!] ? "danger" : undefined}
              >
                <TextInputGroup isPlain>
                  <TextInputGroupMain
                    value={inputValue}
                    onClick={toggleOpen}
                    onChange={(_, value) => {
                      setOpen(true);
                      setInputValue(value);
                      debounceFn(value);
                    }}
                    autoComplete="off"
                    innerRef={textInputRef}
                    placeholderText={t("selectAUser")}
                    {...(field.value && {
                      "aria-activedescendant": field.value,
                    })}
                    role="combobox"
                    isExpanded={open}
                    aria-controls="select-create-typeahead-listbox"
                  >
                    {variant === "typeaheadMulti" &&
                      Array.isArray(field.value) && (
                        <LabelGroup aria-label="Current selections">
                          {field.value.map(
                            (selection: string, index: number) => (
                              <Label
                                variant="outline"
                                key={index}
                                onClose={(ev) => {
                                  ev.stopPropagation();
                                  field.onChange(
                                    field.value.filter(
                                      (item: string) => item !== selection,
                                    ),
                                  );
                                }}
                              >
                                {users.find((u) => u.id === selection)
                                  ?.username ??
                                  (showMissing &&
                                    selectedUsers.some(
                                      (user) => user.id === selection,
                                    ) && (
                                      <MissingPolicyReference
                                        id={selection}
                                        label={t("missingUser")}
                                      />
                                    ))}
                              </Label>
                            ),
                          )}
                        </LabelGroup>
                      )}
                  </TextInputGroupMain>
                  <TextInputGroupUtilities>
                    {!!search && (
                      <Button
                        icon={<TimesIcon aria-hidden />}
                        variant="plain"
                        onClick={() => {
                          debounceFn.cancel();
                          setInputValue("");
                          setFirst(0);
                          setHasMore(false);
                          setLoadingMore(false);
                          setPageUsers([]);
                          setExactMatch(undefined);
                          setSearch("");
                          field.onChange([]);
                          textInputRef.current?.focus();
                        }}
                        aria-label="Clear input value"
                      />
                    )}
                  </TextInputGroupUtilities>
                </TextInputGroup>
              </MenuToggle>
            )}
            isOpen={open}
            selected={field.value}
            onSelect={(_, v) => {
              const option = v?.toString();
              if (option === SHOW_MORE) {
                setLoadingMore(true);
                setFirst((f) => f + USER_SEARCH_LIMIT);
                return;
              }
              if (variant !== "typeaheadMulti") {
                const removed = field.value.includes(option);

                if (removed) {
                  field.onChange([]);
                } else {
                  field.onChange([option]);
                }

                setInputValue(
                  removed
                    ? ""
                    : users.find((u) => u.id === option)?.username || "",
                );
                setOpen(false);
              } else {
                const changedValue = field.value.find(
                  (v: string) => v === option,
                )
                  ? field.value.filter((v: string) => v !== option)
                  : [...field.value, option];
                field.onChange(changedValue);
              }
            }}
            aria-label={t(name!)}
          >
            <SelectList>
              {convert(searchedUsers)}
              {hasMore && (
                <SelectOption
                  key={SHOW_MORE}
                  value={SHOW_MORE}
                  isDisabled={loadingMore}
                  aria-label={
                    loadingMore ? t("spinnerLoading") : t("showMoreUsers")
                  }
                >
                  {loadingMore ? (
                    <>
                      <Spinner size="sm" /> {t("spinnerLoading")}
                    </>
                  ) : (
                    t("showMore")
                  )}
                </SelectOption>
              )}
            </SelectList>
          </Select>
        )}
      />
      {errors[name!] && <FormErrorText message={t("required")} />}
    </FormGroup>
  );
};
