import { Tabs, type TabsProps } from "@patternfly/react-core";
import { createContext, useContext } from "react";

const NestedTabsContext = createContext(false);

// TabsProps declares a DOM ref, but Tabs expects a ref to the component.
export type AdminTabsProps = Omit<TabsProps, "ref" | "isBox" | "isSubtab">;

/** Aligns tabs with the page insets and applies PatternFly subtab styling to nested tab lists. */
export const AdminTabs = ({
  usePageInsets = true,
  tabListAriaLabel,
  ...props
}: AdminTabsProps) => {
  const isSubtab = useContext(NestedTabsContext);

  return (
    <NestedTabsContext.Provider value={true}>
      {/* Keep the tab strip and panels together in the page section. */}
      <div>
        <Tabs
          {...props}
          isBox={!isSubtab}
          isSubtab={isSubtab}
          usePageInsets={usePageInsets}
          tabListAriaLabel={tabListAriaLabel ?? props["aria-label"]}
        />
      </div>
    </NestedTabsContext.Provider>
  );
};
