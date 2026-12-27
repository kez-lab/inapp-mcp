# Multiple Android emulators

Each device runs its own in-app server. Use the serial to select an emulator and give each connection its own host port. An instance ID identifies one running server and changes when its process restarts.

## Connection contract

| Operation | Expected behavior |
| --- | --- |
| List two emulators serving the same device port | Report each serial, server name and instance ID. A missing server or offline emulator cannot hide its healthy peer. |
| Connect a pair for MCP clients | Return distinct loopback URLs, validate both targets before publishing any URL, and preserve existing ADB forwards. |
| Call an action | Select exactly one serial. Reject a stale ID or mismatched server. Require the selected process ID for mutations. |
| Stop, fail or lose a device | Remove only forwards still owned by the command. Never redirect a call to a different serial. |
