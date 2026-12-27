# Agent notes

Start with [`README.md`](README.md). It is the source of truth for the architecture, the phased
roadmap, the implementation task list and the open questions. When an instruction elsewhere
disagrees with it, the README wins; when the README itself looks wrong, ask the creator.

If an `AGENTS.md` or `CLAUDE.md` exists higher in the tree, follow it too. On conflict, ask the
creator.

## Environment

Install [mise](https://mise.jdx.dev/), then in the repository root run `mise install`. That
installs the JDK, Python, `wasm-tools` and wasmtime at the versions in `mise.toml`.
`mise run` lists the tasks (`build-macos` / `build-linux`, `check`, `smoke`, `spec`,
`spec-aot`, `wasi`, `wasi-guests`). clang stays the platform compiler; do not replace it
with a mise shim (see `docs/aot.md`).

## Tasks

- Task ids are the ones in the README's implementation task list (`T01` … `T21`). A task that is
  not in the README takes the next free id.
- [`roadmap.md`](roadmap.md) lists approved tasks that nobody has started. A task moves from
  there into `plan/<id>/task.md` when an agent claims it; `plan/<id>/done.md` closes it. See
  [`plan/README.md`](plan/README.md).
- [`ideas.md`](ideas.md) holds ideas the creator has not approved. Nothing moves out of it
  without the creator.
- Before claiming a task, check that no other agent holds it, and write a short execution plan
  into its `task.md`.

## Workflow

- One task, one branch, one pull request into `main`. No stacked pull requests.
- Write the test (or a minimal failing example) first, then the implementation. Every task has
  tests.
- Before opening a pull request, build and run every test locally: `mise run build-macos`
  (or `build-linux`), `mise run smoke -- <kwa>` and `mise run spec -- <kwa>` (see
  [`docs/usage.md`](docs/usage.md#tests)). Put the commands and their output in the pull
  request description.
- Commit and push often.
- Do not merge. The creator merges, by squash, on an explicit command. Never push to `main`
  directly, never use `--admin`, never force-push.
- If the same error survives ten attempts, stop and describe what was tried.
- After each pull request, report to the creator in Russian: what was done, the link, what is
  next, and any blockers.

## Standards

- Code is Kotlin. Follow the style of the neighbouring files.
- No magic numbers: named `const` or `enum` values only. The exceptions are `0`, `1`, `-1` and
  one-off assertions in tests.
- A new dependency or library needs the creator's explicit approval. Ask before adding it.
- Documentation, comments, commit messages and pull request text are in English.
- Every pull request updates the docs: how the change works, how to turn it on or off, how to
  test it, and its limits.
- A bug found along the way is fixed at once and covered by a test.
- Do not rewrite working code without tests that pin its current behaviour.
- Upstream spec, WASI and Kotlin tests are never modified to make them pass. Known gaps go in a
  skip list.
- An architectural decision is recorded in `docs/decisions/NNNN-<topic>.md` (context, options,
  decision, consequences) in the same pull request.

## Documentation

Docs and specs are kept in Obsidian format. The repository root is the vault (`.obsidian/`);
notes live in `docs/` and start from `docs/Home.md`.

- Every note starts with YAML frontmatter: `title` and `tags` (the repository name plus the note
  type: `moc`, `overview`, `architecture`, `module`, `guide`, `reference`, `spec`, `research` or
  `adr`).
- Link notes with wiki-links (`[[Note]]`, `[[Note#Heading]]`, `[[Note|text]]`) and embed with
  `![[file]]`. Use Markdown links only for URLs and for source files and folders.
- Every new note is linked from `docs/Home.md` or from a note it links to. No orphan notes and no
  broken wiki-links.
- `README.md`, `AGENTS.md`, `CONTRIBUTING.md`, the changelog and the plan files stay plain GitHub
  Markdown.
- A change that alters behavior a note describes updates that note in the same pull request.

## Boundaries

- Install nothing on the creator's machine and delete nothing without explicit permission.
- Do not touch other repositories without a task of their own.

## CI workflows

`.github/workflows/*.yml` are generated from the CUE package in `ci/cue`, which takes the shared
rules from [pyrlyn/ci](https://github.com/pyrlyn/ci). Edit the CUE, never the YAML:

```bash
bash ci/cue/gen.sh         # write the workflows
bash ci/cue/gen.sh check   # fail when they differ
bash ci/cue/gen.sh update  # take the newest pyrlyn/ci, then write them
```
