@AGENTS.md

## Claude-specific notes

- Follow the session start and end rituals in AGENTS.md every time, even for small tasks.
- **Execution tracker:** GitHub issue #94 (operations → billing). Open it and its latest tracker comment at the
  start of every session; pick the first eligible unchecked item; update the tracker comment at hand-off with
  branch, PR, commit, CI link, checks run or skipped, pending decisions and the next step.
- Work on a branch named `<type>/<issue>-<short-name>`; never commit to `main`.
- In the cloud workspace, Maven Central may be unreachable: Java builds are verified in GitHub Actions.
  Read the CI result before reporting anything as passing, and link it in the pull request.
- When unsure whether something is in scope, ask the founder in plain, simple English.
