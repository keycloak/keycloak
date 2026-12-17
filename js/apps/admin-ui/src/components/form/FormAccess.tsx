import type { AccessType } from "@keycloak/keycloak-admin-client/lib/defs/whoAmIRepresentation";
import {
  FormSectionStack,
  TitledFormSection,
} from "@keycloak/keycloak-ui-shared";
import {
  ActionGroup,
  ClipboardCopy,
  Form,
  FormGroup,
  FormProps,
  FormSection,
  Grid,
  GridItem,
  Stack,
  StackItem,
  TextArea,
} from "@patternfly/react-core";
import {
  Children,
  cloneElement,
  isValidElement,
  PropsWithChildren,
  ReactElement,
  ReactNode,
} from "react";
import { Controller } from "react-hook-form";

import { useAccess } from "../../context/access/Access";

export type FormAccessProps = FormProps & {
  /**
   * One of the AccessType's that the user needs to have to view this form. Also see {@link useAccess}.
   * @type {AccessType}
   */
  role: AccessType;

  /**
   * An override property if fine grained access has been setup for this form.
   * @type {boolean}
   */
  fineGrainedAccess?: boolean;

  /**
   * Set unWrap when you don't want this component to wrap your "children" in a {@link Form} component.
   * @type {boolean}
   */
  unWrap?: boolean;

  /**
   * Overwrite the fineGrainedAccess and make form regardless of access rights.
   */
  isReadOnly?: boolean;
};

/**
 * Use this in place of a patternfly Form component and add the `role` and `fineGrainedAccess` properties.
 * @param {FormAccessProps} param0 - all properties of Form + role and fineGrainedAccess
 */
export const FormAccess = ({
  children,
  role,
  fineGrainedAccess = false,
  isReadOnly = false,
  unWrap = false,
  ...rest
}: PropsWithChildren<FormAccessProps>) => {
  const { hasAccess } = useAccess();

  const recursiveCloneChildren = (
    children: ReactNode,
    newProps: any,
  ): ReactNode => {
    return Children.map(children, (child) => {
      if (!isValidElement(child)) {
        return child;
      }

      if (child.props) {
        // React 19 types ReactElement.props as unknown unless parameterized.
        const element = child as ReactElement<Record<string, any>>;
        if (element.type === Controller) {
          return cloneElement(element, {
            ...element.props,
            render: (props: any) => {
              const renderElement = element.props.render(props) as ReactElement<
                Record<string, any>
              >;
              return cloneElement(renderElement, {
                ...renderElement.props,
                ...newProps,
              });
            },
          });
        }
        const children = recursiveCloneChildren(
          element.props.children,
          newProps,
        );
        if (element.type === TextArea) {
          return cloneElement(element, {
            readOnly: newProps.isDisabled,
            children,
          });
        }

        return cloneElement(
          element,
          element.type === FormGroup ||
            element.type === FormSection ||
            element.type === FormSectionStack ||
            element.type === TitledFormSection ||
            element.type === GridItem ||
            element.type === Grid ||
            element.type === ActionGroup ||
            element.type === ClipboardCopy ||
            element.type === Stack ||
            element.type === StackItem
            ? { children }
            : { ...newProps, children },
        );
      }
      return child;
    });
  };

  const isDisabled = isReadOnly || (!hasAccess(role) && !fineGrainedAccess);

  return (
    <>
      {!unWrap && (
        <Form {...rest} className={"keycloak__form " + (rest.className || "")}>
          {recursiveCloneChildren(children, isDisabled ? { isDisabled } : {})}
        </Form>
      )}
      {unWrap &&
        recursiveCloneChildren(children, isDisabled ? { isDisabled } : {})}
    </>
  );
};
