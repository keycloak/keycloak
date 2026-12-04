import { LoginForm, LoginPage } from "@patternfly/react-core";
import { useEnvironment } from "@keycloak/keycloak-ui-shared";
import { Environment } from "../../environment-types";
import { joinPath } from "../../utils/joinPath";
import { usePreviewBackground } from "./BackgroundContext";
import { usePreviewLogo } from "./LogoContext";
import { pf5VarsToPf6Css } from "./pf5ToPf6Tokens";

type LoginPreviewWindowProps = {
  cssVars: Record<string, string>;
};

/**
 * Login theme preview using PatternFly LoginPage/LoginForm, with Keycloak
 * login theme CSS for logo/background custom properties.
 */
export const LoginPreviewWindow = ({ cssVars }: LoginPreviewWindowProps) => {
  const { environment } = useEnvironment<Environment>();
  const contextLogo = usePreviewLogo();
  const contextBackground = usePreviewBackground();

  const resourceUrlRoot = joinPath(
    environment.adminBaseUrl,
    "resources",
    environment.resourceVersion,
  );
  const loginResourceUrl = `${resourceUrlRoot}/login/keycloak.v3`;

  const defaultBgImage = `${loginResourceUrl}/img/keycloak-bg-darken.svg`;
  const defaultLogo = `${loginResourceUrl}/img/keycloak-logo-text.svg`;

  const logoUrl = contextLogo?.logo || defaultLogo;
  const bgUrl = contextBackground?.background || defaultBgImage;

  // Logo dimensions are theme CSS custom properties, not PatternFly tokens.
  const logoWidth = cssVars["logoWidth"];
  const logoHeight = cssVars["logoHeight"];
  const themeCssVars = Object.fromEntries(
    Object.entries(cssVars).filter(
      ([key]) => key !== "logoWidth" && key !== "logoHeight",
    ),
  );

  return (
    <>
      <link rel="stylesheet" href={`${loginResourceUrl}/css/styles.css`} />
      <style>{`
        .login-preview {
          ${pf5VarsToPf6Css(themeCssVars)}

          --keycloak-logo-url: url('${logoUrl}');
          --keycloak-bg-logo-url: url('${bgUrl}');
          ${logoHeight ? `--keycloak-logo-height: ${logoHeight};` : ""}
          ${logoWidth ? `--keycloak-logo-width: ${logoWidth};` : ""}

          background: var(--keycloak-bg-logo-url) no-repeat center center;
          background-size: cover;
          min-height: 40rem;
        }

        .login-preview .kc-logo-text {
          position: absolute;
          position-anchor: --logo;
          position-area: start center;
          margin-bottom: 3rem;
        }
        .login-preview .pf-v6-c-login__main {
          anchor-name: --logo;
        }
        .login-preview .pf-v6-c-login__footer {
          display: none;
        }
      `}</style>
      <div className="login-preview login-pf" data-testid="login-page-preview">
        <div className="kc-logo-text">
          <span>Keycloak</span>
        </div>
        <LoginPage loginTitle="Sign in to your account">
          <LoginForm
            usernameLabel="Username or email"
            loginButtonLabel="Sign In"
            onLoginButtonClick={(event) => event.preventDefault()}
          />
        </LoginPage>
      </div>
    </>
  );
};
