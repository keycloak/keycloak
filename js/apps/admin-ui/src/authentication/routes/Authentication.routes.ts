import type { Path } from "react-router-dom";
import { generateEncodedPath } from "../../utils/generateEncodedPath.js";

export type AuthenticationTab = "flows" | "required-actions" | "policies";

export type AuthenticationParams = { realm: string; tab?: AuthenticationTab };

export const AuthenticationRoutePath = "/:realm/authentication";
export const AuthenticationRouteWithTabPath = "/:realm/authentication/:tab";

export const toAuthentication = (
  params: AuthenticationParams,
): Partial<Path> => {
  if (params.tab) {
    return {
      pathname: generateEncodedPath(AuthenticationRouteWithTabPath, {
        realm: params.realm,
        tab: params.tab,
      }),
    };
  }

  return {
    pathname: generateEncodedPath(AuthenticationRoutePath, {
      realm: params.realm,
    }),
  };
};
