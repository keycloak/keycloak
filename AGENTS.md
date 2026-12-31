# Instructions for AI Agents

## Creating Issues

Issues must be created using the repository's issue templates. Do not create blank issues.

Read the issue templates in `.github/ISSUE_TEMPLATE/` to understand the available types, required fields, and options. Choose the right template based on its `name` and `description` fields. Do not use the Task or Milestone templates -- those are for maintainers.

When creating an issue via the GitHub CLI or API, read the chosen template and format the issue body so that each field appears as a `### <label>` markdown header followed by the response. Fill in all required fields. For dropdowns, use exactly one of the values listed in the template's `options`.

Example for a bug report's area field (from the `Area` dropdown in `bug.yml`):

```
### Area

<one of the options from the template>
```

Issue titles:

* For bug reports, name the problem, not the solution.
* For enhancement requests, describe the proposed change.

Issues for flaky tests get the `flaky-test` label and issues for flaky CI jobs get the `flaky-job` label.
A flaky test or flaky CI job issue references a CI failure on specific versions, so the versions to fix are known when it is created: also add the `backport/<version>` labels for all supported versions the fix should be applied to.
Do not add `backport/<version>` labels to any other kind of issue, as they can only be added once the scope of the fix and its regression risk are understood.

The issue template sets the issue type through its `type` field, but that is not applied when creating an issue via the GitHub CLI or API.
Set the type explicitly to the `type` value of the chosen template, for example `gh issue create --type bug`.

When writing issue and pull request descriptions, put each paragraph on a single line, as GitHub renders single newlines in descriptions as line breaks. In Markdown files in the repository, put each sentence on its own line.

## Security vulnerabilities

Do not create public issues for security vulnerabilities. Follow the process in [SECURITY.md](SECURITY.md).

## Contributing code

See [CONTRIBUTING.md](CONTRIBUTING.md) for guidelines on pull requests, testing, documentation, and commit messages.

* Sign off every commit with `git commit --signoff`.
* Create pull requests as drafts, and only when asked.
* In pull request descriptions, state rationales, assumptions, and decisions. Do not repeat the issue or the code change. Put each paragraph on a single line.
  Keep them short: a `Closes #NNNN` line, optionally one sentence of rationale if it is not obvious from the issue, and a short "Decisions and assumptions" list.
  Do not add sections like Summary, Root Cause, Solution, Changes, Advantages, or Testing, and do not use emojis.
  Disclose AI agent usage in a single short sentence, as required by [CONTRIBUTING.md](CONTRIBUTING.md#use-of-generative-ai), instead of a promotional footer.
  Mention testing only if something is non-obvious.
* Spotless formatting is verified automatically during compilation. Run `./mvnw spotless:apply` to fix violations (see [CONTRIBUTING.md](CONTRIBUTING.md#spotless)).
* Use the Maven Wrapper (`./mvnw`), not system Maven. Build setup and toolchain versions are in [docs/building.md](docs/building.md).
* Prefer targeted module builds over full-repo runs, which can take hours: `./mvnw install -DskipTests -pl <module> -am` to install a module and its upstream modules, and `./mvnw test -pl <module>` to test only that module.
* New integration tests go in `tests/` (see [tests/docs/README.md](tests/docs/README.md)), never in `testsuite/`. Do not introduce new test frameworks or mocking frameworks (see [docs/tests-development.md](docs/tests-development.md)).
* For UI changes in `js/`, see [js/apps/admin-ui/CONTRIBUTING.md](js/apps/admin-ui/CONTRIBUTING.md) and [js/CODING_GUIDELINES.md](js/CODING_GUIDELINES.md).
