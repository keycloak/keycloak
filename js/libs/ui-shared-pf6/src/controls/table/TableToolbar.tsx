import {
  Divider,
  InputGroup,
  SearchInput,
  Toolbar,
  ToolbarContent,
  ToolbarItem,
} from "@patternfly/react-core";
import { KeyboardEvent, PropsWithChildren, ReactNode, useState } from "react";
import { useTranslation } from "react-i18next";

type TableToolbarProps = {
  showDivider?: boolean;
  toolbarItem?: ReactNode;
  subToolbar?: ReactNode;
  toolbarItemFooter?: ReactNode;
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

  const handleKeyDown = (e: KeyboardEvent<HTMLInputElement>) => {
    if (e.key === "Enter") {
      onSearch(searchValue);
    }
  };

  return (
    <>
      <Toolbar data-testid="table-toolbar">
        <ToolbarContent>
          {inputGroupName && (
            <ToolbarItem>
              <InputGroup data-testid={inputGroupName}>
                {searchTypeComponent}
                {inputGroupPlaceholder && (
                  <SearchInput
                    data-testid="table-search-input"
                    placeholder={inputGroupPlaceholder}
                    aria-label={t("search")}
                    value={searchValue}
                    onChange={(_, value) => setSearchValue(value)}
                    onSearch={() => onSearch(searchValue)}
                    onKeyDown={handleKeyDown}
                    onClear={() => onSearch("")}
                  />
                )}
              </InputGroup>
            </ToolbarItem>
          )}
          {toolbarItem}
        </ToolbarContent>
      </Toolbar>
      {subToolbar && (
        <Toolbar>
          <ToolbarContent>{subToolbar}</ToolbarContent>
        </Toolbar>
      )}
      {showDivider && <Divider />}
      {children}
      {toolbarItemFooter && <Toolbar>{toolbarItemFooter}</Toolbar>}
    </>
  );
};
