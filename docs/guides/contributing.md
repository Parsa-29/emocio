# Build and test

Use the [installation prerequisites](installation.md) and a dedicated ARM64 emulator. Run checks from the Emocio checkout.

## Host verification

```sh
./gradlew :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
python3 -I -B lab/test_verify.py -v
python3 -I -B -m unittest discover -s tools/emocio-mcp
python3 -I -B -m unittest discover -s tools/harness
python3 -I -B -m unittest discover -s tools/migration
```

Use `--offline` for Gradle only after caching the build inputs. The host MCP suite uses temporary projects and local subprocesses. Passing it does not establish a live provider session.

## Device checks

Follow the [project test instructions](https://github.com/Parsa-29/emocio/blob/main/AGENTS.md) for isolated device checks. Keep emulator observations separate from physical results. Record the build revision, mode, and expected and actual behavior.

## Release status

Use [GitHub releases](https://github.com/Parsa-29/emocio/releases) to check which binaries have been published. A passing debug build alone is not a published release.
