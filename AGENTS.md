# Git workflow
Develop changes on a feature branch and open a pull request into `main`. Wait for builds and device checks, then merge through GitHub. Keep `main` protected from direct pushes, force pushes and deletion. A push to `main` starts the release workflow for that commit.

Keep the APK package ID and signing identity stable across releases. Release credentials belong in the protected GitHub environment `android-release`. Keep upstream VPN implementations behind platform adapters.
