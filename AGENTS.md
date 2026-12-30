# trade-imports-animals-backend

Spring Boot service that stores animals import notifications and publishes their outbox events. See `README.md` for set-up and running, and `docs/design-notes.md` for why the code is shaped as it is. Rationale goes in `docs/design-notes.md`, not in code comments.

## Checks

- `./mvnw verify` runs unit tests, integration tests (needs Docker) and the coverage gate.
- Checkstyle runs in the `validate` phase with `config/checkstyle/code-quality.xml`. Run it alone with `./mvnw checkstyle:check@code-quality`.

## Code quality

- A comment describes only the lines below it, and only when a name or extraction cannot. Never describe callers, other modules, a library, the UI or a test. No counts ("the one", "the only").
- Javadoc states only the contract of a public API. None on private helpers.
- No ticket keys, backlog or ruling ids, release names or session words in code, comments or test names.
- No history in code: no before/after narration, no `REMOVED_*`, no "renamed from".
- A name predicts what the code returns and changes. No positional boolean flags, no metaphors. One concept keeps one name; a rename covers its whole vocabulary.
- Set-up used by two tests goes in a shared helper, and promoting a helper deletes the local copies.
- Every branch that changes an outcome logs once with the ids support searches by. Log the throwable (Java) or `{ err }` (pino), never only its message, unless the failure is rethrown and logged in full where it is handled: then the line that rethrows it carries only `error.type` and `error.message` (`docs/best-practices/java/spring-boot.md` §15). The message is fixed text: each piece of context goes in the field [`docs/best-practices/logging.md`](https://github.com/DEFRA/trade-imports-workspace/blob/main/docs/best-practices/logging.md) maps for it, and a value no field holds goes in `tenant.message`. No personal or sensitive data, bodies included, in any field at any level, apart from the excerpt that guide's Rule 6 allows.
- A test name states what its assertions prove, and the test fails without the change it covers.

Canonical text: `.claude/rules/code-quality.md` in the trade-imports-workspace repo.
