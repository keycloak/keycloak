import {
  Button,
  ButtonVariant,
  Skeleton,
  ToolbarItem,
} from "@patternfly/react-core";
import { SyncAltIcon } from "@patternfly/react-icons";
import type { SVGIconProps } from "@patternfly/react-icons/dist/js/createIcon";
import {
  ActionsColumn,
  ExpandableRowContent,
  IAction,
  IActions,
  IActionsResolver,
  IFormatter,
  IRow,
  IRowCell,
  ITransform,
  Table,
  TableProps,
  TableVariant,
  Tbody,
  Td,
  Th,
  Thead,
  Tr,
} from "@patternfly/react-table";
import { cloneDeep, get, intersectionBy } from "lodash-es";
import {
  ComponentClass,
  ReactNode,
  isValidElement,
  useEffect,
  useId,
  useMemo,
  useRef,
  useState,
  type JSX,
} from "react";
import { useTranslation } from "react-i18next";
import { useFetch } from "../../utils/useFetch";
import { useStoredState } from "../../utils/useStoredState";
import { ListEmptyState } from "./ListEmptyState";
import { PaginatingTableToolbar } from "./PaginatingTableToolbar";

const SKELETON_ROW_COUNT = 5;
const SKELETON_WIDTHS = ["65%", "45%", "80%", "55%", "70%"] as const;

type DataTableSkeletonProps = {
  ariaLabelKey: string;
  columns: { name: string; displayKey?: string }[];
  canSelect?: boolean;
  canSelectAll?: boolean;
  hasExpand?: boolean;
  isNotCompact?: boolean;
  rowCount?: number;
};

function DataTableSkeleton({
  ariaLabelKey,
  columns,
  canSelect = false,
  canSelectAll = false,
  hasExpand = false,
  isNotCompact = false,
  rowCount = SKELETON_ROW_COUNT,
}: DataTableSkeletonProps) {
  const { t } = useTranslation();
  const columnLabels = columns.map((column) =>
    t(column.displayKey || column.name),
  );

  return (
    <Table
      variant={isNotCompact ? undefined : TableVariant.compact}
      aria-label={t(ariaLabelKey)}
      aria-busy="true"
      data-testid="data-table-skeleton"
    >
      <Thead>
        <Tr>
          {hasExpand && <Th screenReaderText={t("expandRow")} />}
          {(canSelectAll || canSelect) && (
            <Th screenReaderText={t("selectAll")} />
          )}
          {columns.map((column, index) => (
            <Th
              screenReaderText={columnLabels[index] ? undefined : t("loading")}
              key={column.displayKey || column.name}
            >
              {columnLabels[index]}
            </Th>
          ))}
        </Tr>
      </Thead>
      <Tbody>
        {Array.from({ length: rowCount }, (_, rowIndex) => (
          <Tr key={rowIndex}>
            {hasExpand && (
              <Td>
                <Skeleton width="24px" height="24px" />
              </Td>
            )}
            {(canSelectAll || canSelect) && (
              <Td>
                <Skeleton shape="square" width="16px" height="16px" />
              </Td>
            )}
            {columns.map((column, colIndex) => (
              <Td
                key={column.displayKey || column.name}
                dataLabel={columnLabels[colIndex]}
              >
                <Skeleton
                  fontSize="md"
                  width={SKELETON_WIDTHS[colIndex % SKELETON_WIDTHS.length]}
                  screenreaderText={
                    rowIndex === 0 && colIndex === 0
                      ? t("spinnerLoading")
                      : undefined
                  }
                />
              </Td>
            ))}
          </Tr>
        ))}
      </Tbody>
    </Table>
  );
}

type TitleCell = { title: JSX.Element };
type Cell<T> = keyof T | JSX.Element | TitleCell;

type BaseRow<T> = {
  data: T;
  cells: Cell<T>[];
};

type Row<T> = BaseRow<T> & {
  selected: boolean;
  isOpen?: boolean;
  disableSelection: boolean;
  disableActions: boolean;
};

type SubRow<T> = BaseRow<T> & {
  parent: number;
};

type DataTableProps<T> = {
  ariaLabelKey: string;
  columns: Field<T>[];
  rows: (Row<T> | SubRow<T>)[];
  actions?: IActions;
  actionResolver?: IActionsResolver;
  selected?: T[];
  onSelect?: (value: T[]) => void;
  onCollapse?: (isOpen: boolean, rowIndex: number) => void;
  canSelectAll: boolean;
  canSelect: boolean;
  isNotCompact?: boolean;
  isRadio?: boolean;
  /** Changes when paginated/search results change so index-based expand state resets. */
  resultsKey?: string;
};

type CellRendererProps = {
  row: IRow;
  index?: number;
  actions?: IActions;
  actionResolver?: IActionsResolver;
};

const isRow = (c: ReactNode | IRowCell): c is IRowCell =>
  !!c && (c as IRowCell).title !== undefined;

const CellRenderer = ({
  row,
  index,
  actions,
  actionResolver,
  columnLabels,
}: CellRendererProps & { columnLabels: string[] }) => {
  const items = actions || actionResolver?.(row, {});
  return (
    <>
      {row.cells!.map((c, i) => (
        <Td key={`cell-${i}`} dataLabel={columnLabels[i]} modifier="breakWord">
          {(isRow(c) ? c.title : c) as ReactNode}
        </Td>
      ))}
      {items && items.length > 0 && !row.disableActions && (
        <Td isActionCell>
          <ActionsColumn items={items} extraData={{ rowIndex: index }} />
        </Td>
      )}
    </>
  );
};

const ExpandableRowRenderer = ({ row }: CellRendererProps) =>
  row.cells!.map((c, i) => (
    <div key={`cell-${i}`}>{(isRow(c) ? c.title : c) as ReactNode}</div>
  ));

function DataTable<T>({
  columns,
  rows,
  actions,
  actionResolver,
  ariaLabelKey,
  selected,
  onSelect,
  onCollapse,
  canSelectAll,
  canSelect,
  isNotCompact,
  isRadio,
  resultsKey,
  ...props
}: DataTableProps<T>) {
  const { t } = useTranslation();
  const columnLabels = columns.map((column) =>
    t(column.displayKey || column.name),
  );
  const [selectedRows, setSelectedRows] = useState<T[]>(selected || []);
  const [expandedRows, setExpandedRows] = useState<boolean[]>([]);

  // Expansion is stored by row index; clear it when the page of results changes
  // so "Next" does not leave an unrelated row expanded.
  useEffect(() => {
    setExpandedRows([]);
  }, [resultsKey]);

  const rowsSelectedOnPage = useMemo(
    () =>
      intersectionBy(
        selectedRows,
        rows.map((row) => row.data),
        "id",
      ),
    [selectedRows, rows],
  );

  const selectableRows = useMemo(
    () =>
      rows.filter(
        (row) =>
          "data" in row &&
          (!("disableSelection" in row) || !row.disableSelection),
      ),
    [rows],
  );

  useEffect(() => {
    if (canSelectAll) {
      const selectAllCheckbox = document.getElementsByName("check-all").item(0);
      // eslint-disable-next-line @typescript-eslint/no-unnecessary-condition -- DOM query can return null at runtime
      if (selectAllCheckbox) {
        const checkbox = selectAllCheckbox as HTMLInputElement;
        checkbox.indeterminate =
          rowsSelectedOnPage.length < selectableRows.length &&
          rowsSelectedOnPage.length > 0;
      }
    }
  }, [
    selectedRows,
    canSelectAll,
    rows,
    selectableRows.length,
    rowsSelectedOnPage.length,
  ]);

  const updateSelectedRows = (selected: T[]) => {
    setSelectedRows(selected);
    onSelect?.(selected);
  };

  const updateState = (rowIndex: number, isSelected: boolean) => {
    if (isRadio) {
      const selectedRow = isSelected ? [rows[rowIndex].data] : [];
      updateSelectedRows(selectedRow);
    } else {
      if (rowIndex === -1) {
        const rowsSelectedOnPageIds = rowsSelectedOnPage.map((v) =>
          get(v, "id"),
        );
        updateSelectedRows(
          isSelected
            ? [...selectedRows, ...selectableRows.map((row) => row.data)]
            : selectedRows.filter(
                (v) => !rowsSelectedOnPageIds.includes(get(v, "id")),
              ),
        );
      } else {
        if (isSelected) {
          updateSelectedRows([...selectedRows, rows[rowIndex].data]);
        } else {
          updateSelectedRows(
            selectedRows.filter(
              (v) => get(v, "id") !== (rows[rowIndex] as IRow).data.id,
            ),
          );
        }
      }
    }
  };

  return (
    <Table
      {...props}
      variant={isNotCompact ? undefined : TableVariant.compact}
      aria-label={t(ariaLabelKey)}
    >
      <Thead>
        <Tr>
          {onCollapse && <Th screenReaderText={t("expandRow")} />}
          {canSelectAll && (
            <Th
              screenReaderText={t("selectAll")}
              select={
                !isRadio
                  ? {
                      onSelect: (_, isSelected) => {
                        updateState(-1, isSelected);
                      },
                      isSelected:
                        rowsSelectedOnPage.length === selectableRows.length &&
                        rowsSelectedOnPage.length > 0,
                      isDisabled: selectableRows.length === 0,
                    }
                  : undefined
              }
            />
          )}
          {columns.map((column, index) => (
            <Th
              screenReaderText={
                columnLabels[index] ? undefined : t("expandRow")
              }
              key={column.displayKey || column.name}
              className={column.transforms?.[0]().className}
            >
              {columnLabels[index]}
            </Th>
          ))}
        </Tr>
      </Thead>
      {!onCollapse ? (
        <Tbody>
          {(rows as IRow[]).map((row, index) => (
            <Tr key={index} isExpanded={expandedRows[index]}>
              {canSelect && (
                <Td
                  select={{
                    rowIndex: index,
                    onSelect: (_, isSelected, rowIndex) => {
                      updateState(rowIndex, isSelected);
                    },
                    isSelected: !!selectedRows.find(
                      (v) => get(v, "id") === row.data.id,
                    ),
                    variant: isRadio ? "radio" : "checkbox",
                    isDisabled: row.disableSelection,
                  }}
                />
              )}
              <CellRenderer
                row={row}
                columnLabels={columnLabels}
                index={index}
                actions={actions}
                actionResolver={actionResolver}
              />
            </Tr>
          ))}
        </Tbody>
      ) : (
        (rows as IRow[]).map((row, index) => (
          <Tbody key={index}>
            {index % 2 === 0 ? (
              <Tr>
                <Td
                  expand={
                    rows[index + 1].cells.length === 0
                      ? undefined
                      : {
                          isExpanded: expandedRows[index] ?? false,
                          rowIndex: index,
                          expandId: "expandable-row-",
                          onToggle: (_, rowIndex, isOpen) => {
                            onCollapse(isOpen, rowIndex);
                            const expand = [...expandedRows];
                            expand[index] = isOpen;
                            setExpandedRows(expand);
                          },
                        }
                  }
                />
                <CellRenderer
                  row={row}
                  columnLabels={columnLabels}
                  index={index}
                  actions={actions}
                  actionResolver={actionResolver}
                />
              </Tr>
            ) : (
              <Tr isExpanded={expandedRows[index - 1] ?? false}>
                <Td />
                <Td colSpan={columns.length}>
                  <ExpandableRowContent>
                    <ExpandableRowRenderer row={row} />
                  </ExpandableRowContent>
                </Td>
              </Tr>
            )}
          </Tbody>
        ))
      )}
    </Table>
  );
}

export type Field<T> = {
  name: string;
  displayKey?: string;
  cellFormatters?: IFormatter[];
  transforms?: ITransform[];
  cellRenderer?: (row: T) => JSX.Element | string;
};

export type DetailField<T> = {
  name: string;
  enabled?: (row: T) => boolean;
  cellRenderer?: (row: T) => JSX.Element | string;
};

export type Action<T> = IAction & {
  onRowClick?: (row: T) => Promise<boolean | void> | void;
};

export type LoaderFunction<T> = (
  first?: number,
  max?: number,
  search?: string,
) => Promise<T[]>;

export type SignaledLoader<T> = {
  readonly signal: any;
  loader: LoaderFunction<T>;
};

export type DataListProps<T> = Omit<
  TableProps,
  "rows" | "cells" | "onSelect"
> & {
  loader: T[] | LoaderFunction<T> | SignaledLoader<T>;
  onSelect?: (value: T[]) => void;
  canSelectAll?: boolean;
  detailColumns?: DetailField<T>[];
  isRowDisabled?: (value: T) => boolean;
  isPaginated?: boolean;
  ariaLabelKey: string;
  searchPlaceholderKey?: string;
  searchBy?: keyof T;
  columns: Field<T>[];
  actions?: Action<T>[];
  actionResolver?: IActionsResolver;
  searchTypeComponent?: ReactNode;
  toolbarItem?: ReactNode;
  compactToolbar?: boolean;
  hasNoFooterToolbarPadding?: boolean;
  subToolbar?: ReactNode;
  emptyState?: ReactNode;
  icon?: ComponentClass<SVGIconProps>;
  isNotCompact?: boolean;
  isRadio?: boolean;
  isSearching?: boolean;
};

/**
 * A generic component that can be used to show the initial list most sections have. Takes care of the loading of the date and filtering.
 * All you have to define is how the columns are displayed.
 * @example
 *   <KeycloakDataTable columns={[
 *     {
 *        name: "clientId", //name of the field from the array of object the loader returns to display in this column
 *        displayKey: "clientId", //i18n key to use to lookup the name of the column header
 *        cellRenderer: ClientDetailLink, //optionally you can use a component to render the column when you don't want just the content of the field, the whole row / entire object is passed in.
 *     }
 *   ]}
 * @param {DataListProps} props - The properties.
 * @param {string} props.ariaLabelKey - The aria label key i18n key to lookup the label
 * @param {string} props.searchPlaceholderKey - The i18n key to lookup the placeholder for the search box
 * @param {boolean} props.isPaginated - if true, the loader handles pagination and search
 * @param {boolean} props.compactToolbar - use a single top pager without a refresh button or divider
 * @param {boolean} props.hasNoFooterToolbarPadding - remove the padding below the bottom pager
 * @param {(first?: number, max?: number, search?: string) => Promise<T[]>} props.loader - loader function that will fetch the data to display first, max and search are only applicable when isPaginated = true
 * @param {Field<T>} props.columns - definition of the columns
 * @param {Field<T>} props.detailColumns - definition of the columns expandable columns
 * @param {Action[]} props.actions - the actions that appear on the row
 * @param {IActionsResolver} props.actionResolver Resolver for the given action
 * @param {ReactNode} props.toolbarItem - Toolbar items that appear on the top of the table {@link toolbarItem}
 * @param {ReactNode} props.emptyState - ReactNode show when the list is empty could be any component but best to use {@link ListEmptyState}
 */
export function KeycloakDataTable<T>({
  ariaLabelKey,
  searchPlaceholderKey,
  searchBy,
  isPaginated = false,
  onSelect,
  canSelectAll = false,
  isNotCompact,
  isRadio,
  detailColumns,
  isRowDisabled,
  loader,
  columns,
  actions,
  actionResolver,
  searchTypeComponent,
  toolbarItem,
  compactToolbar = false,
  hasNoFooterToolbarPadding,
  subToolbar,
  emptyState,
  icon,
  isSearching = false,
  ...props
}: DataListProps<T>) {
  const { t } = useTranslation();
  const [selected, setSelected] = useState<T[]>([]);
  const [rows, setRows] = useState<(Row<T> | SubRow<T>)[]>();
  const [unPaginatedData, setUnPaginatedData] = useState<T[]>();
  const [loading, setLoading] = useState(true);

  const [defaultPageSize, setDefaultPageSize] = useStoredState(
    localStorage,
    "pageSize",
    10,
  );

  const [max, setMax] = useState(defaultPageSize);
  const [first, setFirst] = useState(0);
  const [search, setSearch] = useState<string>("");
  const [searchInput, setSearchInput] = useState("");

  const [key, setKey] = useState(0);
  const prevKey = useRef<number | undefined>(undefined);
  const refresh = () => setKey(key + 1);
  const id = useId();

  // A different search term yields a different result set, so the current page
  // offset no longer applies and has to be reset along with it. Without this the
  // offset is carried over and applied to the new results, which makes the table
  // come up empty even when there are matches on the first page.
  const onSearchChange = (value: string) => {
    setSearchInput(value);
    if (value === search) {
      return;
    }
    setFirst(0);
    setSearch(value);
  };

  const renderCell = (columns: (Field<T> | DetailField<T>)[], value: T) => {
    return columns.map((col) => {
      if ("cellFormatters" in col) {
        const v = get(value, col.name);
        return col.cellFormatters?.reduce((s, f) => f(s), v);
      }
      if (col.cellRenderer) {
        const Component = col.cellRenderer;
        //@ts-ignore
        return { title: <Component {...value} /> };
      }
      return get(value, col.name);
    });
  };

  const convertToColumns = (data: T[]): (Row<T> | SubRow<T>)[] => {
    const isDetailColumnsEnabled = (value: T) =>
      detailColumns?.[0]?.enabled?.(value);
    return data
      .map((value, index) => {
        const disabledRow = isRowDisabled ? isRowDisabled(value) : false;
        const row: (Row<T> | SubRow<T>)[] = [
          {
            data: value,
            disableSelection: disabledRow,
            disableActions: disabledRow,
            // eslint-disable-next-line @typescript-eslint/no-unnecessary-condition -- lodash get performs dynamic property access at runtime
            selected: !!selected.find((v) => get(v, "id") === get(value, "id")),
            isOpen: isDetailColumnsEnabled(value) ? false : undefined,
            cells: renderCell(columns, value),
          },
        ];
        if (detailColumns) {
          row.push({
            parent: index * 2,
            cells: isDetailColumnsEnabled(value)
              ? renderCell(detailColumns!, value)
              : [],
          } as SubRow<T>);
        }
        return row;
      })
      .flat();
  };

  const getNodeText = (node: Cell<T> | null | undefined): string => {
    if (node === null || node === undefined) {
      return "";
    }
    if (["string", "number"].includes(typeof node)) {
      return node.toString();
    }
    if (node instanceof Array) {
      return node.map(getNodeText).join("");
    }
    if (typeof node === "object") {
      return getNodeText(
        isValidElement((node as TitleCell).title)
          ? (node as TitleCell).title.props
          : Object.values(node),
      );
    }
    return "";
  };

  const filteredData = useMemo<(Row<T> | SubRow<T>)[] | undefined>(() => {
    if (search === "" || isPaginated) {
      return undefined;
    }

    const term = search.toLowerCase();
    return convertToColumns(unPaginatedData || [])
      .filter((row) => {
        if (searchBy !== undefined) {
          const value = row.data[searchBy];
          return (
            typeof value === "string" && value.toLowerCase().includes(term)
          );
        }
        return row.cells.some(
          (cell) => cell && getNodeText(cell).toLowerCase().includes(term),
        );
      })
      .slice(first, first + max + 1);
  }, [search, first, max, isPaginated, searchBy, unPaginatedData]);

  useFetch(
    async () => {
      setLoading(true);
      const loaderFn =
        typeof loader === "function"
          ? loader
          : "loader" in loader
            ? loader.loader
            : async () => loader;
      return await loaderFn(first, max + 1, search);
    },
    (data) => {
      prevKey.current = key;
      if (!isPaginated) {
        setUnPaginatedData(data);
        if (data.length > first) {
          data = data.slice(first, first + max + 1);
        } else {
          setFirst(0);
        }
      }

      const result = convertToColumns(data);
      setRows(result);
      setLoading(false);
    },
    [
      key,
      first,
      max,
      search,
      typeof loader !== "function"
        ? "signal" in loader
          ? loader.signal
          : loader
        : undefined,
    ],
  );

  const convertAction = () =>
    actions &&
    cloneDeep(actions).map((action: Action<T>, index: number) => {
      delete action.onRowClick;
      action.onClick = async (_, rowIndex) => {
        const result = await actions[index].onRowClick!(
          (filteredData || rows)![rowIndex].data,
        );
        if (result) {
          if (!isPaginated) {
            onSearchChange("");
          }
          refresh();
        }
      };
      return action;
    });

  const onCollapse = (isOpen: boolean, rowIndex: number) => {
    (data![rowIndex] as Row<T>).isOpen = isOpen;
    setRows([...data!]);
  };

  const data = filteredData || rows;
  const noData = !data || data.length === 0;
  const searching = search !== "" || isSearching;
  // if we use detail columns there are twice the number of rows
  const maxRows = detailColumns ? max * 2 : max;
  const rowLength = detailColumns ? (data?.length || 0) / 2 : data?.length || 0;
  const tableSkeleton = (
    <DataTableSkeleton
      ariaLabelKey={ariaLabelKey}
      columns={columns}
      canSelect={!!onSelect}
      canSelectAll={canSelectAll}
      hasExpand={!!detailColumns}
      isNotCompact={isNotCompact}
      rowCount={Math.min(max, SKELETON_ROW_COUNT)}
    />
  );
  return (
    <>
      {(!noData || searching) && (
        <PaginatingTableToolbar
          id={id}
          count={rowLength}
          first={first}
          max={max}
          compactToolbar={compactToolbar}
          hasNoFooterToolbarPadding={hasNoFooterToolbarPadding}
          onNextClick={setFirst}
          onPreviousClick={setFirst}
          onPerPageSelect={(first, max) => {
            setFirst(first);
            setMax(max);
            setDefaultPageSize(max);
          }}
          inputGroupName={
            searchPlaceholderKey ? `${ariaLabelKey}input` : undefined
          }
          inputGroupValue={searchInput}
          inputGroupOnChange={setSearchInput}
          inputGroupOnEnter={onSearchChange}
          inputGroupPlaceholder={t(searchPlaceholderKey || "")}
          searchTypeComponent={searchTypeComponent}
          toolbarItem={
            compactToolbar ? (
              toolbarItem
            ) : (
              <>
                {toolbarItem} <ToolbarItem variant="separator" />{" "}
                <ToolbarItem>
                  <Button
                    icon={<SyncAltIcon />}
                    variant="link"
                    onClick={refresh}
                    data-testid="refresh"
                  >
                    {t("refresh")}
                  </Button>
                </ToolbarItem>
              </>
            )
          }
          subToolbar={subToolbar}
        >
          {/* Keep stale rows while refreshing; only skeleton when there is no data yet. */}
          {loading && noData && tableSkeleton}
          {!noData && (
            <DataTable
              {...props}
              aria-busy={loading || undefined}
              resultsKey={`${first}|${max}|${search}|${key}`}
              canSelectAll={canSelectAll}
              canSelect={!!onSelect}
              selected={selected}
              onSelect={(selected) => {
                setSelected(selected);
                onSelect?.(selected);
              }}
              onCollapse={detailColumns ? onCollapse : undefined}
              actions={convertAction()}
              actionResolver={actionResolver}
              rows={data.slice(0, maxRows)}
              columns={columns}
              isNotCompact={isNotCompact}
              isRadio={isRadio}
              ariaLabelKey={ariaLabelKey}
            />
          )}
          {!loading && noData && searching && (
            <ListEmptyState
              hasIcon={true}
              icon={icon}
              isSearchVariant={true}
              message={t("noSearchResults")}
              instructions={t("noSearchResultsInstructions")}
              secondaryActions={
                !isSearching
                  ? [
                      {
                        text: t("clearAllFilters"),
                        onClick: () => onSearchChange(""),
                        type: ButtonVariant.link,
                      },
                    ]
                  : []
              }
            />
          )}
        </PaginatingTableToolbar>
      )}
      {loading && noData && !searching && tableSkeleton}
      {!loading && noData && !searching && emptyState}
    </>
  );
}
