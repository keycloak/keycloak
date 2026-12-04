import { Chip, ChipGroup, SelectOption } from "@patternfly/react-core";
import { useState } from "react";
import { Controller, ControllerRenderProps } from "react-hook-form";
import { KeycloakSelect, SelectVariant } from "../select/KeycloakSelect";
import { OptionLabel, UserProfileFieldProps } from "./UserProfileFields";
import { UserProfileGroup } from "./UserProfileGroup";
import {
  UserFormFields,
  asStringArray,
  fieldName,
  getAttributeOptions,
  label,
} from "./utils";

export const SelectComponent = (props: UserProfileFieldProps) => {
  const { t, form, inputType, attribute } = props;
  const [open, setOpen] = useState(false);
  const [filter, setFilter] = useState("");
  const isMultiValue = inputType === "multiselect";

  const setValue = (
    value: string,
    field: ControllerRenderProps<UserFormFields>,
  ) => {
    if (isMultiValue) {
      const current = asStringArray(field.value);
      if (current.includes(value)) {
        field.onChange(current.filter((item) => item !== value));
      } else {
        field.onChange([...current, value]);
      }
    } else {
      field.onChange(value === field.value ? "" : value);
    }
  };

  const options = getAttributeOptions(attribute);

  const optionLabel =
    (attribute.annotations?.["inputOptionLabels"] as OptionLabel) || {};
  const prefix = attribute.annotations?.[
    "inputOptionLabelsI18nPrefix"
  ] as string;

  const fetchLabel = (option: string) =>
    label(props.t, optionLabel[option], option, prefix);

  const convertOptions = (selected: string | string[]) =>
    options
      .filter((o) =>
        fetchLabel(o)!.toLowerCase().includes(filter.toLowerCase()),
      )
      .map((option) => (
        <SelectOption
          selected={
            Array.isArray(selected)
              ? selected.includes(option)
              : selected === option
          }
          key={option}
          value={option}
        >
          {fetchLabel(option)}
        </SelectOption>
      ));

  return (
    <UserProfileGroup {...props}>
      <Controller
        name={fieldName(attribute.name)}
        defaultValue={
          isMultiValue
            ? asStringArray(attribute.defaultValue)
            : attribute.defaultValue
        }
        control={form.control}
        render={({ field }) => {
          const selectedValues = isMultiValue
            ? asStringArray(field.value)
            : field.value;

          return (
            <KeycloakSelect
              toggleId={attribute.name}
              onToggle={(b) => setOpen(b)}
              onClear={() => field.onChange(isMultiValue ? [] : "")}
              onSelect={(value) => {
                const option = value.toString();
                setValue(option, field);
                if (!isMultiValue) {
                  setOpen(false);
                }
              }}
              selections={
                isMultiValue
                  ? selectedValues
                  : fetchLabel(field.value as string)
              }
              // Chips must remove by option key, but display inputOptionLabels.
              // Passing labels as selections made chip clicks toggle/add the label
              // string instead of removing the selected option key.
              chipGroupComponent={
                isMultiValue ? (
                  <ChipGroup>
                    {selectedValues.map((option: string) => (
                      <Chip
                        key={option}
                        onClick={(event) => {
                          event.stopPropagation();
                          setValue(option, field);
                        }}
                      >
                        {fetchLabel(option)}
                      </Chip>
                    ))}
                  </ChipGroup>
                ) : undefined
              }
              variant={
                isMultiValue
                  ? SelectVariant.typeaheadMulti
                  : options.length >= 10
                    ? SelectVariant.typeahead
                    : SelectVariant.single
              }
              aria-label={t("selectOne")}
              isOpen={open}
              isDisabled={attribute.readOnly}
              onFilter={(value) => {
                setFilter(value);
                return convertOptions(selectedValues);
              }}
            >
              {convertOptions(selectedValues)}
            </KeycloakSelect>
          );
        }}
      />
    </UserProfileGroup>
  );
};
