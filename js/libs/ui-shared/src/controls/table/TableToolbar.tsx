import {
  Divider,
  InputGroup,
  InputGroupItem,
  SearchInput,
  Toolbar,
  ToolbarContent,
  ToolbarItem,
} from "@patternfly/react-core";
import { PropsWithChildren, ReactNode, useState } from "react";
import { useTranslation } from "react-i18next";

const toolbarInset = { default: "insetLg" } as const;

type TableToolbarProps = {
  showDivider?: boolean;
  toolbarItem?: ReactNode;
  subToolbar?: ReactNode;
  toolbarItemFooter?: ReactNode;
  hasNoFooterToolbarPadding?: boolean;
  searchTypeComponent?: ReactNode;
  inputGroupName?: string;
  inputGroupPlaceholder?: string;
  inputGroupValue?: string;
  inputGroupOnChange?: (value: string) => void;
  inputGroupOnEnter?: (value: string) => void;
};

export const TableToolbar = ({
  showDivider = true,
  toolbarItem,
  subToolbar,
  toolbarItemFooter,
  hasNoFooterToolbarPadding,
  children,
  searchTypeComponent,
  inputGroupName,
  inputGroupPlaceholder,
  inputGroupValue,
  inputGroupOnChange,
  inputGroupOnEnter,
}: PropsWithChildren<TableToolbarProps>) => {
  const { t } = useTranslation();
  const [localSearchValue, setLocalSearchValue] = useState("");
  const searchValue = inputGroupValue ?? localSearchValue;
  const setSearchValue = inputGroupOnChange ?? setLocalSearchValue;

  const onSearch = (value: string) => {
    const term = value.trim();
    setSearchValue(term);
    inputGroupOnEnter?.(term);
  };

  // Keep the table controls and content together inside a PageSection.
  return (
    <div>
      <Toolbar
        data-testid="table-toolbar"
        inset={toolbarInset}
        className="pf-v6-u-pt-md"
      >
        <ToolbarContent alignItems="center">
          {inputGroupName && (
            <ToolbarItem>
              <InputGroup data-testid={inputGroupName}>
                {searchTypeComponent && (
                  <InputGroupItem>{searchTypeComponent}</InputGroupItem>
                )}
                {inputGroupPlaceholder && (
                  <InputGroupItem isFill>
                    <SearchInput
                      data-testid="table-search-input"
                      placeholder={inputGroupPlaceholder}
                      aria-label={t("search")}
                      value={searchValue}
                      onChange={(_, value) => setSearchValue(value)}
                      onSearch={(_, value) => onSearch(value)}
                      onClear={() => onSearch("")}
                    />
                  </InputGroupItem>
                )}
              </InputGroup>
            </ToolbarItem>
          )}
          {toolbarItem}
        </ToolbarContent>
      </Toolbar>
      {subToolbar && (
        <Toolbar inset={toolbarInset}>
          <ToolbarContent>{subToolbar}</ToolbarContent>
        </Toolbar>
      )}
      {showDivider && <Divider />}
      {children}
      {toolbarItemFooter && (
        <Toolbar inset={toolbarInset} hasNoPadding={hasNoFooterToolbarPadding}>
          <ToolbarContent>{toolbarItemFooter}</ToolbarContent>
        </Toolbar>
      )}
    </div>
  );
};
