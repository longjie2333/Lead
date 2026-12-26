# Android Build Action

Build one Android variant and collect APK/AAB outputs. Release publishing is intentionally left to the caller workflow.

The action is designed to be called once per variant. If a project has multiple flavors or build types, fan them out in the caller workflow with `strategy.matrix`.

```yaml
jobs:
  android:
    runs-on: ubuntu-latest
    strategy:
      matrix:
        include:
          - variant: release
            tasks: |
              testReleaseUnitTest
              lintRelease
              assembleRelease
              bundleRelease

    steps:
      - uses: actions/checkout@v4

      - id: build
        uses: ./.github/actions/android-build
        with:
          working-directory: app
          gradle-tasks: ${{ matrix.tasks }}
          artifact-name: example-android-${{ matrix.variant }}
          project-properties: |
            apiBaseUrl=${{ secrets.API_BASE_URL }}
          signing-keystore-base64: ${{ secrets.ANDROID_KEYSTORE_BASE64 }}
          signing-store-password: ${{ secrets.ANDROID_KEYSTORE_PASSWORD }}
          signing-key-alias: ${{ secrets.ANDROID_KEY_ALIAS }}
          signing-key-password: ${{ secrets.ANDROID_KEY_PASSWORD }}

      - uses: actions/upload-artifact@v4
        with:
          name: ${{ steps.build.outputs.artifact-name }}
          path: ${{ steps.build.outputs.artifact-dir }}/*
          if-no-files-found: error
```

The [Android workflow](../../workflows/android.build.yml) reads the project version, verifies the APK and publishes the draft after checking the uploaded assets.

Important inputs:

- `working-directory`: Gradle project root.
- `gradle-tasks`: tasks to run, such as `testReleaseUnitTest`, `lintRelease`, `assembleRelease`, and `bundleRelease`.
- `project-properties`: newline-separated `key=value` values that become Gradle `-P` properties.
- `artifact-name`: base name for copied APK/AAB files and the collected artifact directory.
- `apk-globs` / `aab-globs`: override these when a project writes outputs outside the standard Android Gradle Plugin directories.
