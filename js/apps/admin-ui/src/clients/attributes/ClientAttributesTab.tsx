import {
  InputGroup,
  InputGroupItem,
  InputGroupText,
  PageSection,
  SearchInput,
  Text,
  TextInput,
  TextVariants,
} from "@patternfly/react-core";
import { useState } from "react";
import { Controller, useFormContext, useWatch } from "react-hook-form";
import { useTranslation } from "react-i18next";
import { FormAccess } from "../../components/form/FormAccess";
import { FixedButtonsGroup } from "../../components/form/FixedButtonGroup";
import { KeyValueInput } from "../../components/key-value-form/KeyValueInput";
import type { KeyValueType } from "../../components/key-value-form/key-value-convert";
import type { FormFields } from "../ClientDetails";
import {
  CUSTOM_ATTRIBUTE_PREFIX,
  keysHiddenBySearch,
  toDisplayKey,
  toStoredKey,
} from "./clientAttributes";

type ClientAttributesTabProps = {
  save: () => void;
  reset: () => void;
  isReadOnly: boolean;
};

type CustomKeyFieldProps = {
  name: string;
  error: boolean;
  isReadOnly: boolean;
};

// Shows the key without the fixed prefix and stores it with the prefix.
const CustomKeyField = ({ name, isReadOnly }: CustomKeyFieldProps) => {
  const { t } = useTranslation();
  const prefixId = `${name}-prefix`;

  return (
    <Controller
      name={name}
      render={({ field, fieldState }) => (
        <InputGroup>
          <InputGroupText id={prefixId}>
            {CUSTOM_ATTRIBUTE_PREFIX}
          </InputGroupText>
          <InputGroupItem isFill>
            <TextInput
              id={name}
              data-testid="customAttributes-key"
              aria-label={t("key")}
              aria-describedby={prefixId}
              value={toDisplayKey(field.value as string)}
              onChange={(_event, value) => field.onChange(toStoredKey(value))}
              onBlur={field.onBlur}
              validated={fieldState.error ? "error" : "default"}
              isDisabled={isReadOnly}
            />
          </InputGroupItem>
        </InputGroup>
      )}
    />
  );
};

// Module-level components keep a stable identity, so typing does not remount the input.
const EditableKeyField = (props: Omit<CustomKeyFieldProps, "isReadOnly">) => (
  <CustomKeyField {...props} isReadOnly={false} />
);
const ReadOnlyKeyField = (props: Omit<CustomKeyFieldProps, "isReadOnly">) => (
  <CustomKeyField {...props} isReadOnly />
);

export const ClientAttributesTab = ({
  save,
  reset,
  isReadOnly,
}: ClientAttributesTabProps) => {
  const { t } = useTranslation();
  const { control } = useFormContext<FormFields>();
  const [search, setSearch] = useState("");
  const customAttributes: KeyValueType[] =
    useWatch({ control, name: "customAttributes" }) ?? [];

  return (
    <PageSection variant="light">
      <Text component={TextVariants.p}>{t("customAttributesHelp")}</Text>
      <SearchInput
        data-testid="attributes-search"
        aria-label={t("searchAttributes")}
        placeholder={t("searchAttributes")}
        value={search}
        onChange={(_event, value) => setSearch(value)}
        onClear={() => setSearch("")}
      />
      <FormAccess
        role="manage-clients"
        fineGrainedAccess={!isReadOnly}
        isReadOnly={isReadOnly}
      >
        <KeyValueInput
          name="customAttributes"
          label="attributes"
          isDisabled={isReadOnly}
          KeyComponent={isReadOnly ? ReadOnlyKeyField : EditableKeyField}
          filterKeys={keysHiddenBySearch(customAttributes, search)}
        />
        <FixedButtonsGroup
          name="attributes"
          save={save}
          reset={reset}
          isDisabled={isReadOnly}
        />
      </FormAccess>
    </PageSection>
  );
};
