Updating Database Schema
========================

Keycloak supports automatically migrating the database to a new version by applying changesets to the existing database.
A schema change must transform both the schema and any existing data.

This includes changes to:

* Realm entities
* User entities
* User session entities
* Event entities

Creating a changeset
--------------------

Database change-sets are defined as XML files located in
[`model/jpa/src/main/resources/META-INF`](../model/jpa/src/main/resources/META-INF).
There's a separate file for each release that requires database changes.
The format is inspired by Liquibase but is parsed by Keycloak and supports only a subset of it.
[`keycloak_jpa_changelog_1_0.xsd`](../model/jpa/src/main/resources/schema/keycloak_jpa_changelog_1_0.xsd) is the reference for the supported elements and attributes, and for what each of them does.
Declare it in the `databaseChangeLog` element as in the existing files, so that an IDE validates and documents the file.

Add the changeset to the file of the unreleased version, which is the last one included in [`jpa-changelog-master.xml`](../model/jpa/src/main/resources/META-INF/jpa-changelog-master.xml) unless a release tag for that version exists.
Do not add changesets to the file of a released version, and never change the ID, author, file, changes, or `modifySql` of a released changeset, because the updater identifies recorded changesets by their ID, author, and file, and does not verify checksums, so an edit is silently ignored on existing databases.
`ChangelogBaselineTest` fails on such an edit.
Comments and preconditions are not part of the baseline checked by `ChangelogBaselineTest`, so they may be corrected in a released changelog, for example a wrong `onSqlOutput` or a misleading comment.
A precondition change still alters what runs for databases that have not yet applied the changeset, so test it as for a new changeset.
If there is no file for the upcoming release, create `jpa-changelog-<version>.xml` and reference it from the master file.
Use `keycloak` as the author and a unique ID that starts with the target release.
Keep operations in separate changesets when they need different preconditions or a defined order.
Use recent changelogs as examples and the XSD for the supported changes.
When a change needs an element or attribute that the XSD does not declare, add it to `ChangelogSchema`, `ChangelogSqlGenerator` and the XSD together; `ChangelogXsdTest` fails when the XSD and `ChangelogSchema` differ.

Supporting automatic and manual migration
-----------------------------------------

An automatic migration applies each generated SQL statement to the connected database before the updater evaluates the next changeset.
With `migration-strategy=manual`, the updater writes the statements to a script instead.
An empty database is still initialized automatically unless `--spi-connections-jpa--quarkus--initialize-empty=false` is also set, so use both options to generate a script for the empty-database case.
The database used to generate the script is not changed by those statements, so a precondition or custom change cannot observe a table, column, index, or data update emitted earlier in the same script.

Review every changeset as both a live update and a script-generation step.
Check whether its decision depends on the database before the script, on the result of an earlier statement in the script, or on persisted changeset history.

Starting versions
-----------------

Upgrades do not have to be sequential, so a database at 22.0 can be migrated directly to the latest release.
The updater runs every changeset not recorded in `DATABASECHANGELOG`, in order, so a changeset can follow any earlier changeset of any release, not only those of its own changelog file.
The generation database of a script stays at the starting version and lacks the objects of every changeset since then.

Never assume a starting version, such as the previous release.
Check each changeset for these starting points:

* an empty database, where every earlier changeset is in the script
* a database at any earlier release, where the changesets since that release are in the script
* a database that recorded an earlier changeset but lacks its object, as with a deferred index

For a data migration, also check the representation of the data at each starting point.
A data change of an earlier release, such as a custom change that moves a value to a new column, is only part of the script and has not run on the generation database.
That database still holds the data in the older form, so a changeset that reads data must read the form its starting version has.

Choosing `onSqlOutput`
----------------------

`onSqlOutput` controls preconditions while the script is generated:

* `TEST` evaluates the precondition against the database used to generate the script and includes or skips the changeset from that result.
  Use it when that database has all the state the precondition needs for every possible starting version, such as a database type check.
* `IGNORE` skips the evaluation and emits the changeset unconditionally, while the precondition still protects automatic migration.
  Use it when an earlier changeset in the same script creates or alters the state being tested, or when the starting version may predate it.

`IGNORE` is the default when `onSqlOutput` is omitted, so state the value you intend.
Do not use `FAIL`: in script mode it always fails the precondition, so `onFail="MARK_RAN"` silently drops the changeset from the script and `HALT` aborts the script generation.

Do not use `TEST` for an `indexExists` or `columnExists` check when a changeset of any earlier release could create the target in the same script, because the generation database does not have it yet.
The organization migration in [`jpa-changelog-26.8.0.xml`](../model/jpa/src/main/resources/META-INF/jpa-changelog-26.8.0.xml) uses `IGNORE` for work that relies on a column added earlier in the same script.
A guard that only makes a changeset idempotent, such as `TEST` with `not columnExists` before an `addColumn` (see `26.8.0-org-domain-add-realm-id`), is fine when no earlier changeset of any release adds that column.
Do not copy a comment that says an object "existed before" a release: it holds only for starting versions after that object was added.

Checking persisted changeset history
------------------------------------

The `changeSetExecuted` precondition reads the changesets recorded in `DATABASECHANGELOG` plus those processed earlier in the same run, which during script generation also includes changesets that were only written to the script.
It cannot distinguish a changeset applied by an earlier Keycloak version from one emitted earlier in the current script.

Use the `changeSetPersisted` precondition when the decision must be based on the `DATABASECHANGELOG` table as it exists before the script is run.
It is not part of the Liquibase format.
Supply the exact changeset ID, author, and file as the attributes `id`, `author` and `changeLogFile`, where `changeLogFile` must match `FILENAME` in that table, for example `META-INF/jpa-changelog-26.5.0.xml`.
Custom preconditions (`customPrecondition`) are not supported.

The precondition runs against the generation database, so use it with `onSqlOutput="TEST"`; with `IGNORE` it is never evaluated.
Combine it with an existence check, as in `or(indexExists, not(changeSetPersisted))`.
The changeset then runs if the object exists, or if the changeset that creates it is not persisted, because the starting version predates it and the script emits it earlier.
It is skipped only when that changeset is persisted but the object is missing, which is how a deferred index looks.

Creating and replacing indexes
------------------------------

A new index is a `createIndex` changeset.
Add a `not indexExists` precondition with `onSqlOutput="TEST"` and `onFail="MARK_RAN"` when an operator may already have created an index with that name, for example from SQL logged for a deferred index.
This is safe in script mode only if no changeset of any earlier release can create the index in the same script.
Use a `dbms` precondition when only some databases get the index, and `modifySql` for database-specific syntax such as a filter.
`26.8.0-51854-add-filtered-broker-session-idx` does both for PostgreSQL and SQL Server.

[`ChangeSetRunner`](../model/jpa/src/main/java/org/keycloak/connections/jpa/updater/jdbc/ChangeSetRunner.java) applies the threshold to every `createIndex` changeset.
During an automatic migration it skips the index when the table has more rows than the `index-creation-threshold` option of the `connections-jpa-updater` provider, which defaults to 300000 and is disabled by zero or a negative value.
The rows are counted when the changeset runs, so whether an index is deferred depends on the data and on the starting version, and a table created earlier in the same migration is empty, so its index is created.
The changeset is still recorded as executed, and the database index checker creates the missing index after startup where supported, applying the same `modifySql`, or logs the SQL for an operator.
Manual migration always emits the index statement.
Add an upgrade guide entry for a new index on a table that can exceed the threshold, as the `EVENT_ENTITY` entry in [`changes-26_4_0.adoc`](documentation/upgrading/topics/changes/changes-26_4_0.adoc) does.

Account for the deferral when a later release drops or replaces an index.
For a drop followed by creation under the same name, emit the drop if the index exists or if its creating changeset is not in persisted history.
A script that emitted the old index earlier can then replace it, and automatic migration avoids dropping an index it deferred.
See the `26.8.0-51851-drop-old-expiration-*` changesets.

Writing custom Java changes
---------------------------

The class of a `customChange` must implement [`JpaMigrationTask`](../model/jpa/src/main/java/org/keycloak/connections/jpa/updater/jdbc/JpaMigrationTask.java), whose `generateStatements` returns the SQL statements to run.
The `class` attribute is the fully qualified name of the task, which must have a public no-argument constructor.
It generates SQL statements in both modes, and its Java logic runs against the connected database even when the migration only writes a script.
Generate SQL that is valid when the script is applied later, and do not mutate data from the generation logic.
Do not make generation depend on schema or data produced by earlier statements in the same script, nor on tables or columns added by changesets after the starting version.
For example, the default `isApplicable` of `JpaMigrationTask` is false when the generation database has no `REALM` table or no realm rows, so a task that keeps it cannot migrate data for a script generated against an empty database.
A missing table or column only justifies emitting nothing when no data can exist in any form.
It can also mean that the data is still in the representation an earlier release replaced: a 25.x database has no `IDENTITY_PROVIDER.ORGANIZATION_ID`, but its organizations and their identity provider links are in the `kc.org` entries of `IDENTITY_PROVIDER_CONFIG`.
Skipping on the missing column would drop that data from the script, so read the older representation as well; [`JpaUpdate26_0_0_IdentityProviderAttributesMigrationTask`](../model/jpa/src/main/java/org/keycloak/connections/jpa/updater/jdbc/task/JpaUpdate26_0_0_IdentityProviderAttributesMigrationTask.java) is the change that moves it.
Prefer set-based, repeatable SQL, which does not read data during generation, and database-aware object quoting, as in [`JpaUpdate26_8_0_PopulateOrgDomainRealmIdTask`](../model/jpa/src/main/java/org/keycloak/connections/jpa/updater/jdbc/task/JpaUpdate26_8_0_PopulateOrgDomainRealmIdTask.java).

Running the changelog tests
---------------------------

Keycloak parses the changelog files at runtime, see [`ChangelogXmlParser`](../model/jpa/src/main/java/org/keycloak/connections/jpa/updater/jdbc/xml/ChangelogXmlParser.java), so there is no generation step after editing one.
Run the tests of `model/jpa`, which check the changelog files:

    ./mvnw -pl model/jpa test

* `ChangelogXsdTest` fails when the XSD and `ChangelogSchema` differ.
* `ChangelogXmlParserTest` checks parsing and SQL generation.
* `ExpectedIndexManifestTest` checks the indexes expected after the migration.
* `ChangelogBaselineTest` fails when a released changeset was changed or removed, because the updater treats a changeset as applied when its ID, author, and file are in the history table and does not verify checksums, so an edit would be ignored on existing databases.
  Preconditions are not part of the baseline.
  The changesets of the changelog included last in the master file are not checked.
  When you add a new changelog file, the previous one becomes released and the test fails until you regenerate [`changelog-baseline.txt`](../model/jpa/src/test/resources/changelog-baseline.txt) with `-Dkc.regenerateChangelogBaseline=true`.
  Review the diff: it must only add lines, unless a change is safe for databases that already ran the changeset.

Rolling updates compatibility
-----------------------------

The `rolling-updates:v2` feature only supports rolling updates of Keycloak patch releases, therefore database changes are only tracked in release branches and not in `main`.
Tracking is active in a module when `src/main/resources/META-INF/rolling-upgrades-supported-changes.json` or `rolling-upgrades-unsupported-changes.json` exists in it, and the tests below do nothing otherwise.

* `ChangelogBaselineTest#testRollingUpgradesChangeSetsTracked` in `model/jpa` checks the changesets.
* `MigrationCompatibilityTest` in `model/storage-private` checks the `org.keycloak.migration.migrators.Migration` implementations registered in `DefaultMigrationManager`.

Every changeset and `Migration` must be listed in exactly one of the two files.
The supported file lists changes that are compatible with a rolling update, the unsupported file lists the incompatible ones.
The test fails when a change is listed in neither file or in both files, and the failure message names the unrecorded entries.
Decide whether the change is compatible with a rolling update and add it to the matching file by hand, using this format:

    {
      "changeSets" : [ { "id" : "<id>", "author" : "<author>", "filename" : "<filename>" } ],
      "migrations" : [ { "class" : "<fully-qualified-class-name>" } ]
    }

`model/jpa` only uses `changeSets` and `model/storage-private` only uses `migrations`.

When creating a release branch, everything that exists at that point is considered supported, as it is the initial database state of the release stream.
Record it by running the tests with `-Dkc.snapshotRollingUpgrades=true`, which writes the supported file with all current entries and the unsupported file with empty arrays, and commit both files:

    ./mvnw -am -pl model/jpa,model/storage-private test -Dtest=ChangelogBaselineTest,MigrationCompatibilityTest -Dkc.snapshotRollingUpgrades=true -Dsurefire.failIfNoSpecifiedTests=false

Testing database migration
--------------------------

Test automatic migration and the generation and execution of a manual script on an empty database and on an upgrade with existing data, for every affected database family.
The tests below start from an empty database and from 19.0.3.
For any other starting version, check by hand which objects of earlier changesets the generation database would lack.
A custom change that reads data needs a test that generates the script from the oldest release that can hold that data, with rows in the tables it reads: 19.0.3 has no organizations, so it cannot show how organization data is migrated from 25.x.

### Empty database

`testManualScriptProducesTheSchemaOfTheAutomaticMigration` in the PostgreSQL, MariaDB, and MySQL `*DistTest` classes of [`org.keycloak.it.storage.database.dist`](../quarkus/tests/integration/src/test/java/org/keycloak/it/storage/database/dist) is the main safety net.
It uses [`ManualMigrationParity`](../quarkus/tests/integration/src/test/java/org/keycloak/it/storage/database/ManualMigrationParity.java) to compare the tables, columns, keys, indexes, sequences, and persisted changesets of the automatic migration and of the manual script.
Do not add a parity-test exception for a new intentional change; make both modes agree.
They need the `test-database` profile and a container runtime, see [`quarkus/README.md`](../quarkus/README.md#running-database-tests).
SQL Server and Oracle have no such comparison, so inspect the generated script for them.
Quoting, filtered indexes, data types, and online index support differ between vendors.

### Upgrade with existing data

`MigrationTest` upgrades a database created by an older release and checks the migrated data.
Run it with `-Dmigration.mode=auto` and `-Dmigration.mode=manual`, see the [database migration test instructions](../testsuite/integration-arquillian/HOW-TO-RUN.md#db-migration-test) and [`tests-db.md`](tests-db.md).

### Deferred indexes

Changes involving deferred indexes must keep [`DatabaseIndexCheckerTest`](../tests/base/src/test/java/org/keycloak/tests/db/DatabaseIndexCheckerTest.java) passing, see the [test framework documentation](../test-framework/docs/RUNNING_TESTS.md) for running it against a database.
No migration test sets the threshold, and their tables are far below the default of 300000 rows, so they do not defer an index.
To exercise deferral, start the server with a low threshold, for example `--spi-connections-jpa-updater--jdbc--index-creation-threshold=1`, against a database with rows in the table that is at an earlier release, because the migration only runs when the stored version differs from the server version.
Check that the log has "Following index should be created", that the changeset is in `DATABASECHANGELOG`, and that the index is missing.
The index checker then creates the index after startup or logs the SQL, depending on the database, so check the result on each affected database.

To only check that the server starts against an empty database, see [`building.md`](building.md) and [`tests.md`](tests.md).
