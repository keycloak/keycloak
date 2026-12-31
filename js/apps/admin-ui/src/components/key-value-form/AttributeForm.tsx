import type RoleRepresentation from "@keycloak/keycloak-admin-client/lib/defs/roleRepresentation";
import {
  FormProvider,
  useWatch,
  type FieldPath,
  type UseFormReturn,
} from "react-hook-form";

import { FormAccess } from "../form/FormAccess";
import type { KeyValueType } from "./key-value-convert";
import { KeyValueInput } from "./KeyValueInput";
import { FixedButtonsGroup } from "../form/FixedButtonGroup";

export type AttributeForm = Omit<RoleRepresentation, "attributes"> & {
  attributes?: KeyValueType[];
};

export type AttributesFormProps = {
  form: UseFormReturn<AttributeForm>;
  hasSavedAttributes: boolean;
  save?: (model: AttributeForm) => void;
  reset?: () => void;
  fineGrainedAccess?: boolean;
  name?: string;
  isDisabled?: boolean;
};

export const AttributesForm = ({
  form,
  hasSavedAttributes,
  reset,
  save,
  fineGrainedAccess,
  name = "attributes",
  isDisabled = false,
}: AttributesFormProps) => {
  const { handleSubmit } = form;
  const hasAttributes = useWatch({
    control: form.control,
    name: name as FieldPath<AttributeForm>,
    compute: (attributes) => Array.isArray(attributes) && attributes.length > 0,
  });
  const showActions = (save || reset) && (hasAttributes || hasSavedAttributes);

  return (
    <FormAccess
      role="manage-realm"
      className={showActions ? "pf-v6-u-pb-2xl" : undefined}
      maxWidth={hasAttributes ? undefined : "100%"}
      onSubmit={save ? handleSubmit(save) : undefined}
      fineGrainedAccess={fineGrainedAccess}
    >
      <FormProvider {...form}>
        <KeyValueInput
          name={name}
          isDisabled={isDisabled}
          isEmptyStateCompact={false}
        />
      </FormProvider>
      {showActions && (
        <FixedButtonsGroup
          name="attributes"
          reset={reset}
          isSubmit
          isDisabled={isDisabled}
        />
      )}
    </FormAccess>
  );
};
