# CI/CD architecture

| | |
| --- | --- |
| **Describes** | The workflows of `main` in this repository and the version rules of its tags, checked against the files in `.github/workflows/`. |
| **Related** | The [regression coverage](../testing/REGRESSION_COVERAGE.md) says which tests protect which decision. |
| **Paths** | `S/` is `.github/workflows/` in this repository. |

**Contents:** [1 Overview](#1-overview) · [2 Architecture](#2-architecture) · [3 Security boundaries](#3-security-boundaries) · [4 Version management](#4-version-management) · [5 Design patterns](#5-design-patterns) · [6 Applicability, boundaries and gaps](#6-applicability-boundaries-and-gaps) · [7 End-to-end scenarios](#7-end-to-end-scenarios) · [8 Public exposure](#8-public-exposure) · [9 References and glossary](#9-references-and-glossary)

## 1. Overview

This repository (`tetherless-labs/cithara`) holds the app code, the tests and the CI. CI proves that the code builds and passes tests. It uses no secret and a read-only token.

Signed release files are built outside this repository, by a separate private release process that reads a tagged commit reachable from `main`. This repository has no release workflow, holds no signing material and no repository secret, and no workflow here can reach that process. Each release names its source by tag and commit.

## 2. Architecture

| Workflow | Trigger | Secrets | `GITHUB_TOKEN` | Uploads |
| --- | --- | --- | --- | --- |
| `S/ci.yml`: `check`, one job for each flavour ([below](#the-check-jobs)), and `build-release` (unsigned Full, Libre and Play release builds) | Pull request from a branch of this repository (fork pull requests: jobs skipped), push to `main` or `development` | None | `contents: read` | `check` only on failure: `app/build/reports/`, as `check-reports-<flavour>`. `build-release`: nothing. |
| `S/server-integration.yml` (Docker-backed server suites; a step before the suite runs the self-test of the expected-results guard) | Weekly schedule, manual | None; test accounts are generated and masked | `contents: read` | `tools/api-compat/results/`, 30 days |
| `S/offline-suite.yml` (offline emulator suite) | Weekly schedule, manual | None; test accounts are generated and masked | `contents: read` | `tools/api-compat/results/`, 30 days |

```mermaid
flowchart LR
    subgraph Src["This repository (public)"]
        Code["App code and tags v*"]
        CI["ci.yml, server-integration.yml, offline-suite.yml"]
    end
    Ext["Separate private release process"]
    Maint(["Maintainer"])

    Maint -- "pushes to main, pushes tag" --> Code
    Code --> CI
    Ext -- "reads a tagged commit" --> Code
    CI -. "no path to" .-x Ext
```

### The check jobs

`check` is a matrix: three jobs on three runners, at most 90 minutes each. A failure in one does not stop the others (`fail-fast: false`).

| Job | Gradle tasks | Before Gradle, blocking | After Gradle |
| --- | --- | --- | --- |
| `Check (full)` | `check` without the unit tests of Libre and Play: lint and all other checks, unit tests of Full | Self-tests of the two scripts in `tools/ci`; static baseline check | Baseline check of the results of this flavour (blocking, also after a failure); test summary; Media3 contract report; reports uploaded on failure |
| `Check (libre)` | Unit tests of Libre | Same | Same |
| `Check (play)` | Unit tests of Play | Same | Same |

Together the three run every task of `./gradlew check`, which stays the command to use locally. A job sees its own results only: a flavour without results fails its job, and the self-test fails in every job when a flavour is missing in the matrix.

## 3. Security boundaries

| Aspect | Rule |
| --- | --- |
| Who runs here | Only the owner's pushes and same-repository pull requests. The repository setting `pull_request_creation_policy` lets collaborators only open pull requests; issues are open to everyone. As a second line of defence, jobs skip fork pull requests (`github.event.pull_request.head.repo.full_name == github.repository`), and runs of all external contributors need approval before they start. |
| Credentials | Read-only `GITHUB_TOKEN` (`contents: read` at workflow level), `persist-credentials: false` on checkout, no repository secret. The suites generate their test accounts at run time and mask them in the log. |
| Uploads | No installable package. Each `check` job uploads `app/build/reports/` on failure. The suites upload only `tools/api-compat/results/`, never `.secrets/` or `.data/`. |
| Reach | No workflow here can start or read the release process. |

Action pinning: third-party actions (`gradle/actions/setup-gradle`, `test-summary/action`) are pinned to a full commit SHA. GitHub-owned actions (`actions/checkout`, `actions/setup-java`, `actions/upload-artifact`) use a major tag ([§6](#6-applicability-boundaries-and-gaps)).

Gradle cache: `setup-gradle` runs with `cache-read-only` when the pull request comes from another repository. Because fork pull requests run no job, this is a second line of defence.

## 4. Version management

```mermaid
flowchart LR
    G["versionName in app/build.gradle"] --> C["CHANGELOG section ## [version]"]
    C --> T["Tag v{version} on a commit of main, pushed by the maintainer"]
    T --> R["Release process reads the tag"]
```

| Item | Rule |
| --- | --- |
| `versionName` | Set in `app/build.gradle`. The tag must equal `v<versionName>`. |
| `CHANGELOG.md` | A section `## [<version>]` for each released version. |
| Tag | `v<version>`, on a commit reachable from `main`, pushed by the maintainer. |
| `-dev` versions and tags | Never released, in the tag or in `versionName`. |

## 5. Design patterns

| Pattern | Purpose | Application | Participants | Rationale | References |
| --- | --- | --- | --- | --- | --- |
| Least privilege | Limit what a stolen token can do | `permissions: contents: read` at workflow level in all three workflows; no secret | All source workflows | Smallest possible grant | `S/ci.yml`, `S/server-integration.yml`, `S/offline-suite.yml` |
| Fail-closed trigger for forks | Fork code must not run here | Each `ci.yml` job has an `if` that skips pull requests whose head repository is not this one | `check`, `build-release` | A skipped job runs nothing, even after approval | `S/ci.yml` |
| No secrets in CI | Nothing to leak from a test run | Test accounts generated at run time, masked in the log, deleted at the end (`if: always()`) | Suites | Public logs and artifacts stay free of credentials | `S/server-integration.yml`, `S/offline-suite.yml` |
| Pinned dependencies | A retagged third-party action must not change what runs | Full SHA for third-party actions | `setup-gradle`, `test-summary/action` | Supply-chain control | `S/ci.yml` |
| Known upstream defects reported, not hidden | A Media3 contract that the library violates must stay visible without blocking the application tests | Tests of the package `media3contract` carry `@KnownUpstreamDefect` (issue, affected Media3 versions) per test. On those versions `Media3ContractRule` turns an assertion failure that matches the defect's declared failure into a skip whose message names the defect; any other failure blocks `check`. A blocking step first runs the script's self-test (`tools/ci/test_media3_contract_report.py`). The step "Media3 contract report" (`tools/ci/media3-contract-report.py`, always run, never failing) lists known failures, unexpected passes and passes on unlisted versions in the summary of each `check` job, for its flavour, with a warning annotation each. | `check` | Application tests stay blocking; a fixed upstream defect shows up as an unexpected pass, to be reviewed | `S/ci.yml`, `tools/ci/media3-contract-report.py` |
| Approved behaviour compared with what ran | A test that is deleted, renamed, skipped, filtered out or moved to fewer flavours leaves `./gradlew check` green | The behavioural specifications (approved descriptions of what the user sees, `docs/testing/specifications/`) name their tests; `baseline.tsv` and `scenarios.tsv` there hold the accepted state. Before Gradle, each `check` job runs the self-test and `static` of `tools/ci/spec_baseline.py` (texts, states and named tests equal the accepted state). After Gradle, also when it failed, `results` requires every named test of the job's flavour; the three jobs together cover all flavours. Both steps block; the summary counts passes apart from known deviations, observations, pending revalidations and gaps. | `check` | A lowered or reworded expectation must appear in a diff of the two tables | `S/ci.yml`, [format and limits](../testing/specifications/README.md) |
| Expected results as a guard | A skipped case does not fail Gradle, so a case skipped by mistake or missing would leave a run green | Each server has a reviewed list of the outcome of every case (`tools/api-compat/expected-results/<server>.tsv`). After the Gradle run, `run-integration.sh` compares the results with it: an unexpected skip or a missing case fails the job. A workflow step before the suite runs the check's self-test. | Server-integration jobs | Legitimate skips (a server without a feature) stay visible and reviewed; the list is regenerated after a reviewed run on fresh data, as described in `tools/api-compat/README.md` | `S/server-integration.yml`, `tools/api-compat/expected_results.py` |
| Separation of build and release | CI must not be able to sign | Signing happens in another repository that no workflow here can reach | This repository, release process | A change to source or workflows here cannot sign a release | [§1](#1-overview) |

## 6. Applicability, boundaries and gaps

| Choice | Component | Status | Rationale / implication |
| --- | --- | --- | --- |
| Secret isolation | Source workflows | Applicable | They hold no repository secret (none at repository, environment or organization level). Signing material must never be made available to this repository. |
| | Release workflow | Applicable | None exists on the current `main`: a `v*` tag pushed on a current commit starts nothing. |
| | Older commits | Implementation gap | Older commits (including the commit of tag v4.33.0) still contain a former tag-triggered `release.yml`. A `v*` tag pushed on such a commit runs that old file. It stops at its keystore step, because this repository has no signing secret, before it creates anything. A ruleset limits who can create `v*` tags (see the "Rules for `main` and `v*` tags" row). |
| SHA pinning of actions | Third-party actions | Applicable | Pinned by SHA. |
| | GitHub-owned actions (major tags) | Partially applicable | No secret is available and the token is read-only, so the major tag is accepted for easy updates. |
| Behavioural baseline check | `check` | Partially applicable | It detects, it does not prevent: whoever can change the files can change the check, and no status check is required. Tests on real servers and devices are not run by it (for servers it reads the committed expected results, for devices it sees only that the test exists). |
| Fork pull requests | `ci.yml` | Applicable | Jobs skip them. Contributors see no CI result on a fork pull request; the owner runs it from a branch of this repository if wanted. |
| | Suites | Not applicable | Schedule and manual triggers only. |
| Gradle cache | `ci.yml` | Applicable | Read-only for pull requests from another repository (they run no job). |
| Artifact uploads | `build-release` | Applicable (none) | Builds unsigned and uploads nothing. |
| | `check`, suites | Partially applicable | Reports or results only, never packages or credentials. |
| Pull request creation | Repository setting | Applicable | Collaborators only; issues are open to everyone (read on 2026-12-23). |
| Fork-workflow approval for outside contributors | Repository setting | Applicable | Runs of all external contributors need approval (read on 2026-12-23). |
| Rules for `main` and `v*` tags | Repository rulesets | Applicable | `main`: no force push, no deletion, no exceptions; no status check and no review is required. `v*` tags: only the repository owner's role can create them; they cannot be moved or deleted (read on 2026-12-23). |

## 7. End-to-end scenarios

### 7.1 Pull request from a fork

Objective: a fork pull request, possible only for a collaborator. Patterns: least privilege, fail-closed trigger (second line of defence).

```mermaid
sequenceDiagram
    actor X as Collaborator
    participant S as This repository
    participant C as ci.yml
    participant E as Release process
    X->>S: Open pull request from a fork
    S->>C: Run requested
    C->>C: Jobs skipped: the head repository is a fork
    C-->>S: No job ran
    Note over C,E: No credential and no trigger reach the release process
```

Outcome: outside users cannot open the pull request; for a collaborator's fork pull request, the jobs are skipped, so no code of the fork runs here. The owner reviews the change and runs it from a branch of this repository if wanted. Issues stay open to everyone.

## 8. Public exposure

What is public with this repository:

| Asset | Public | Note |
| --- | --- | --- |
| Git history | Yes | A dedicated secret scan was a step before publication. |
| Tags | Only pushed tags | A `v*` tag on a current commit starts no workflow here. Older commits: [§6](#6-applicability-boundaries-and-gaps). |
| Release files | None produced here | No workflow in this repository builds or uploads release files. |
| Secrets | None | None is set in this repository. |
| Runs, logs, artifacts | Yes, until they expire | Test credentials are masked. |
| Workflow files | Yes | They contain no secret values. |

## 9. References and glossary

| Reference | Content |
| --- | --- |
| `S/ci.yml`, `S/server-integration.yml`, `S/offline-suite.yml` | Source workflows (header comments describe their rules) |
| [OFFLINE_FIRST.md](OFFLINE_FIRST.md), [API_CLIENT_ARCHITECTURE.md](API_CLIENT_ARCHITECTURE.md) | Other architecture documents |

| Term | Definition |
| --- | --- |
| `GITHUB_TOKEN` | A short-lived token GitHub gives each run. Its rights are set by `permissions`. |
| Fork pull request | A pull request whose head branch lives in another repository (a fork). |
| SHA pinning | Naming an action or commit by its full hash instead of a movable tag. |
| Ruleset | A GitHub repository rule that limits who can push or change branches and tags. |
| `workflow_dispatch` | A manual trigger that starts a workflow from the Actions page. |
