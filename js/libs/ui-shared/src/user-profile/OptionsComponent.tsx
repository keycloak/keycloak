import { Checkbox, Radio } from "@patternfly/react-core";
import { Controller } from "react-hook-form";
import { OptionLabel, UserProfileFieldProps } from "./UserProfileFields";
import { UserProfileGroup } from "./UserProfileGroup";
import {
  asStringArray,
  fieldName,
  getAttributeOptions,
  isRequiredAttribute,
  label,
} from "./utils";

export const OptionComponent = (props: UserProfileFieldProps) => {
  const { form, inputType, attribute } = props;
  const isRequired = isRequiredAttribute(attribute);
  const isMultiSelect = inputType.startsWith("multiselect");
  const Component = isMultiSelect ? Checkbox : Radio;
  const options = getAttributeOptions(attribute);

  const optionLabel =
    (attribute.annotations?.["inputOptionLabels"] as OptionLabel) || {};
  const prefix = attribute.annotations?.[
    "inputOptionLabelsI18nPrefix"
  ] as string;

  return (
    <UserProfileGroup {...props}>
      <Controller
        name={fieldName(attribute.name)}
        control={form.control}
        defaultValue={
          isMultiSelect
            ? asStringArray(attribute.defaultValue)
            : attribute.defaultValue
        }
        render={({ field }) => {
          const selectedValues = asStringArray(field.value);

          return (
            <>
              {options.map((option) => (
                <Component
                  key={option}
                  id={option}
                  data-testid={option}
                  label={label(props.t, optionLabel[option], option, prefix)}
                  value={option}
                  isChecked={selectedValues.includes(option)}
                  onChange={() => {
                    if (isMultiSelect) {
                      if (selectedValues.includes(option)) {
                        field.onChange(
                          selectedValues.filter((item) => item !== option),
                        );
                      } else {
                        field.onChange([...selectedValues, option]);
                      }
                    } else {
                      field.onChange([option]);
                    }
                  }}
                  readOnly={attribute.readOnly}
                  isRequired={isRequired}
                />
              ))}
            </>
          );
        }}
      />
    </UserProfileGroup>
  );
};
