import { spawn } from "node:child_process";
import { access, readdir, readFile, writeFile } from "node:fs/promises";
import { constants as fsConstants } from "node:fs";
import path from "node:path";

export const HEAVY_DIR_NAMES = new Set([
  "node_modules",
  "target",
  "lib",
  "dist",
  ".git",
  "coverage",
]);

export async function pathExists(targetPath) {
  try {
    await access(targetPath, fsConstants.F_OK);
    return true;
  } catch {
    return false;
  }
}

/**
 * Skip only top-level heavy directories under `sourceRoot` (for example
 * `node_modules/` or `dist/` next to `package.json`). Nested paths such as
 * `resources/lib/` or `src/lib/` are theme/app assets and must be copied.
 */
export function createCopyFilter(sourceRoot) {
  const root = path.resolve(sourceRoot);
  return (sourcePath) => {
    const relative = path.relative(root, path.resolve(sourcePath));
    if (!relative || relative === ".") {
      return true;
    }
    const topLevel = relative.split(path.sep)[0];
    return !HEAVY_DIR_NAMES.has(topLevel);
  };
}

export async function runCommand(command, args, cwd) {
  const startedAt = Date.now();
  const env = { ...process.env, NODE_OPTIONS: "--max-old-space-size=4096" };
  // shell: true so Windows resolves npx.cmd; without it spawn fails with ENOENT.
  const spawnOptions = { cwd, env, shell: true };

  return await new Promise((resolve) => {
    const child = spawn(command, args, spawnOptions);
    let stdout = "";
    let stderr = "";

    child.stdout?.on("data", (data) => {
      stdout += data.toString();
    });
    child.stderr?.on("data", (data) => {
      stderr += data.toString();
    });

    child.on("error", (error) => {
      resolve({
        command: [command, ...args].join(" "),
        exitCode: 1,
        stdout,
        stderr: stderr + (stderr ? "\n" : "") + (error.message ?? String(error)),
        elapsedMs: Date.now() - startedAt,
      });
    });

    child.on("close", (code) => {
      resolve({
        command: [command, ...args].join(" "),
        exitCode: code ?? 1,
        stdout,
        stderr,
        elapsedMs: Date.now() - startedAt,
      });
    });
  });
}

export async function listFilesRecursive(rootPath, { skipHeavyDirs = true } = {}) {
  const files = [];
  const root = path.resolve(rootPath);
  const stack = [root];

  while (stack.length > 0) {
    const current = stack.pop();
    const entries = await readdir(current, { withFileTypes: true });

    for (const entry of entries) {
      const fullPath = path.join(current, entry.name);
      if (entry.isDirectory()) {
        if (skipHeavyDirs && HEAVY_DIR_NAMES.has(entry.name)) {
          const relative = path.relative(root, fullPath);
          const isTopLevel = relative === entry.name;
          if (isTopLevel) {
            continue;
          }
        }
        stack.push(fullPath);
      } else if (entry.isFile()) {
        files.push(fullPath);
      }
    }
  }

  return files;
}

export async function directoryHasFiles(rootPath, extensions) {
  if (!(await pathExists(rootPath))) {
    return false;
  }

  const normalized = new Set(
    extensions.map((ext) => (ext.startsWith(".") ? ext.toLowerCase() : `.${ext.toLowerCase()}`)),
  );
  const files = await listFilesRecursive(rootPath);
  return files.some((filePath) => normalized.has(path.extname(filePath).toLowerCase()));
}

/**
 * @patternfly/css-vars-updater only rewrites custom properties that appear on
 * their own line inside a rule body. Expand simple single-line rules so those
 * tokens are not left as unresolved `--pf-v5-*` residuals.
 */
export function expandSimpleCssRules(css) {
  return css.replace(/\{([^{}]*)\}/g, (match, body) => {
    const trimmed = body.trim();
    if (!trimmed || trimmed.includes("\n")) {
      return match;
    }
    if (!/--pf-v5-/.test(trimmed)) {
      return match;
    }

    const props = trimmed
      .split(";")
      .map((part) => part.trim())
      .filter(Boolean);
    if (props.length === 0) {
      return match;
    }

    return `{\n${props.map((prop) => `  ${prop};`).join("\n")}\n}`;
  });
}

export async function prepareCssFilesForVarsUpdater(rootDir) {
  const files = await listFilesRecursive(rootDir);
  let changed = 0;

  for (const filePath of files) {
    const ext = path.extname(filePath).toLowerCase();
    if (![".css", ".scss", ".less"].includes(ext)) {
      continue;
    }

    const original = await readFile(filePath, "utf8");
    if (!original.includes("--pf-v5-")) {
      continue;
    }

    const updated = expandSimpleCssRules(original);
    if (updated !== original) {
      await writeFile(filePath, updated, "utf8");
      changed += 1;
    }
  }

  return changed;
}

export function formatTimestamp(date = new Date()) {
  const pad = (n) => String(n).padStart(2, "0");
  return `${date.getFullYear()}${pad(date.getMonth() + 1)}${pad(date.getDate())}-${pad(date.getHours())}${pad(date.getMinutes())}${pad(date.getSeconds())}`;
}
