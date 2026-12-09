# Git workflow
Develop changes on a feature branch and open a pull request into `main`. Wait for builds and device checks, then merge through GitHub. Keep `main` protected from direct pushes, force pushes and deletion. A push to `main` starts the release workflow for that commit.

Keep the APK package ID and signing identity stable across releases. Release credentials belong in the protected GitHub environment `android-release`. Keep upstream VPN implementations behind platform adapters.

## Windows and Android feature parity

Windows and Android must offer the same user-facing functionality. When adding or changing a feature on either client, check the equivalent flow on the other and ship both implementations in the same release. Use controls appropriate to each platform for the same action, such as pull-to-refresh on Android and a refresh button on Windows.

For client changes, describe how the affected flow was verified on each platform in the pull request. If an operating-system limitation prevents equivalent behavior, raise it with the maintainer before merging a one-platform implementation.
