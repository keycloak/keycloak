import { defineConfig } from "rollup";
import { nodeResolve } from "@rollup/plugin-node-resolve";
import commonjs from "@rollup/plugin-commonjs";
import replace from "@rollup/plugin-replace";
import terser from "@rollup/plugin-terser";
import path from "node:path";

const plugins = [
  nodeResolve(),
  commonjs({
    strictRequires: "auto",
  }),
  replace({
    preventAssignment: true,
    // React depends on process.env.NODE_ENV to determine which code to include for production.
    // This ensures that no additional code meant for development is included in the build.
    "process.env.NODE_ENV": '"production"',
  }),
  terser(),
];

const targetDir = "target/classes/theme/keycloak/common/resources/vendor";

/** @type{import("rollup").WarningHandlerWithDefault} */
function onwarn(warning, defaultHandler) {
  if (warning.code === "UNRESOLVED_IMPORT") {
    throw new Error(`Unresolved import: ${warning.exporter}`);
  }

  defaultHandler(warning);
}

export default defineConfig([
  {
    input: [
      "node_modules/react/cjs/react.production.js",
      "node_modules/react/cjs/react-jsx-runtime.production.js",
    ],
    output: {
      dir: path.join(targetDir, "react"),
      format: "es",
      // Keep stable import-map filenames used by admin/account theme FTLs.
      entryFileNames: "[name].min.js",
    },
    plugins,
    onwarn,
  },
  {
    input: "node_modules/react-dom/cjs/react-dom.production.js",
    output: {
      dir: path.join(targetDir, "react-dom"),
      format: "es",
      entryFileNames: "[name].min.js",
    },
    external: ["react"],
    plugins,
    onwarn,
  },
  {
    // React 19 moved createRoot/hydrateRoot into react-dom/client.
    input: "node_modules/react-dom/cjs/react-dom-client.production.js",
    output: {
      dir: path.join(targetDir, "react-dom"),
      format: "es",
      entryFileNames: "[name].min.js",
    },
    external: ["react", "react-dom"],
    plugins,
    onwarn,
  },
  {
    input: "src/main/js/web-crypto-shim.js",
    output: {
      dir: path.join(targetDir, "web-crypto-shim"),
      format: "es",
    },
    plugins,
    onwarn,
  },
]);
