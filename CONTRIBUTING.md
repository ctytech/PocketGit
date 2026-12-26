# Contributing to PocketGit

PocketGit is a small, dependency-light project. Good contributions make the
phone server more dependable or the web workspace clearer — not just bigger.

Start by reading [Development](docs/development.md) for the workspace layout and
the build loop, or [Architecture](docs/architecture.md) for the design.

## Before you change code

- Search the documentation and the [Design decisions](docs/decisions.md) for
  the choice you are about to touch.
- **Removing a user-visible feature needs the maintainer's explicit agreement
  first.** Record the outcome with the decisions, so it is not proposed again.
- Database changes ship with a Room migration from the previous schema. A
  destructive fallback is wired in only for a database with no migration path;
  never rely on it, it discards every table.
- API changes belong in [docs/api.md](docs/api.md) in the same change.
- UI changes should keep the design contract: glass tokens in the web SPA,
  the Swiss tokens and typography in the phone console.

## Development loop

```sh
cd web && npm install && npm run build && cd ..
./gradlew :app:assembleDebug
./gradlew :app:testDebugUnitTest
```

Run the documentation link checker after changing any Markdown:

```sh
python3 scripts/check_docs.py
```

Run the integration suite against a booted emulator when you change the API,
git transport, permissions or backup flow:

```sh
POCKETGIT_BASE=http://127.0.0.1:28081 python3 scripts/e2e_api.py
```

See [Testing](docs/testing.md) for the 105-check suite, the emulator workflow
and the meaning of the one skipped test.

## Style

- **Kotlin:** four-space indentation, small suspend helpers, errors through
  `ApiException` / `ErrorDto`, no blocking I/O on the main dispatcher.
- **Ktor:** match git/LFS routes exactly; storage paths are app-private.
- **Vue/TypeScript:** strict `vue-tsc`; API shapes live in `web/src/api.ts`;
  components and helpers are under `web/src/components` and `web/src`.
- **UI:** use existing design primitives and CSS tokens. Avoid emoji as icons.
  Keep keyboard focus visible and respect `prefers-reduced-motion`.
- **Docs:** short, task-first, English. Describe the software as it is after
  your change, never how it used to be: there is no change log in the
  repository, history lives in git. Link the next useful page rather than
  duplicating a paragraph. Keep code fences copy-ready.

## Commits and pull requests

Write small, focused commits with an imperative summary and explain **why** in
the body. Include the commands you ran (and their result) in the description.
If a change adds a setting or API path, update the route table and the
corresponding guide. The history is linear: rebase your branch onto `main` so
it can be fast-forwarded.

## Licensing

By contributing you agree that your contributions are licensed under the
repository's MIT license. Only submit code and assets (icons, fonts, CSS,
text) that you have the right to license this way, and say where they come
from.

- After adding, removing or upgrading a dependency, or editing the icons in
  `web/src/components/AppIcon.vue`, run `python3 scripts/generate_notices.py`
  and commit the regenerated `THIRD_PARTY_NOTICES.md`. It ships in the APK,
  and the build fails when it is missing.
- The generator stops on a license it does not know and on a curated NOTICE
  that no longer matches the resolved version (`scripts/notices/`). Map the
  license deliberately, and record the choice when a package offers several.
- Do not commit third-party source or binaries. If a small copy is
  unavoidable, keep the upstream license header and add it to the notices.

## Security

Do not open a public issue with a suspected vulnerability. Follow
[SECURITY.md](SECURITY.md). The trust model and its limits are described in
[docs/security.md](docs/security.md): PocketGit is intended for a trusted LAN
or a private VPN, not direct internet exposure.
