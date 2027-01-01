---
status: in review
priority: P1
complexity: 2
readiness: 100%
agent: Claude Code
---

# T16.2. A table cap, and limits with native code

The rest of [T16](../../README.md#implementation-task-list), [issue
#42](https://github.com/pyrlyn/kwa/issues/42): a store can cap its tables, and a limit that is set
also holds for code compiled ahead of time.

1. Tests first: a guest that grows a table without end, two instances that share the cap, a refused
   growth, a table that starts too large.
2. Count table elements per store; cap them in `instantiate` and `table.grow`.
3. `kwa run --max-table-elements`.
4. Document why a store with gas or interruption refuses native code.
