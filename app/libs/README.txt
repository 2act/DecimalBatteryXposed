xposed-api-82-stubs.jar is a compile-only API surface for the legacy Xposed API used by LSPosed.
It contains declarations only and is referenced with Gradle compileOnly, so it is not packaged in the APK.
The GitHub Actions workflow verifies that no de/robv/android/xposed classes are included in build outputs.
