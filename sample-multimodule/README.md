# One server, two Android modules

The sample uses the existing InApp MCP core API. Two Android libraries own their debug tools. The app registers both once before starting its server. Only the app's debug manifest selects a debug Application. The libraries need no startup provider, annotation processor or registration metadata.

## What to verify

| Action | Expected result |
| --- | --- |
| Start the debug app and list tools. | One `counter_status` and one `history_total` appear. |
| Tap once, then read both tools. | The active counter and the total each advance by one. |
| End the session and query the same process. | The counter returns a tool error. The history remains readable. |
| Open the activity again. | The session starts at zero. The total is unchanged. Both tool names are still present exactly once. |
| Build release. | The app keeps the counter and the history. It has no MCP dependency, server, debug Application or tool definitions. |
