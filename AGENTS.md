# Repository Guidelines

## Project Structure

Lingxi is a single-module Android TV voice assistant. Java sources live in `app/src/main/java/app/lingxi/assistant/`. Start with `assistant/` for task routing and tool execution, `wake/` for voice events, `screen/` for UI control, and `llm/` or `mcp/` for remote clients.

Under `app/src/main/`, `aidl/` contains vendor interfaces, `res/` holds Android resources, and `assets/prompts/` contains bundled Markdown prompts. Device services live in `device/`; deployment and rollback scripts live in `scripts/`.

## Build, Test, and Run

Use JDK 17, Android SDK Platform 35, and Build-Tools 35.0.0. Set `ANDROID_HOME` or define `sdk.dir` in `local.properties`. Run the Gradle wrapper from the repository root:

- `./gradlew testDebugUnitTest` runs local JVM tests.
- `./gradlew lintRelease` runs Android Lint on the release variant.
- `./gradlew assembleRelease` builds `app/build/outputs/apk/release/app-release.apk` with the local debug signing key.
- `./gradlew installDebug` installs the debug app on a connected device. Launch it with `adb shell am start -n app.lingxi.assistant/.MainActivity`.

CI runs the first three tasks on pushes and pull requests.

## Coding Style and Naming

Keep Java sources compatible with Java 8. Use four-space indentation, same-line opening braces, `UpperCamelCase` classes, `lowerCamelCase` methods and fields, and `UPPER_SNAKE_CASE` constants. No formatter is configured.

When editing `system_prompt.md`, preserve `{{SHARJECK_CAPABILITIES}}`, `{{INSTALLED_APPS}}`, and `{{MEMORY}}` exactly once each. Rebuild the APK after prompt changes.

## Testing Guidelines

Mirror production packages under `app/src/test/java/`. Use JUnit 4, name classes `*Test.java`, and describe behavior in method names such as `enforcesFiveScreenActions`. No coverage threshold is configured.

For wake or routing changes, verify on compatible hardware that a second wake cancels the first task and late responses cause no actions. See `README.md` for additional device checks.

## Commit and Pull Request Guidelines

The only commit, `Initial open source release`, establishes no required format. Prefer short, imperative subjects. In PRs, describe the behavior change, link relevant issues, report Gradle and device checks, and include screenshots for UI changes.

## Configuration and Deployment

Enter API keys in the app; never commit credentials. Use `deploy.sh` and `rollback.sh` only on the rooted SK_L1002 Android 9 target after confirming `TVBOX_ADB`. Voice wake requires compatible vendor firmware.
