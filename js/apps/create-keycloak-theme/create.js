#!/usr/bin/env node

import chalk from "chalk";
import { Command, InvalidArgumentError } from "commander";
import fs from "fs-extra";
import Mustache from "mustache";
import { mkdtemp } from "node:fs";
import { tmpdir } from "node:os";
import { join, resolve, dirname } from "node:path";
import { createInterface } from "node:readline/promises";
import { stdin as input, stdout as output } from "node:process";
import { simpleGit } from "simple-git";
import { fileURLToPath } from "url";

const packageJson = JSON.parse(
  fs.readFileSync(
    join(fileURLToPath(import.meta.url), "..", "package.json"),
    "utf8",
  ),
);

const TYPES = ["account", "admin"];

function parseType(value) {
  if (!TYPES.includes(value)) {
    throw new InvalidArgumentError("It should be either account or admin");
  }
  return value;
}

async function promptType() {
  const rl = createInterface({ input, output });
  const closed = new Promise((_, reject) => {
    rl.once("close", () => {
      reject(
        new Error(
          "Input closed before a theme type was selected. Pass the type as an argument, for example: npm create keycloak-theme my-theme admin",
        ),
      );
    });
  });
  try {
    for (;;) {
      const answer = (
        await Promise.race([
          rl.question(
            `Select a type (${TYPES.map((t) => chalk.green(t)).join(" / ")}): `,
          ),
          closed,
        ])
      )
        .trim()
        .toLowerCase();

      if (TYPES.includes(answer)) {
        return answer;
      }

      console.log(
        chalk.red(`Invalid type. Choose one of: ${TYPES.join(", ")}`),
      );
    }
  } finally {
    rl.close();
  }
}

function main() {
  new Command(packageJson.name)
    .version(packageJson.version)
    .description(packageJson.description)
    .argument("<name>", "name of the project")
    // Optional positional type: `npm create` treats `-t` as its own `--tag`
    // flag, so `npm create keycloak-theme my-theme -t admin` arrives here as
    // `my-theme admin`.
    .argument("[type]", "account or admin", parseType)
    .usage(`${chalk.green("<name>")} ${chalk.green("[type]")} [options]`)
    .option(
      "-t, --type <type>",
      "the type of ui to be created either `account` or `admin`",
      parseType,
    )
    .action(async (name, typeArg, options) => {
      try {
        const type = options.type || typeArg || (await promptType());
        console.log(
          `Creating a new ${chalk.green(name)} project of type ${chalk.green(type)}`,
        );

        await createProject(name, type);
        done(name);
      } catch (error) {
        console.error(
          chalk.red(error instanceof Error ? error.message : error),
        );
        process.exitCode = 1;
      }
    })
    .on("--help", () => {
      console.log();
      console.log(`    Only ${chalk.green("<name>")} is required.`);
      console.log(
        `    If ${chalk.green("[type]")} / ${chalk.blue("--type")} is omitted, you will be prompted.`,
      );
      console.log();
      console.log(
        `    Type can be passed as ${chalk.green("[type]")} or ${chalk.blue("--type")}:`,
      );
      console.log(
        `      - ${chalk.green("account")} for an account ui based ui`,
      );
      console.log(`      - ${chalk.green("admin")} for an admin ui based ui`);
      console.log();
      console.log("    Examples:");
      console.log(
        `      ${chalk.cyan("npm create keycloak-theme my-theme admin")}`,
      );
      console.log(
        `      ${chalk.cyan("npm create keycloak-theme my-theme -- --type admin")}`,
      );
      console.log();
    })
    .parse(process.argv);
}

function cloneQuickstart(type) {
  return new Promise((resolve, reject) => {
    mkdtemp(join(tmpdir(), "template-"), async (err, dir) => {
      if (err) return reject(err);
      simpleGit()
        .clone("https://github.com/keycloak/keycloak-quickstarts", dir, {
          "--single-branch": undefined,
          "--branch": "main",
        })
        .then(() => resolve(join(dir, `extension/extend-${type}-console-node`)))
        .catch(reject);
    });
  });
}

async function createProject(name, type) {
  const templateProjectDir = await cloneQuickstart(type);
  const projectDir = join(resolve(), name);
  await fs.mkdir(projectDir);
  await fs.copy(templateProjectDir, projectDir);
  const filename = fileURLToPath(import.meta.url);
  const templateDir = join(dirname(filename), "templates");
  const templateFiles = await searchFile(templateDir, "mu");
  const view = {
    name,
    type,
    Type: type.charAt(0).toUpperCase() + type.slice(1),
    version: packageJson.version,
  };

  for (const file of templateFiles) {
    const relative = file.substring(templateDir.length).replace(/^[/\\]/, "");
    // Account-only theme FTL; keep the quickstart admin theme as-is.
    if (type === "admin" && /theme[/\\]my-account[/\\]/.test(relative)) {
      continue;
    }

    const dest = relative.substring(0, relative.length - 3);
    const destPath = join(projectDir, dest);
    await fs.ensureDir(dirname(destPath));
    const contents = await fs.readFile(file, "utf8");
    await fs.writeFile(destPath, Mustache.render(contents, view));
  }

  // The admin quickstart still imports AccountEnvironment, which the admin UI
  // package does not export. Align the generated sources with AdminEnvironment.
  if (type === "admin") {
    await fixAdminEnvironmentImports(projectDir);
  }
}

async function fixAdminEnvironmentImports(projectDir) {
  const appTsx = join(projectDir, "src", "App.tsx");
  if (await fs.pathExists(appTsx)) {
    const contents = await fs.readFile(appTsx, "utf8");
    const updated = contents.replaceAll(
      "AccountEnvironment",
      "AdminEnvironment",
    );
    if (updated !== contents) {
      await fs.writeFile(appTsx, updated);
    }
  }

  const environmentTs = join(projectDir, "src", "environment.ts");
  if (await fs.pathExists(environmentTs)) {
    const contents = await fs.readFile(environmentTs, "utf8");
    if (contents.includes("BaseEnvironment")) {
      await fs.writeFile(
        environmentTs,
        `import type { AdminEnvironment } from "@keycloak/keycloak-admin-ui";
import { getInjectedEnvironment } from "@keycloak/keycloak-ui-shared";

export const environment = getInjectedEnvironment<AdminEnvironment>();
`,
      );
    }
  }
}

async function searchFile(dir, fileName) {
  const result = [];
  const files = await fs.readdir(dir);

  for (const file of files) {
    const filePath = join(dir, file);
    const fileStat = await fs.stat(filePath);

    if (fileStat.isDirectory()) {
      result.push(...(await searchFile(filePath, fileName)));
    } else if (file.endsWith(fileName)) {
      result.push(filePath);
    }
  }
  return result;
}

function done(appName) {
  console.log();
  console.log(`Success! Created ${appName} at ./${appName}`);
  console.log("Inside that directory, you can run several commands:");
  console.log();
  console.log(chalk.cyan(`  npm run start-keycloak`));
  console.log("    Download and starts a keycloak server.");
  console.log();
  console.log(chalk.cyan(`  npm run dev`));
  console.log("    Starts development server.");
  console.log();
  console.log(chalk.cyan(`  mvn package`));
  console.log(
    "    Bundles the app into a jar file that can be deployed to a keycloak ",
  );
  console.log(
    `    server by putting it in the ${chalk.green("providers")} directory.`,
  );
  console.log();
  console.log("We suggest that you begin by typing:");
  console.log();
  console.log(chalk.cyan("  cd"), appName);
  console.log(`  ${chalk.cyan(`npm install`)}`);
  console.log(`  ${chalk.cyan(`npm run start-keycloak &`)}`);
  console.log();
  console.log(`  ${chalk.cyan(`npm run dev`)}`);
  console.log();
  console.log("👾 🚀 Happy hacking!");
}

main();
