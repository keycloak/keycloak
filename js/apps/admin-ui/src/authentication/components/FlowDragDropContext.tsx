import {
  createContext,
  useCallback,
  useContext,
  useMemo,
  useRef,
  useState,
  type DragEvent,
  type KeyboardEvent,
  type ReactNode,
} from "react";
import type { ExecutionList, ExpandableExecution } from "../execution-model";

type FlowDragDropContextValue = {
  draggedId: string | null;
  onRowDragStart: (event: DragEvent, executionId: string) => void;
  onRowDragOver: (event: DragEvent, executionId: string) => void;
  onRowDrop: (event: DragEvent, executionId: string) => void;
  onRowDragEnd: (event: DragEvent) => void;
  onRowKeyDown: (event: KeyboardEvent, executionId: string) => void;
};

const FlowDragDropContext = createContext<FlowDragDropContextValue | null>(
  null,
);

type FlowDragDropProviderProps = {
  executionList: ExecutionList;
  onReorder: (
    dragged: ExpandableExecution,
    sourceIndex: number,
    destIndex: number,
  ) => void;
  onDragStartAnnouncement: (execution: ExpandableExecution) => void;
  onDragMoveAnnouncement: (execution?: ExpandableExecution) => void;
  onDragFinishAnnouncement: (execution: ExpandableExecution) => void;
  onDragCancelAnnouncement: () => void;
  children: ReactNode;
};

export const FlowDragDropProvider = ({
  executionList,
  onReorder,
  onDragStartAnnouncement,
  onDragMoveAnnouncement,
  onDragFinishAnnouncement,
  onDragCancelAnnouncement,
  children,
}: FlowDragDropProviderProps) => {
  const [draggedId, setDraggedId] = useState<string | null>(null);
  const draggedIdRef = useRef<string | null>(null);
  const droppedRef = useRef(false);

  const getExecutionIndex = useCallback(
    (executionId: string) =>
      executionList
        .order()
        .findIndex((execution) => execution.id === executionId),
    [executionList],
  );

  const value = useMemo<FlowDragDropContextValue>(
    () => ({
      draggedId,
      onRowDragStart: (event, executionId) => {
        event.dataTransfer.effectAllowed = "move";
        event.dataTransfer.setData("text/plain", executionId);
        draggedIdRef.current = executionId;
        setDraggedId(executionId);
        droppedRef.current = false;

        const item = executionList.findExecution(
          getExecutionIndex(executionId),
        );
        if (item) {
          if (!item.isCollapsed) {
            item.isCollapsed = true;
          }
          onDragStartAnnouncement(item);
        }
      },
      onRowDragOver: (event, executionId) => {
        event.preventDefault();
        if (!draggedIdRef.current || draggedIdRef.current === executionId) {
          return;
        }
        const dragged = executionList.findExecution(
          getExecutionIndex(draggedIdRef.current),
        );
        onDragMoveAnnouncement(dragged);
      },
      onRowDrop: (event, executionId) => {
        event.preventDefault();
        const sourceId = draggedIdRef.current;
        if (!sourceId || sourceId === executionId) {
          onDragCancelAnnouncement();
          return;
        }

        const sourceIndex = getExecutionIndex(sourceId);
        const destIndex = getExecutionIndex(executionId);
        if (sourceIndex < 0 || destIndex < 0 || sourceIndex === destIndex) {
          onDragCancelAnnouncement();
          return;
        }

        const dragged = executionList.findExecution(sourceIndex)!;
        onDragFinishAnnouncement(dragged);
        droppedRef.current = true;
        onReorder(dragged, sourceIndex, destIndex);
      },
      onRowDragEnd: () => {
        if (!droppedRef.current) {
          onDragCancelAnnouncement();
        }
        draggedIdRef.current = null;
        setDraggedId(null);
        droppedRef.current = false;
      },
      onRowKeyDown: (event, executionId) => {
        const target = event.target as HTMLElement | null;
        if (!target?.closest(".pf-v6-c-table__draggable")) {
          return;
        }

        if (event.key === " " || event.key === "Enter") {
          event.preventDefault();
          if (draggedIdRef.current === executionId) {
            const item = executionList.findExecution(
              getExecutionIndex(executionId),
            );
            if (item) {
              onDragFinishAnnouncement(item);
            }
            draggedIdRef.current = null;
            setDraggedId(null);
            return;
          }

          if (draggedIdRef.current) {
            return;
          }

          const item = executionList.findExecution(
            getExecutionIndex(executionId),
          );
          if (!item) {
            return;
          }
          if (!item.isCollapsed) {
            item.isCollapsed = true;
          }
          draggedIdRef.current = executionId;
          setDraggedId(executionId);
          onDragStartAnnouncement(item);
          return;
        }

        if (event.key === "Escape" && draggedIdRef.current === executionId) {
          event.preventDefault();
          onDragCancelAnnouncement();
          draggedIdRef.current = null;
          setDraggedId(null);
          return;
        }

        if (
          (event.key === "ArrowUp" || event.key === "ArrowDown") &&
          draggedIdRef.current === executionId
        ) {
          event.preventDefault();
          const sourceIndex = getExecutionIndex(executionId);
          const destIndex =
            event.key === "ArrowUp" ? sourceIndex - 1 : sourceIndex + 1;
          const orderLength = executionList.order().length;
          if (
            sourceIndex < 0 ||
            destIndex < 0 ||
            destIndex >= orderLength ||
            sourceIndex === destIndex
          ) {
            return;
          }

          const dragged = executionList.findExecution(sourceIndex);
          if (!dragged) {
            return;
          }
          onDragMoveAnnouncement(dragged);
          onDragFinishAnnouncement(dragged);
          onReorder(dragged, sourceIndex, destIndex);
          requestAnimationFrame(() => {
            document
              .getElementById(executionId)
              ?.querySelector<HTMLElement>(".pf-v6-c-table__draggable button")
              ?.focus();
          });
        }
      },
    }),
    [
      draggedId,
      executionList,
      getExecutionIndex,
      onDragCancelAnnouncement,
      onDragFinishAnnouncement,
      onDragMoveAnnouncement,
      onDragStartAnnouncement,
      onReorder,
    ],
  );

  return (
    <FlowDragDropContext.Provider value={value}>
      {children}
    </FlowDragDropContext.Provider>
  );
};

export const useFlowDragDrop = () => useContext(FlowDragDropContext);
