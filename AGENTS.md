# Манифест VakaVPN

Минимум действий со стороны пользователя. Клиент сам выполняет технические шаги и восстанавливает прежнее состояние после временной операции, включая ошибки и отмену. Если действие прервёт VPN, один раз объясните последствия и запросите согласие. Отказ сохраняет текущее подключение. Фоновые проверки не прерывают VPN. Явное отключение пользователем имеет приоритет над автоматическим восстановлением.

# Git workflow
Develop changes on a feature branch and open a pull request into `main`. Wait for builds and device checks, then merge through GitHub. Keep `main` protected from direct pushes, force pushes and deletion. A push to `main` starts the release workflow for that commit.

Keep the APK package ID and signing identity stable across releases. Release credentials belong in the protected GitHub environment `android-release`. Keep upstream VPN implementations behind platform adapters.

## Windows and Android feature parity

Windows and Android must offer the same user-facing functionality. When adding or changing a feature on either client, check the equivalent flow on the other and ship both implementations in the same release. Use controls appropriate to each platform for the same action, such as pull-to-refresh on Android and a refresh button on Windows.

For client changes, describe how the affected flow was verified on each platform in the pull request. If an operating-system limitation prevents equivalent behavior, raise it with the maintainer before merging a one-platform implementation.

## Client menus and dialogs

Use the VakaVPN theme for app-owned menus, pickers, confirmations, and error dialogs on Android and Windows. Reuse the route picker, themed sheets, and window resources used by the rest of the client. Include a clear title, legible selection and focus states, and a way to cancel. Check the actual entry point in a device or window UI test. A stock gray Android AlertDialog with setItems, an unstyled popup, or a Windows MessageBox is unsuitable for an app-owned screen. Keep operating-system permission, file, credential, and installer prompts under system control.
