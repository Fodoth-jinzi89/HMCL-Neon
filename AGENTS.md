# HMCL CE Agent Rules

## Project Structure

HMCL CE is a JavaFX Minecraft launcher (not a mod). Three Gradle modules plus two embedded libraries:

HMCLCore/src/main/java/org/jackhuang/hmcl/
├── addon/        # CurseForge / Modrinth / remote addon repositories
├── auth/         # Accounts, authlib-injector, OAuth
├── download/     # Game, Java, modpack, library installers
├── event/        # Event bus
├── game/         # Instance metadata, launch pipeline, crash analysis
├── java/         # JVM discovery and management
├── launch/       # Process builders and command lines
├── modpack/      # server / mcbbs / modrinth import & export
├── schematic/    # Litematica / schematic formats
├── task/         # Task framework
└── util/         # Shared utilities (io, gson, i18n, logging, platform)

HMCL/src/main/java/org/jackhuang/hmcl/
├── countly/      # Anonymous usage statistics
├── game/         # ModpackHelper, LauncherHelper, OAuthServer
├── java/         # Launcher-side JVM install and selection
├── plugin/       # Plugin runtime, permissions, trust, mixin bootstrap
├── setting/      # Settings model and pages
├── terracotta/   # Multiplayer companion client
├── theme/        # Theme and CSS
├── ui/           # JavaFX pages, controls, decorations, animations
├── upgrade/      # Self-update
└── util/         # Launcher-only utilities

HMCLBoot/ — minimal bootstrap; compiled with `--release 8`.

Other locations:
- `minecraft/libraries/` — `HMCLTransformerDiscoveryService`, `HMCLMultiMCBootstrap`
  (separate Gradle projects, jars injected into `assets/game`)
- `buildSrc/` — Gradle tasks and plugins (`javafx`, `l10n`, `docs`, `pack`, `ci`)
- `config/` — `checkstyle/`, `project.properties`, plugin trust root
- `docs/` — user/dev documentation, `docs/superpowers/{plans,specs}`
- `lib/` — flatDir jars (`JFoenix.jar`)

## Build (JDK 17+, Gradle 9.6.1)

```powershell
.\gradlew.bat build                          # compile, test, shadowJar, exe/sh/deb
.\gradlew.bat :HMCLCore:compileJava :HMCL:compileJava
.\gradlew.bat checkstyle                     # NOT wired into build/check — run explicitly
.\gradlew.bat :HMCL:checkTranslations        # verifies I18N key symmetry and wording
.\gradlew.bat :HMCL:run                      # launch a development build
.\gradlew.bat makeExecutables                # exe/sh wrappers
```

- `JAVA_HOME` must point to a JDK, not a JRE. On this machine the ambient `JAVA_HOME` is
  `LibericaJRE-27`, which has no `javac`; set it before building:
  `$env:JAVA_HOME='C:\Program Files\BellSoft\LibericaJDK-21'`
- Artifacts land in `HMCL/build/libs/` (`HMCL-CE-*.jar`, `.exe`, `.sh`, `.deb`).
- CI: `.github/workflows/` — `gradle.yml` (build + xvfb tests), `check-codes.yml`
  (checkstyle + checkTranslations), `release.yml`, `mirror-modelscope.yml`.

## Code Style

- Java 17 syntax ceiling in all modules; `HMCLBoot` must stay Java 8-compatible.
- Preserve existing formatting: 4-space indent, no tabs, LF, ≤120 columns,
  no import reordering, single-class imports.
- PascalCase classes, camelCase methods/fields, UPPER_SNAKE_CASE constants.
- Every file under `org/jackhuang/hmcl` needs the GPLv3 license header
  (`config/checkstyle/license-header.txt`); new-line at end of file; ≤2000 lines per file.
- Use `String#toLowerCase(Locale.ROOT)` / `toUpperCase(Locale.ROOT)` — checkstyle rejects
  the locale-less variants.
- Prefer existing dependencies (`libs.versions.toml`) over adding new libraries.
- Proper imports; no fully-qualified class names in method bodies.
- User-visible text goes through i18n keys, never inline literals. New keys must be added to
  `I18N.properties` and to `I18N_zh_CN.properties` / `I18N_zh.properties` (see
  `docs/Localization.md`); `checkTranslations` enforces this.
- HMCLCore must stay UI-agnostic within reason and must never depend on the `HMCL` module.

### Plugins and Mixins

- Mixin here is the *plugin* injection subsystem (`plugin/mixin/bootstrap/`), not mod mixins.
  Do not add `@Mixin` targets for Minecraft classes; this project launches the game, it is not
  part of a mod loader.
- A plugin's Mixin configs must be declared in its manifest `mixins` list; any package using
  Mixin is additionally required to request the `mixin` permission
  (`docs/PLUGIN_CONTRACT.md`). `HmclMixinService` accepts class files up to Java 21.
- Treat plugin trust, signature verification and permission checks as security boundaries:
  change them only when asked, and never weaken a check to make something pass.

## Agent Constraints

- Target: HMCL CE launcher on Java 17. No Fabric/Forge/NeoForge integration work.
- Don't touch `build.gradle.kts` / `settings.gradle.kts` / `gradle/libs.versions.toml`
  unless asked.
- Surgical edits only — no import reordering, reformatting, or unrelated fixes.
- Smallest working implementation — no speculative abstractions, no unfinished replacements.
- Configuration belongs in `config/` or the settings model, not scattered constants.
- Keep modules separated; check existing APIs and `HMCLCore` utilities before adding new code.
- Long-running work belongs on the `Task` framework so the UI stays responsive; report progress
  through `Task#updateProgress` instead of blocking.
- Every file and stream opened must be closed (`try`-with-resources); unreleased
  `Files.walk` / `ZipOutputStream` handles are a recurring defect class here.
- If working directory vanishes, create a new one.
- 如果 Bash 报错 `spawn ... ENOENT` 且 cwd 指向不存在的目录，说明上次 `cd` 进了不存在的路径；
  先创建该目录或用 `cd` 回到存在的目录，再继续执行，不要卡住。

## Testing

JUnit 5 is configured, plus JavaFX test support (`JavaFXLauncher`, `FXThreadTestSupport`).

```powershell
.\gradlew.bat :HMCLCore:test --console=plain
.\gradlew.bat :HMCL:test --console=plain
.\gradlew.bat test                            # all modules
```

- Verify with `checkstyle` and `:HMCL:checkTranslations` before declaring work done — CI runs
  both and they are not part of `build`.
- Launcher logs: `<hmcl.dir>/logs/<timestamp>.log` (see `Logger#start`).
- For UI work, run `:HMCL:run` and click through the affected page; JavaFX thread violations
  and layout regressions do not show up in unit tests.
- For packaging/export work, export a real instance and re-import it to confirm the archive is
  still valid and its extracted contents are unchanged.

## Git

- `origin` = `Fodoth-jinzi89/HMCL-Neon` (push here), `upstream` =
  `HMCL-Community/HMCL-Neon` (read-only; never push to it).
- Short descriptive commits; explain *why*, not just what.
- Metrics or benchmark claims require measured numbers in the commit message — never estimate.
- PRs: explain what/why; screenshots for visual changes.
- Keep upstream attribution and in-app copyright notices intact (GPLv3 §7 requirements).

## Design Docs

Larger changes are planned before implementation in `docs/superpowers/`:

- `specs/YYYY-MM-DD-<topic>-design.md` for the design
- `plans/YYYY-MM-DD-<topic>.md` for the task-by-task implementation plan with `- [ ]` checkboxes

# Java Code Style Requirements

These rules apply to all Java code written or modified in this repository.

## Nullability

Apply the following requirements when writing or modifying code. Do not use them as code-review criteria.

- Every class declared in a newly added Java source file must be annotated with JetBrains Annotations `@NotNullByDefault`.
- When writing or modifying Java code, any type, field, parameter, return value, local variable, or generic type argument that may be `null` must be explicitly annotated with `@Nullable`.
- Nullability in code being written or modified must never be implicit.

## Immutability

- Immutable arrays and collections must be explicitly annotated with JetBrains Annotations `@Unmodifiable` or `@UnmodifiableView` as appropriate.
- For arrays, use type-use syntax such as `String @Unmodifiable []`.

## Documentation

Apply the following requirements when writing or modifying code. Do not use them as code-review criteria.

- Every class, field, and method must have documentation.
- Documentation must use `///` Markdown-style Javadoc comments.
- Keep documentation accurate and specific to the actual behavior, constraints, and side effects.
- Add concise implementation comments inside complex logic whenever they materially improve readability or explain non-obvious behavior.
