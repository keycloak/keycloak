import {
  TextArea,
  TextAreaProps,
  ValidatedOptions,
} from "@patternfly/react-core";
import {
  FieldPath,
  FieldValues,
  PathValue,
  UseControllerProps,
  useController,
} from "react-hook-form";

import { FormLabel } from "./FormLabel";

export type TextAreaControlProps<
  T extends FieldValues,
  P extends FieldPath<T> = FieldPath<T>,
> = UseControllerProps<T, P> &
  TextAreaProps & {
    label: string;
    labelIcon?: string;
    isDisabled?: boolean;
  };

export const TextAreaControl = <
  T extends FieldValues,
  P extends FieldPath<T> = FieldPath<T>,
>({
  name,
  label,
  labelIcon,
  rules,
  control,
  shouldUnregister,
  disabled,
  exact,
  defaultValue,
  ...textAreaProps
}: TextAreaControlProps<T, P>) => {
  const required = !!rules?.required;
  const { field, fieldState } = useController({
    name,
    rules,
    control,
    shouldUnregister,
    disabled,
    exact,
    defaultValue: defaultValue ?? ("" as PathValue<T, P>),
  });

  return (
    <FormLabel
      isRequired={required}
      label={label}
      labelIcon={labelIcon}
      name={name}
      error={fieldState.error}
    >
      <TextArea
        isRequired={required}
        id={name}
        data-testid={name}
        validated={
          fieldState.error ? ValidatedOptions.error : ValidatedOptions.default
        }
        {...textAreaProps}
        {...field}
      />
    </FormLabel>
  );
};
