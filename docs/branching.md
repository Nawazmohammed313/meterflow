# Branching strategy — meterflow

**The rule:** every change lands on a feature branch, then a real pull
request, then a merge to `main`. No direct commits to `main`, ever.
`main` is always green and deployable after each merge.

This document is the per-repo record of that sequence. The full plan —
file lists, PR descriptions, and the "how to create these for real"
checklist — lives in `../PR_PLAN.md` at the workspace root. Nothing
here is backdated: branches, PRs, and merges carry their real
December 2026 dates, in the order below.

## The sequence: branch → PR → merge → delete, six times

Each PR's base is `main` at the merge commit of the previous PR
(PR 1's base is the empty repo). Each branch contains only that PR's
files. Merge only after CI passes and the diff has actually been
read. Delete the branch after merge. The six merge commits **are**
the history — do not squash them into one commit and do not rewrite
history.

| # | Branch | PR title | What it delivers |
| --- | --- | --- | --- |
| 1 | `pr/01-core-domain` | Core domain: metering models, entitlements, and the runnable app | Compiling, runnable service: metering models, entitlements, Spring Boot app shell, CI + Docker Compose |
| 2 | `pr/02-kafka-idempotency` | Kafka ingestion, idempotency, and rate limiting | Kafka ingestion, exactly-once-ish consumption, Redis dedup, per-key rate limiting |
| 3 | `pr/03-aggregation` | Windowed aggregation, usage queries, and load evidence | Windowed aggregation, usage query API, load-test evidence |
| 4 | `pr/04-security` | Security posture: SECURITY.md and hardening | `SECURITY.md` + hardening and tests. **Verify the file list against the tree before opening** — the security-hardening pass was still running when the plan was written |
| 5 | `pr/05-edge-cases` | Edge cases, runbooks, and observability | Operational docs, load-test evidence, edge-case tests. **Verify the file list against the tree before opening** — the edge-case pass was still running when the plan was written |
| 6 | `pr/06-polish` | README / review polish | The demo surface and the documents a hiring manager reads first |

## Branch naming

- Planned work: `pr/NN-<slug>` where `NN` is the zero-padded PR
  number from the table above.
- Later work (after the six PRs): `feat/<area>-<short-name>`,
  e.g. `feat/ingestion-backpressure`, `feat/scalability-sharding`,
  `feat/ui-usage-charts`. Same rules: short-lived, one feature,
  PR, review, merge, delete.
- Never: `dev`, `develop`, `main-fix`, `wip/*`, or a branch that
  lives long enough to need regular merges from `main`.

## Merge criteria (every PR, no exceptions)

1. CI green on the PR: backend build + unit tests, integration tests,
   `spotless:check`, frontend lint / typecheck / test / build,
   dependency review.
2. The diff has actually been read by a reviewer — a merge is not a
   rubber stamp.
3. No unresolved review comments; no `TODO` / `FIXME` introduced.
4. Branch deleted after merge, so `main` is the only long-lived
   branch.

## Commit convention

Semantic and atomic — see [`CONTRIBUTING.md`](../CONTRIBUTING.md):
`feat:`, `fix:`, `test:`, `docs:`, `refactor:`, `chore:`, one logical
change per commit, message states what changed and why. No `wip` /
`asdf` commits in the final history.

## Creating the repo for real (summary)

Create the repo on GitHub (public, no README / `.gitignore` /
licence template — the local tree already contains all of those, and
the licence is the proprietary `LICENSE` from PR 1, never Apache/MIT).
Then, for each row of the table in order: `git checkout -b <branch>`,
copy in only that PR's files, commit, push, open the PR with its title
and a description written from the plan, wait for CI, review the diff,
merge, delete the branch. After all six merges, confirm the repo root
shows `README.md`, `LICENSE` (All Rights Reserved), `SECURITY.md`,
and a green CI badge, and that `docker compose up` still works from a
clean checkout.
