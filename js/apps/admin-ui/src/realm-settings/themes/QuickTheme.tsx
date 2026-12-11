import type RealmRepresentation from "@keycloak/keycloak-admin-client/lib/defs/realmRepresentation";
import { useEnvironment } from "@keycloak/keycloak-ui-shared";
import JSZip from "jszip";
import { joinPath } from "../../utils/joinPath";
import { LogoContext } from "./LogoContext";
import { ThemeColors } from "./ThemeColors";
import { BackgroundContext } from "./BackgroundContext";
import type { Environment } from "../../environment-types";
import { pf5VarsToPf5Css, pf5VarsToPf6Css } from "./pf5ToPf6Tokens";

export type ThemeRealmRepresentation = RealmRepresentation & {
  themeName?: string;
  themeDescription?: string;
  fileName?: string;
  favicon?: File;
  logo?: File | string;
  bgimage?: File | string;
  logoWidth?: string;
  logoHeight?: string;
};

type QuickThemeProps = {
  realm: RealmRepresentation;
  theme?: "light" | "dark";
};

/** Build a filesystem-safe theme id without ReDoS-prone regex collapses. */
export function sanitizeThemeName(themeName: string | undefined): string {
  const normalized = (themeName ?? "quick-theme")
    .trim()
    .toLowerCase()
    .normalize("NFKD");

  let result = "";
  let lastWasDash = false;

  for (const char of normalized) {
    const code = char.charCodeAt(0);
    // Skip combining marks left after NFKD (accents).
    if (code >= 0x0300 && code <= 0x036f) {
      continue;
    }

    const isAlnum =
      (code >= 97 && code <= 122) || // a-z
      (code >= 48 && code <= 57); // 0-9
    const isDotOrUnderscore = char === "." || char === "_";

    if (isAlnum || isDotOrUnderscore) {
      result += char;
      lastWasDash = false;
      continue;
    }

    // Unsupported characters and '-' become a single '-' (collapse runs).
    if (!lastWasDash) {
      result += "-";
      lastWasDash = true;
    }
  }

  // Trim leading/trailing '-', '.', '_'
  let start = 0;
  let end = result.length;
  while (
    start < end &&
    (result[start] === "-" || result[start] === "." || result[start] === "_")
  ) {
    start += 1;
  }
  while (
    end > start &&
    (result[end - 1] === "-" ||
      result[end - 1] === "." ||
      result[end - 1] === "_")
  ) {
    end -= 1;
  }

  result = result.slice(start, end);
  return result || "quick-theme";
}

export const QuickTheme = ({ realm, theme }: QuickThemeProps) => {
  const { environment } = useEnvironment<Environment>();

  const saveTheme = async (realm: ThemeRealmRepresentation) => {
    const zip = new JSZip();

    const styles = JSON.parse(realm.attributes?.style ?? "{}");
    const { favicon, logo, bgimage, fileName } = realm;

    const logoName =
      logo &&
      typeof logo !== "string" &&
      "img/logo" + logo.name.substring(logo.name.lastIndexOf("."));
    const bgimageName =
      bgimage &&
      typeof bgimage !== "string" &&
      "img/bgimage" + bgimage.name.substring(bgimage.name.lastIndexOf("."));

    const themeNameClean = sanitizeThemeName(realm.themeName);

    if (favicon) {
      zip.file(
        `theme/${themeNameClean}/common/resources/img/favicon.ico`,
        favicon,
      );
    }
    if (logo && typeof logo !== "string") {
      zip.file(`theme/${themeNameClean}/common/resources/${logoName}`, logo);
    }
    if (bgimage && typeof bgimage !== "string") {
      zip.file(
        `theme/${themeNameClean}/common/resources/${bgimageName}`,
        bgimage,
      );
    }

    zip.file(
      `theme/${themeNameClean}/admin/theme.properties`,
      `
parent=keycloak.v3
import=common/${themeNameClean}

${logo ? "logo=" + logoName : ""}
${favicon ? "favIcon=/img/favicon.ico" : ""}
styles=css/theme-styles.css
`,
    );

    zip.file(
      `theme/${themeNameClean}/admin/messages/messages_en.properties`,
      `theme.${themeNameClean}.admin.description=${realm.themeDescription ?? ""}`,
    );

    zip.file(
      `theme/${themeNameClean}/account/theme.properties`,
      `
parent=keycloak.v4
import=common/${themeNameClean}

${logo ? "logo=" + logoName : ""}
${favicon ? "favIcon=/img/favicon.ico" : ""}
styles=css/theme-styles.css
`,
    );

    zip.file(
      `theme/${themeNameClean}/account/messages/messages_en.properties`,
      `theme.${themeNameClean}.account.description=${realm.themeDescription ?? ""}`,
    );

    zip.file(
      `theme/${themeNameClean}/login/theme.properties`,
      `
parent=keycloak.v3
import=common/${themeNameClean}

styles=css/styles.css css/theme-styles.css
`,
    );

    zip.file(
      `theme/${themeNameClean}/login/messages/messages_en.properties`,
      `theme.${themeNameClean}.login.description=${realm.themeDescription ?? ""}`,
    );

    zip.file(
      "META-INF/keycloak-themes.json",
      `{
  "themes": [{
      "name" : "${themeNameClean}",
      "types": [ "login", "account", "admin", "common" ]
  }]
}`,
    );

    zip.file(
      "theme-settings.json",
      JSON.stringify({
        ...styles,
        logo: logo
          ? `theme/${themeNameClean}/common/resources/${logoName}`
          : "",
        bgimage: bgimage
          ? `theme/${themeNameClean}/common/resources/${bgimageName}`
          : "",
        favicon: favicon
          ? `theme/${themeNameClean}/common/resources/img/favicon.ico`
          : "",
      }),
    );

    const loginCss = (
      await fetch(
        joinPath(
          environment.adminBaseUrl,
          "resources",
          environment.resourceVersion,
          "/login/keycloak.v3/css/styles.css",
        ),
      )
    ).text();
    zip.file(
      `theme/${themeNameClean}/common/resources/css/styles.css`,
      loginCss,
    );

    zip.file(
      `theme/${themeNameClean}/common/resources/css/theme-styles.css`,
      `:root {
        ${bgimage ? `--keycloak-bg-logo-url: url('../${bgimageName}');` : ""}
        ${logo ? `--keycloak-logo-url: url('../${logoName}');` : ""}
        --keycloak-logo-height: ${realm.logoHeight};
        --keycloak-logo-width: ${realm.logoWidth};
        ${pf5VarsToPf5Css(styles.light)}
        ${pf5VarsToPf6Css(styles.light)}
      }
      .pf-v5-theme-dark {
        ${pf5VarsToPf5Css(styles.dark)}
      }
      .pf-v6-theme-dark {
        ${pf5VarsToPf6Css(styles.dark)}
      }
      `,
    );
    await zip.generateAsync({ type: "blob" }).then((content) => {
      const url = URL.createObjectURL(content);
      const a = document.createElement("a");
      a.href = url;
      a.download = fileName || `${themeNameClean}.jar`;
      a.click();
      URL.revokeObjectURL(url);
    });
  };

  return (
    <LogoContext>
      <BackgroundContext>
        <ThemeColors realm={realm} save={saveTheme} theme={theme} />
      </BackgroundContext>
    </LogoContext>
  );
};
