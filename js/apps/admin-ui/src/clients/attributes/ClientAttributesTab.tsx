import {
  Content,
  ContentVariants,
  InputGroup,
  InputGroupItem,
  InputGroupText,
  PageSection,
  SearchInput,
  TextInput,
} from "@patternfly/react-core";
import { useState } from "react";
import { Controller, useFormContext } from "react-hook-form";
import { useTranslation } from "react-i18next";
import { FormAccess } from "../../components/form/FormAccess";
import { FixedButtonsGroup } from "../../components/form/FixedButtonGroup";
import { KeyValueInput } from "../../components/key-value-form/KeyValueInput";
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

type CustomFieldProps = {
  name: string;
  error: boolean;
  isReadOnly: boolean;
};

// Shows the key without the fixed prefix and stores it with the prefix.
const CustomKeyField = ({ name, isReadOnly }: CustomFieldProps) => {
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

// No "required" rule: save() validates every row, whichever tab is displayed.
const CustomValueField = ({ name, isReadOnly }: CustomFieldProps) => {
  const { t } = useTranslation();

  return (
    <Controller
      name={name}
      render={({ field, fieldState }) => (
        <TextInput
          id={name}
          data-testid="customAttributes-value"
          aria-label={t("value")}
          placeholder={t("valuePlaceholder")}
          value={field.value as string}
          onChange={(_event, value) => field.onChange(value)}
          onBlur={field.onBlur}
          validated={fieldState.error ? "error" : "default"}
          isDisabled={isReadOnly}
        />
      )}
    />
  );
};

// Module-level components keep a stable identity, so typing does not remount the input.
type FieldProps = Omit<CustomFieldProps, "isReadOnly">;
const EditableKeyField = (props: FieldProps) => (
  <CustomKeyField {...props} isReadOnly={false} />
);
const ReadOnlyKeyField = (props: FieldProps) => (
  <CustomKeyField {...props} isReadOnly />
);
const EditableValueField = (props: FieldProps) => (
  <CustomValueField {...props} isReadOnly={false} />
);
const ReadOnlyValueField = (props: FieldProps) => (
  <CustomValueField {...props} isReadOnly />
);

export const ClientAttributesTab = ({
  save,
  reset,
  isReadOnly,
}: ClientAttributesTabProps) => {
  const { t } = useTranslation();
  const { getValues } = useFormContext<FormFields>();
  const [search, setSearch] = useState("");
  const [hiddenKeys, setHiddenKeys] = useState<string[]>([]);

  // Hidden rows are computed when the query changes, not on each keystroke,
  // so a row being edited stays visible.
  const applySearch = (query: string) => {
    setSearch(query);
    setHiddenKeys(
      keysHiddenBySearch(getValues("customAttributes") ?? [], query),
    );
  };

  return (
    <PageSection hasBodyWrapper={false}>
      <Content component={ContentVariants.p}>
        {t("customAttributesHelp")}
      </Content>
      <SearchInput
        data-testid="attributes-search"
        aria-label={t("searchAttributes")}
        placeholder={t("searchAttributes")}
        value={search}
        onChange={(_event, value) => applySearch(value)}
        onClear={() => applySearch("")}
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
          ValueComponent={isReadOnly ? ReadOnlyValueField : EditableValueField}
          filterKeys={hiddenKeys}
          keepActiveRowsVisible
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
