# CI/CD architecture

| | |
| --- | --- |
| **Describes** | Workflows of `main` in this repository and of `main` in the private release repository, checked against the workflow files. |
| **Related** | [AGENTS.md](../../AGENTS.md) holds the contributor rules. The `README.md` of the release repository is the operator runbook (setup, secrets, making a release, failures). |
| **Paths** | `S/` is `.github/workflows/` in this repository. `R/` is `.github/workflows/` in the release repository. |

**Contents:** [1 Overview](#1-overview) · [2 Architecture](#2-architecture) · [3 Security boundaries](#3-security-boundaries) · [4 Version management](#4-version-management) · [5 Design patterns](#5-design-patterns) · [6 Applicability, boundaries and gaps](#6-applicability-boundaries-and-gaps) · [7 End-to-end scenarios](#7-end-to-end-scenarios) · [8 Public exposure](#8-public-exposure) · [9 References and glossary](#9-references-and-glossary)

## 1. Overview

Two GitHub repositories share the work. **`tetherless-labs/cithara`** (the source repository, to become public) holds the app code, the tests and the CI. **`tetherless-labs/cithara-release`** (the release repository, private) holds the release workflow, the signing secrets and the draft releases. It holds no app source.

CI in the source repository proves that the code builds and passes tests, with no secret. A maintainer starts the release workflow by hand in the release repository. It fetches a tagged commit of the source, builds it, signs the files and creates a **draft release** that the maintainer publishes by hand.

## 2. Architecture

| Workflow | Repository | Trigger | Secrets | `GITHUB_TOKEN` | Uploads |
| --- | --- | --- | --- | --- | --- |
| `S/ci.yml`: `check` (`./gradlew check`) and `build-release` (unsigned Full, Libre and Play release builds) | Source | Pull request from a branch of this repository (fork pull requests: jobs skipped), push to `main` or `development` | None | `contents: read` | `check` only on failure: `app/build/reports/`. `build-release`: nothing. |
| `S/server-integration.yml` (Docker-backed server suites) | Source | Weekly schedule, manual | None; test accounts are generated and masked | `contents: read` | `tools/api-compat/results/` |
| `S/offline-suite.yml` (offline emulator suite) | Source | Weekly schedule, manual | None; test accounts are generated and masked | `contents: read` | `tools/api-compat/results/` |
| `R/release.yml`, job `prepare` | Release | Manual (`workflow_dispatch`), input `tag` | `SOURCE_DEPLOY_KEY` (optional) | None (`permissions: {}`) | Artifact `release-notes`, 1 day |
| `R/release.yml`, job `build` | Release | After `prepare` | `SOURCE_DEPLOY_KEY` (optional), only in the fetch step | None (`permissions: {}`); the Actions runtime token (artifact upload) is still present | Artifact `unsigned-release`, 1 day |
| `R/release.yml`, job `sign` | Release | After `build` | Keystore, passwords, alias | `contents: write` | Release-repository tag and draft release |

```mermaid
flowchart LR
    subgraph Src["Source repository (public once published)"]
        Code["App code and tags v*"]
        CI["ci.yml, server-integration.yml, offline-suite.yml"]
    end
    subgraph Rel["Release repository (private)"]
        Prep["prepare"]
        Build["build"]
        Sign["sign"]
        Sec[("Signing secrets, SOURCE_DEPLOY_KEY")]
        Drafts[["Tags and draft releases"]]
    end
    Maint(["Maintainer"])
    Users(["End users"])

    Code --> CI
    Maint -- "pushes tag" --> Code
    Maint -- "runs workflow with tag" --> Prep
    Prep -- "git, read-only" --> Code
    Prep --> Build
    Build -- "git, read-only" --> Code
    Build -- "unsigned files (artifact)" --> Sign
    Prep -- "release notes (artifact)" --> Sign
    Sec -.-> Sign
    Sign --> Drafts
    Maint -- "reviews, publishes by hand" --> Drafts
    Drafts -. "not downloadable: private repository" .-x Users
```

## 3. Security boundaries

```mermaid
flowchart TB
    subgraph Z1["Zone 1: public source repository and its workflows. No secrets, read token."]
        PR["ci.yml, test suites (fork pull requests run no job)"]
    end
    subgraph Z2["Zone 2: release prepare. No source code is run."]
        P["Validate tag, read files with git show"]
    end
    subgraph Z3["Zone 3: release build. Runs source code. No secret, no GITHUB_TOKEN permission; Actions runtime token (artifact upload). Gradle cache disabled."]
        B["Gradle, build scripts, plugins"]
    end
    subgraph Z4["Zone 4: release sign. Secrets and write token. Never runs source code."]
        S["Check artifact, sign, verify, tag, draft"]
    end
    Z1 -. "no path to" .-> Z4
    Z2 --> Z3
    Z3 -- "files only, allow-listed" --> Z4
    Z2 -- "notes and values, re-validated" --> Z4
```

| Zone | Runs source code | Credentials | Rule |
| --- | --- | --- | --- |
| Source workflows | Yes (the CI) | Read-only token; no repository secret | Only the owner's pushes and same-repository pull requests run here; jobs skip fork pull requests, and outside contributors need approval before a run starts. No installable package is uploaded: `build-release` uploads nothing, `check` uploads only `app/build/reports/` on failure, the suites upload only `tools/api-compat/results/` (never `.secrets/` or `.data/`). The workflows cannot reach the release repository. |
| `prepare` | No: `git`, `sed` and `awk` on files read with `git show` | Optional deploy key | The key and the pinned host keys are written to a temporary file and removed when the step ends, however it ends. |
| `build` | Yes | Optional deploy key, in the fetch step only | The key file is removed before Gradle runs. `permissions: {}`, but like every job it holds the Actions runtime token (artifact upload), so the Gradle cache is disabled (a restored entry could only come from a compromised build). The only output is the artifact. |
| `sign` | No: no checkout, no `run` step reads source files | Four signing secrets, write token | Accepts the artifact only if it holds exactly the six expected plain files (no links, no extras). The keystore is deleted with `if: always()`. |

Source credential: **`SOURCE_DEPLOY_KEY`** is a read-only SSH key for the source repository only, with the GitHub host keys pinned and `StrictHostKeyChecking=yes`. When the secret is empty, the source is read anonymously over HTTPS, which works once the source is public.

Action pinning: the release workflow pins every action to a full commit SHA. Public CI pins third-party actions (`gradle/actions/setup-gradle`, `test-summary/action`) to a SHA and GitHub-owned actions (`actions/checkout`, `actions/setup-java`, `actions/upload-artifact`) to a major tag ([§6](#6-applicability-boundaries-and-gaps)).

## 4. Version management

```mermaid
flowchart LR
    G["versionName in app/build.gradle"] --> C["CHANGELOG section ## [version]"]
    C --> T["Source tag v{version} on main, pushed by the maintainer"]
    T --> D["Dispatch in release repository with the tag"]
    D --> A["Annotated tag v{version} on the automation commit"]
    A --> R["Draft release"]
```

| Item | Rule |
| --- | --- |
| `versionName` | Read from `app/build.gradle` at the tagged commit. The tag must equal `v<versionName>`. |
| Source tag | `v<version>` on a commit reachable from source `main`. Format `^v[0-9]+(\.[0-9]+){1,3}(-[0-9A-Za-z.]+)?$`. |
| `-dev` tags and versions | Never released, in the tag or in `versionName`. |
| Release-repository tag | Annotated, on the automation commit (`GITHUB_SHA`). Its message has `source-repository`, `source-tag`, `source-commit`, `automation-commit` and `workflow-run`. An existing tag is reused only when source and automation commits match. |
| Release notes | The `CHANGELOG.md` section of the version, a traceability block, and the commits since the previous release (up to 200). |
| Previous release | The highest final release tag (no suffix) below the current one among the tags that are ancestors of the commit. `-dev` and pre-release tags are skipped. |
| Files | `cithara-full-<v>.apk`, `cithara-libre-<v>.apk`, `cithara-play-<v>.aab`, three `mapping-<flavour>-<v>.txt.gz`, and `SHA256SUMS`. |

## 5. Design patterns

| Pattern | Purpose | Application | Participants | Rationale | References |
| --- | --- | --- | --- | --- | --- |
| Privilege separation (separation of duties) | Code that builds must not hold the means to sign | Three jobs; only `sign` has secrets and a write token | `prepare`, `build`, `sign` | A compromised build change cannot read the keystore or tamper with signing tools | `R/release.yml` |
| Least privilege | Limit what a stolen token or key can do | `permissions: {}` at workflow level and in `prepare` and `build`; `contents: write` only in `sign`; deploy key is read-only | All jobs, `SOURCE_DEPLOY_KEY` | Smallest possible grant per job | `R/release.yml`, `S/ci.yml` |
| Immutable commit pinning | A moving tag must not change what is built | `prepare` resolves the tag to a SHA once (peeled for annotated tags) and re-checks it after the fetch. `build` and `sign` use that SHA | `prepare` outputs | Closes the gap between validation and build | `R/release.yml` |
| Artifact hand-off with allow-list | Pass build output across a trust boundary | `build` accepts exactly one universal APK per flavour and one AAB; `sign` accepts exactly the six expected names, plain files only, valid gzip | `build`, `sign` | The signer treats the build output as untrusted | `R/release.yml` |
| Fail-closed validation | Stop before building when a rule is not met | Tag format, `-dev`, version mismatch, `main` ancestry and ref checks stop `prepare`; values are re-checked in `sign` | `prepare`, `sign` | Nothing is built or signed on doubt | `R/release.yml` |
| Pinned dependencies | A retagged action must not run with secrets | Release actions by full SHA; Gradle cache disabled in the release build | Release workflow | Supply-chain control | `R/release.yml` |
| Manual approval gate | A person checks the files before users can get them | `workflow_dispatch` only, `main` only, a draft release, manual publication; optional certificate fingerprint check (`RELEASE_CERT_SHA256`) | Maintainer | GitHub Free offers no required reviewers on private repositories | `R/release.yml` |
| Idempotent re-run guard | Avoid overwriting a release | An existing release for the tag stops the run; an existing tag with other commits stops the run | `sign` | Traceability of each release | `R/release.yml` |

## 6. Applicability, boundaries and gaps

| Choice | Component | Status | Rationale / implication |
| --- | --- | --- | --- |
| Secret isolation from source code | `R/release.yml` | Applicable | `build` runs source and has no secret. |
| | Source CI and suites | Not applicable | They hold no repository secret. |
| | Source repository | Applicable | It has no release workflow: a release tag pushed to it starts nothing, and it holds no secret (none at repository, environment or organization level). `release.yml` still exists in historical commits: a tag pushed on such a commit would run that old file (GitHub dropped its disabled state when the file was removed), which stops at its keystore step because no signing secret is available. After publication, a tag ruleset limits who can create `v*` tags. |
| SHA pinning of actions | `R/release.yml` | Applicable | All actions pinned. |
| | Public CI, third-party actions | Applicable | Pinned by SHA. |
| | Public CI, GitHub-owned actions (major tags) | Partially applicable | No secret is available there and the token is read-only. The major tag is accepted for easy updates. |
| `main`-only trust gate | Source commit | Applicable | The commit must be an ancestor of source `main`. This is the "reviewed commit" rule. |
| | Release workflow ref | Applicable | Runs only from `main` of the release repository. A guard, not a boundary against someone who can write there. |
| Required review, environments, branch protection, tag rulesets | Both repositories | Implementation gap | Not available for private repositories on GitHub Free. The rule is enforced as "commit on `main`" + manual dispatch + manual publication. |
| Organization-level secrets | Source repository | Applicable | GitHub lists no organization secret available to the source repository. Signing material must never be made available to it. |
| Gradle cache | Release `build` | Intentional exclusion | Disabled: cache poisoning risk. Slower builds accepted. |
| | Public CI | Applicable | Read-only for pull requests (fork pull requests run no job). |
| Writers' access to repository secrets | Release repository | Implementation gap | Anyone with write access could run a modified workflow on another branch and read the repository secrets. Tied to GitHub Free (no environments). Recommendation: a `release` environment with required reviewers, limited to `main`, when the plan allows it. |
| Artifact uploads | `build-release` | Applicable (none) | Builds unsigned and uploads nothing. |
| | `check`, suites | Partially applicable | Reports or results only, never packages or credentials. |
| | Release `build` and `prepare` | Intentional exclusion | Artifacts are needed to cross the job boundary: 1-day retention, in a private repository. |
| Distribution to end users | Published releases | Intentional exclusion | Releases stay in the private release repository: Full and Libre are not offered for download and are built from source by anyone who wants them; the Play edition is distributed through Google Play. |
| Certificate pinning | `sign` | Partially applicable | Checked only when the variable `RELEASE_CERT_SHA256` is set. A warning otherwise. |

## 7. End-to-end scenarios

### 7.1 Official release

Objective: publish version `v<version>`. Patterns: pinning, privilege separation, allow-list, approval gate.

```mermaid
sequenceDiagram
    actor M as Maintainer
    participant S as Source repository
    participant P as prepare
    participant B as build
    participant G as sign
    participant D as Draft release
    M->>S: Merge to main, push tag v-version
    M->>P: Run Release with the tag
    P->>S: ls-remote, fetch (read-only)
    P->>P: Checks pass, resolve SHA, write notes
    P->>B: tag, SHA, version, notes artifact
    B->>S: Fetch the SHA, remove the key
    B->>B: Gradle release build, collect outputs
    B->>G: Artifact unsigned-release
    G->>G: Check the artifact, sign, verify, checksums
    G->>D: Annotated tag and draft with 7 files
    M->>D: Review files, notes, traceability
    M->>D: Publish by hand
```

Outcome: a draft with seven files and notes that name the source commit. Failure: any failing step stops the later jobs. An existing release for the tag stops `sign`. The keystore and key files are removed in every case.

### 7.2 Refused release

Objective: a tag that must not be released. Patterns: fail-closed validation.

```mermaid
sequenceDiagram
    actor M as Maintainer
    participant P as prepare
    participant S as Source repository
    participant B as build
    participant G as sign
    M->>P: Run Release with a tag
    P->>S: Resolve tag, fetch main
    alt dev tag, bad format, missing tag
        P-->>M: Error, stop
    else tag differs from versionName
        P-->>M: Error, stop
    else commit not on main
        P-->>M: Error, stop
    end
    Note over B,G: Skipped: nothing is built or signed
```

### 7.3 External pull request

Objective: propose a change from a fork. Patterns: least privilege, fail-closed trigger.

```mermaid
sequenceDiagram
    actor X as External contributor
    participant S as Source repository
    participant C as ci.yml
    participant R as Release repository
    X->>S: Open pull request from a fork
    S->>C: Run requested
    Note over S,C: Waits for the owner's approval (outside contributor)
    C->>C: Jobs skipped: the head repository is a fork
    C-->>S: No job ran
    Note over C,R: No credential and no trigger reach the release repository
```

Outcome: no code of the fork runs in this repository, even after approval. The owner reviews the change and runs it from a branch of this repository if wanted. Issues stay open to everyone.

## 8. Public exposure

What becomes public with the source repository:

| Asset | Public after publication | Note |
| --- | --- | --- |
| Git history | Yes | A dedicated secret scan is a pre-publication step. |
| Tags | Only pushed tags | Pushing `v*` starts no workflow in the source repository. |
| Releases and assets | None in the source repository | They live in the release repository. |
| Secrets | Names only | None is set in the source repository. |
| Runs, logs, artifacts | Yes, until they expire | Test credentials are masked. |
| Workflow files | Yes | They show secret names, not values. |

## 9. References and glossary

| Reference | Content |
| --- | --- |
| `S/ci.yml`, `S/server-integration.yml`, `S/offline-suite.yml` | Source workflows |
| `R/release.yml` in the release repository | Release workflow (header comments describe its rules) |
| `README.md` in the release repository | Operator runbook: setup, secrets, making a release, failures |
| [OFFLINE_FIRST.md](OFFLINE_FIRST.md), [API_CLIENT_ARCHITECTURE.md](API_CLIENT_ARCHITECTURE.md) | Other architecture documents |

| Term | Definition |
| --- | --- |
| Deploy key | An SSH key attached to one repository. Read-only here: the release workflow uses it to fetch the private source. |
| `workflow_dispatch` | A manual trigger that starts a workflow from the Actions page with typed inputs. |
| `GITHUB_TOKEN` | A short-lived token GitHub gives each run. Its rights are set by `permissions`. |
| Draft release | A GitHub release visible only to people with write access until it is published. |
| R8 mapping file | The map from shortened names to original names, to read crash traces. |
| AAB — Android App Bundle | The upload format for Google Play. It is not installable on a phone. |
| `zipalign`, `apksigner`, `jarsigner` | Android build tools: `zipalign` aligns an APK, `apksigner` signs an APK, `jarsigner` signs the AAB. |
| SHA pinning | Naming an action or commit by its full hash instead of a movable tag. |
| Annotated tag | A Git tag object with its own message, here used to record the source and automation commits. |
