## dependency-report.sh

Search for a dependency in the Keycloak project to identify where it is used, and if there are multiple versions in use.

For example:

```
misc/scripts/dependency-report.sh com.github.hypfvieh:dbus-java-core
```

Will output a report like:

```
===================================================================================================
Dependency tree for com.github.hypfvieh:dbus-java-core
---------------------------------------------------------------------------------------------------
org.keycloak:keycloak-services:jar:999.0.0-SNAPSHOT
\- com.github.hypfvieh:dbus-java-core:jar:5.1.0:compile
...
```

# kcw

Provides a quick and convenient way of starting a Keycloak server, supporting a specific version, a locally built version,
or the nightly release.

Examples:

```
kcw dev start-dev
kcw nightly start --hostname=mykeycloak
```

For more details run `kcw help`.


# migrate-login-theme-pf5-to-pf6.mjs

Runs a login-theme migration pipeline for custom themes by combining PatternFly codemods with a
Keycloak-specific rewrite step.

What it does:

- Resolves your custom login theme path
- Also migrates a sibling `common/` directory when present (many themes use `import=common/<theme>`)
- Runs PatternFly migration tools on a staged copy:
  - `@patternfly/pf-codemods` (`tokens-update`, only when JS/TS sources exist)
  - `@patternfly/css-vars-updater` (after expanding single-line CSS rules that contain `--pf-v5-*`)
  - `@patternfly/class-name-updater`
- Rewrites `theme.properties` from `patternfly-v5` / `keycloak.v2` references to PatternFly 6 / `keycloak.v3`
- Produces markdown/json reports in `misc/scripts/reports`
- Supports dry-run by default; applies changes only with `--apply`

Review report residuals after a run: `--pf-t--temp--dev--tbd` markers need manual mapping to final PatternFly 6 tokens.

Example:

```bash
# Dry-run (default)
node misc/scripts/migrate-login-theme-pf5-to-pf6.mjs \
  --theme-path /path/to/my-theme

# Apply changes and keep a backup copy
node misc/scripts/migrate-login-theme-pf5-to-pf6.mjs \
  --theme-path /path/to/my-theme \
  --apply \
  --fail-on-unresolved
```

Useful options:

- `--report-dir PATH` to customize report output location
- `--backup-dir PATH` to customize apply-mode backup location
- `--skip-pf-codemods`, `--skip-css-vars-updater`, `--skip-class-updater` for partial runs
- `--allow-builtin-theme` to run against built-in themes intentionally

The script prints `REPORT_READY:<path>` when done so the generated report can be consumed by automation.

# migrate-account-ui-pf5-to-pf6.mjs

Runs an Account UI migration pipeline by combining PatternFly codemods with a
Keycloak-specific report step.

What it does:

- Runs PatternFly migration tools on a staged copy of `js/apps/account-ui`:
  - `@patternfly/pf-codemods` (`--v6`, only when JS/TS sources exist)
  - `@patternfly/css-vars-updater` (after expanding single-line CSS rules that contain `--pf-v5-*`)
  - `@patternfly/class-name-updater`
- Produces markdown/json reports in `misc/scripts/reports`
- Supports dry-run by default; applies changes only with `--apply`

Example:

```bash
# Dry-run (default)
node misc/scripts/migrate-account-ui-pf5-to-pf6.mjs

# Apply changes and keep a backup copy
node misc/scripts/migrate-account-ui-pf5-to-pf6.mjs \
  --apply \
  --fail-on-unresolved
```

`--app-path` must point at an Account UI source package whose `package.json`
name is `@keycloak/keycloak-account-ui` (for example a fork of `js/apps/account-ui`).
Installed or inherited theme directories under `themes/` are not supported.

Useful options:

- `--app-path PATH` to target a custom account-ui source directory
- `--report-dir PATH` to customize report output location
- `--backup-dir PATH` to customize apply-mode backup location
- `--skip-pf-codemods`, `--skip-css-vars-updater`, `--skip-class-updater` for partial runs

The script prints `REPORT_READY:<path>` when done so the generated report can be consumed by automation.

# migrate-admin-ui-pf5-to-pf6.mjs

Same pipeline as the Account UI script, for Admin UI source packages whose
`package.json` name is `@keycloak/keycloak-admin-ui`.

```bash
# Dry-run (default)
node misc/scripts/migrate-admin-ui-pf5-to-pf6.mjs

# Apply changes and keep a backup copy
node misc/scripts/migrate-admin-ui-pf5-to-pf6.mjs \
  --app-path /path/to/keycloak-admin-ui \
  --apply \
  --fail-on-unresolved
```
