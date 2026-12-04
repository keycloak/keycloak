# Keycloak Roadmap

Keycloak uses GitHub Issues and Milestones as its living roadmap.
This document explains how roadmap planning works and how to get involved rather than listing individual items, which would quickly become outdated.

## Vision

Keycloak aims to be easy to use and lightweight, making it simple for application developers to secure modern applications and services.
For more details see [GOVERNANCE.md](GOVERNANCE.md#vision).

## Release Cycle

Keycloak ships approximately four minor releases per year with new features, and a major release every 3–4 years.
See [RELEASES.md](RELEASES.md) for details on versioning, backwards compatibility, and the release process.

## Feature Lifecycle

New capabilities graduate through Experimental, Preview, and Supported stages.
See [docs/features.md](docs/features.md) for details on each level.

## Tracking Roadmap Items

The authoritative view of what is planned, in progress, and completed is on the [GitHub Keycloak project planning board](https://github.com/orgs/keycloak/projects/66/views/7).

It has the following tabs:

* **Roadmap**: All features, enhancements, milestones, deprecations and end-of-life grouped by release. Use the quick filter on the left to see different item types. 

* **Breaking Changes**: All end-of-life items connected to the next major release

* **Popular proposals**: Features and enhancements sorted by community votes (updated daily), together with linked pull requests and milestones.

The [GitHub Milestones](https://github.com/keycloak/keycloak/milestones) show planned release dates for each release, though only important issues are assigned to a milestone. To find issues that were completed for a release, filter by its [`release/...` label](https://github.com/keycloak/keycloak/labels?q=release%2F), for example `release/27.0.0`.

The [Nightly Release Notes](https://www.keycloak.org/docs/nightly/release_notes/index.html) and the [Nightly Upgrading Guide](https://www.keycloak.org/docs/nightly/upgrading/) provide information about functionality already completed for the next upcoming release.

## Roadmap Change Process

Anyone can propose a new feature or enhancement by [opening a GitHub Issue](https://github.com/keycloak/keycloak/issues/new/choose).
For larger changes, open a [GitHub Discussion](https://github.com/keycloak/keycloak/discussions/categories/ideas) first to gather feedback before implementation begins.
Very large proposals may use a design document in the [Keycloak Community repository](https://github.com/keycloak/keycloak-community/tree/main/design).

Maintainers review proposed items and decide on prioritization and milestone assignment.
If consensus cannot be reached, items are accepted with at least 2/3 maintainer approval as described in [GOVERNANCE.md](GOVERNANCE.md).

Keycloak is a community-driven project.
Roadmap decisions are made based on the needs of the project and its users, not directed by any single vendor.

## How to Get Involved

* **Upvote issues** with a :+1: reaction to signal interest and help steer the roadmap
* **Subscribe to issues** you care about to track progress and join the discussion
* **Propose ideas** through [GitHub Discussions](https://github.com/keycloak/keycloak/discussions/categories/ideas)
* **Try [nightly releases](https://www.keycloak.org/nightly/)** to provide early feedback on upcoming features
* **Contribute code** - see [CONTRIBUTING.md](CONTRIBUTING.md) for guidelines
* **Provide feedback** on experimental and preview features through their linked
  [GitHub Discussions](https://github.com/keycloak/keycloak/discussions/categories/feedback)
