# KWA

- GitHub: <https://github.com/pyrlyn/kwa>
- A WebAssembly runtime written in Kotlin and compiled to native binaries with Kotlin/Native.

## How this folder works

Every task is a folder named by its id: `plan/T01/`, `plan/T05.1/`.

- `task.md` holds the front matter (`status`, `priority`, `complexity`, `readiness`, `agent`),
  then `# <id>. Title`, why the task exists, what done means, and the execution plan.
- `done.md` is the closing report: what was done, the pull request, how it was checked. A folder
  with `done.md` is a closed task; one without it is active.

## Task ids

The ids are the ones in the [implementation task list](../README.md#implementation-task-list)
of the README (`T01` … `T21`), so a task keeps one name in the README, in this folder, in branch
names and in commit messages. The README holds the full description, dependencies and estimate
of each task; `task.md` links to it instead of repeating it.

A task that is not in the README takes the next id after the highest one in use (`T22` is the
first free id). Ids are never reused.

A README task that is too large for one reviewable pull request is split into subtasks
(`T01.1`, `T01.2`), each with its own folder, branch and pull request. A subtask's pull request
is opened after the previous one is merged. The creator approved this for T01.
