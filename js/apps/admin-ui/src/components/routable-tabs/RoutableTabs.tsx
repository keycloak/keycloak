import { Tab, TabProps, TabsComponent } from "@patternfly/react-core";
import {
  Children,
  JSXElementConstructor,
  MouseEvent as ReactMouseEvent,
  PropsWithChildren,
  ReactElement,
  isValidElement,
} from "react";
import {
  Path,
  generatePath,
  matchPath,
  useHref,
  useLocation,
  useNavigate,
  useParams,
} from "react-router-dom";
import { useServerInfo } from "../../context/server-info/ServerInfoProvider";
import { PageHandler } from "../../page/PageHandler";
import { TAB_PROVIDER } from "../../page/constants";
import useIsFeatureEnabled, { Feature } from "../../utils/useIsFeatureEnabled";
import { useTranslation } from "react-i18next";
import { AdminTabs, AdminTabsProps } from "./AdminTabs";

// TODO: Remove the custom 'children' props and type once the following issue has been resolved:
// https://github.com/patternfly/patternfly-react/issues/6766
type ChildElement = ReactElement<TabProps, JSXElementConstructor<TabProps>>;
type Child = ChildElement | boolean | null | undefined;

type RoutableTabsProps = {
  children: Child | Child[];
  defaultLocation?: Partial<Path>;
} & Omit<
  AdminTabsProps,
  "activeKey" | "defaultActiveKey" | "component" | "children"
>;

export const RoutableTabs = ({
  children,
  defaultLocation,
  ...otherProps
}: RoutableTabsProps) => {
  const { pathname } = useLocation();
  const navigate = useNavigate();
  const params = useParams();
  const { componentTypes } = useServerInfo();
  const tabs = componentTypes?.[TAB_PROVIDER] || [];
  const isFeatureEnabled = useIsFeatureEnabled();
  const { t } = useTranslation();

  // Extract event keys from children
  const eventKeys = Children.toArray(children)
    .filter((child): child is ChildElement => isValidElement(child))
    .map((child) => child.props.eventKey.toString());

  const matchedTabs = tabs
    .filter((tab) =>
        eventKeys.some((eventKey) =>
            matchPath({ path: tab.metadata.path }, eventKey),
        ),
    )
    .map((t) => ({
      ...t,
      pathname: generatePath(t.metadata.path, {
        ...params,
        ...t.metadata.params,
      }),
    }));
  // Extract all keys from matchedTabs
  const matchedTabsKeys = matchedTabs.map((t) => t.pathname);

  const allKeys = [...eventKeys, ...matchedTabsKeys];

  // Determine if there is an exact match.
  const exactMatch = allKeys.find(
    (eventKey) => eventKey === decodeURI(pathname),
  );

  // Determine which event keys at least partially match the current path, then sort them so the nearest match ends up on top.
  const nearestMatch = eventKeys
    .filter((eventKey) => pathname.includes(eventKey))
    .sort((a, b) => a.length - b.length)
    .pop();

  const { onSelect, ...tabsProps } = otherProps;

  return (
    <AdminTabs
      activeKey={
        exactMatch ?? nearestMatch ?? defaultLocation?.pathname ?? pathname
      }
      component={TabsComponent.nav}
      unmountOnExit
      mountOnEnter
      {...tabsProps}
      // PF6 nav tabs call preventDefault + history.pushState on href clicks, which
      // bypasses React Router. Navigate here so the route/active tab stay in sync.
      onSelect={(event, eventKey) => {
        onSelect?.(event, eventKey);

        // Nav tabs render as anchors. Let modified clicks (new tab/window) follow
        // the href; otherwise cancel navigation so the active tab does not reload
        // the console and ordinary clicks stay client-side.
        const mouse = event as ReactMouseEvent;
        if (
          mouse.button > 0 ||
          mouse.ctrlKey ||
          mouse.metaKey ||
          mouse.shiftKey ||
          mouse.altKey
        ) {
          return;
        }

        event.preventDefault();
        if (typeof eventKey === "string" && eventKey !== decodeURI(pathname)) {
          void navigate(eventKey);
        }
      }}
    >
      {children as any}
      {isFeatureEnabled(Feature.DeclarativeUI) &&
        matchedTabs.map<any>((tab) => (
          <DynamicTab key={tab.id} eventKey={tab.pathname} title={t(tab.id)}>
            <PageHandler page={tab} providerType={TAB_PROVIDER} />
          </DynamicTab>
        ))}
    </AdminTabs>
  );
};

type DynamicTabProps = {
  title: string;
  eventKey: string;
};

const DynamicTab = ({
  children,
  ...props
}: PropsWithChildren<DynamicTabProps>) => {
  const href = useHref(props.eventKey);

  return (
    <Tab href={href} {...props}>
      {children}
    </Tab>
  );
};

export const useRoutableTab = (to: Partial<Path>) => ({
  eventKey: to.pathname ?? "",
  href: useHref(to),
});
