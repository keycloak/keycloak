import {
  FormHelperText,
  HelperText,
  HelperTextItem,
  TextInput,
  TextInputProps,
  ValidatedOptions,
} from "@patternfly/react-core";
import { ReactNode, useId } from "react";
import {
  FieldPath,
  FieldValues,
  PathValue,
  UseControllerProps,
  useController,
} from "react-hook-form";
import { getRuleValue } from "../utils/getRuleValue";
import { FormLabel } from "./FormLabel";

export type TextControlProps<
  T extends FieldValues,
  P extends FieldPath<T> = FieldPath<T>,
> = UseControllerProps<T, P> &
  Omit<TextInputProps, "name" | "isRequired" | "required"> & {
    label: string;
    labelIcon?: string | ReactNode;
    isDisabled?: boolean;
    helperText?: string;
    "data-testid"?: string;
    type?: string;
  };

export const TextControl = <
  T extends FieldValues,
  P extends FieldPath<T> = FieldPath<T>,
>(
  props: TextControlProps<T, P>,
) => {
  const {
    labelIcon,
    helperText,
    label,
    name,
    id = name,
    rules,
    defaultValue: defaultValueProp,
    control,
    shouldUnregister,
    disabled,
    isDisabled,
    "aria-describedby": describedBy,
    "data-testid": dataTestId,
    ...rest
  } = props;
  const required = !!getRuleValue(rules?.required);
  const defaultValue = defaultValueProp ?? ("" as PathValue<T, P>);

  const { field, fieldState } = useController({
    name,
    rules,
    defaultValue,
    control,
    shouldUnregister,
    disabled,
  });

  const descriptionId = useId();
  const helperId = helperText ? `${descriptionId}-helper` : undefined;
  const errorId = fieldState.error?.message
    ? `${descriptionId}-error`
    : undefined;

  return (
    <FormLabel
      id={id}
      name={name}
      label={label}
      labelIcon={labelIcon}
      isRequired={required}
      error={fieldState.error}
      errorId={errorId}
    >
      <TextInput
        isRequired={required}
        id={id}
        aria-describedby={
          [describedBy, helperId, errorId].filter(Boolean).join(" ") ||
          undefined
        }
        data-testid={dataTestId || name}
        validated={
          fieldState.error ? ValidatedOptions.error : ValidatedOptions.default
        }
        isDisabled={isDisabled}
        {...rest}
        {...field}
      />
      {helperText && (
        <FormHelperText id={helperId}>
          <HelperText>
            <HelperTextItem>{helperText}</HelperTextItem>
          </HelperText>
        </FormHelperText>
      )}
    </FormLabel>
  );
};
