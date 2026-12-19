# UI report (Compose screens)

## Verified
- Nothing compiled or run (AGENTS.md: sub-agents never run Gradle). Only file existence written; code re-read for imports/nullability.

## Written but unverified (NOT compiled)
Files in app/src/main/kotlin/com/imu/pullup/ui/ (package com.imu.pullup.ui):
- Theme.kt: `fun AppTheme(content: @Composable () -> Unit)` (dark M3, large typography); internal colours ColorGood/Warn/Bad/Muted/Surface.
- PullUpApp.kt: `fun PullUpApp(state: UiState, sessions: List<SessionSummary>, actions: UiActions, cameraContent: @Composable (Modifier) -> Unit, onShareFile: (java.io.File) -> Unit, onPermissionsGranted: () -> Unit)`. State-based tabs 训练/报告/记录, BackHandler to Home, permission gate (requiredBlePermissions() + CAMERA, "授权" button, app-settings button when permanently denied, detected via shouldShowRequestPermissionRationale after a first request), onPermissionsGranted called once all granted.
- HomeScreen.kt: `fun HomeScreen(state: UiState, actions: UiActions, cameraContent: @Composable (Modifier) -> Unit)`: chips, stream warnings, 3:4 camera, 4 s alert banner, counter, phase line + retry, fatigue bar, last rep card, buttons (connect / start / stop / stop replay), toggles, dismissible message, device-picker dialog.
- ReportScreen.kt: `fun ReportScreen(state: UiState)`: empty state, fatigue Canvas curve, speed bars, alert counts (grouped by the Chinese label strings in RepRow.alerts, so AlertType is not imported), rep table.
- SessionsScreen.kt: `fun SessionsScreen(sessions: List<SessionSummary>, actions: UiActions, onShareFile: (java.io.File) -> Unit)`: newest first, badges, 回放/导出/删除 (confirm dialog), refreshSessions() on appear.

Possible compile risks: an unused import (BorderStroke in HomeScreen) only warns; `Tab.entries` needs Kotlin 1.9+.

## Not done
- No previews, no UI tests, no visual check on a device. Camera pose overlay is left to the caller's cameraContent.
- Phase REPLAY shows a "停止回放" button (not in the spec) so the user can leave replay.

## Needed from owner
- Manifest: CAMERA plus BLE permissions (BLUETOOTH_SCAN/CONNECT, or legacy + location for old SDK, per requiredBlePermissions()).
- Dependencies: only compose ui/foundation/material3, activity-compose (already listed). No new ones. Use `enableEdgeToEdge`-agnostic: UI applies systemBarsPadding itself.
- MainActivity must call PullUpApp inside setContent.
