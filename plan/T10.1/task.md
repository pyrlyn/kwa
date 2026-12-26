---
status: in progress
priority: P1
complexity: 1
readiness: 100%
agent: Codex
---

# T10.1. Decode and validate declared exception tags

First frontend slice of [issue #13](https://github.com/pyrlyn/kwa/issues/13) and
[T10](../../README.md#t10--exceptions). Do not add instruction execution, exception values,
tag imports/exports or legacy exception handling in this slice.

1. Reproduce rejection of a local tag declaration in the canonical binary section position.
2. Decode its reserved zero attribute and unresolved function type index; validate the referenced
   function signature separately. Keep existing binary and validation behavior for other sections.
3. Cover correct section order, duplicate sections, reserved attributes, truncated or invalid type
   indices and the rule that a tag signature has no results. Check the cases against the pinned
   external validator where it accepts the complete module.
