# Multiple Android emulators

Each device runs its own in-app server. Use the serial to select an emulator and give each connection its own host port. An instance ID identifies one running server and changes when its process restarts.

## Connection contract

| Operation | Expected behavior |
| --- | --- |
| List two emulators serving the same device port | Report each serial, server name and instance ID. A missing server or offline emulator cannot hide its healthy peer. |
| Connect a pair for MCP clients | Return distinct loopback URLs, validate both targets before publishing any URL, and preserve existing ADB forwards. |
| Call an action | Select exactly one serial. Reject a stale ID or mismatched server. Require the selected process ID for mutations. |
| Stop, fail or lose a device | Remove only forwards still owned by the command. Never redirect a call to a different serial. |

## Quick start

Run a debug app with InApp MCP on each emulator. Use Python 3.8+ and ADB on your PATH. The CLI runs on the host and also works with apps using InApp MCP 0.3.0.

Use the commands below from this checkout. You can also [download the standalone CLI](https://github.com/kez-lab/inapp-mcp/releases/download/v0.3.1/mcp_devices.py) and replace `scripts/mcp_devices.py` with the downloaded path. No extra Python packages are required.

```sh
python3 scripts/mcp_devices.py list
python3 scripts/mcp_devices.py connect emulator-5554 emulator-5556
```

Replace the serials with the ones in the list. The helper targets port 8787 **inside each device**. Use `--device-port 8788` for an app listening on 8788. Use `--server study-timer` to check the expected server name on each target. A failed probe is reported on its own row. The list exits nonzero for an empty inventory or any failed probe.

### Connect two MCP clients or register two names

`connect` prints a JSON array with `serial`, `serverName`, `instanceId` and `url` for each connection. Keep it running. Register each printed URL under a distinct name in your MCP client. Select by serial even when both apps have the same server name.

For stable client configuration, request specific **host** ports. Existing forwards are never overwritten. If a port is taken, choose a different one or omit the port for automatic allocation.

```sh
python3 scripts/mcp_devices.py connect emulator-5554=18787 emulator-5556=28787
# After both probes succeed, use these entries in your client configuration
# android-5554  http://127.0.0.1:18787/mcp
# android-5556  http://127.0.0.1:28787/mcp
```

Press Ctrl+C to close the session. After a device disconnects, rerun discovery and reconnect. The helper does not move a session to a replacement emulator.

### Call one action directly

```sh
python3 scripts/mcp_devices.py call emulator-5554 mcp_get_server_info
python3 scripts/mcp_devices.py call emulator-5556 api_list_mocks
# Only on a test app with HTTP mocking enabled, using that row's current instanceId
python3 scripts/mcp_devices.py call emulator-5556 api_set_mock \
  '{"method":"GET","path":"/orders","statusCode":503,"times":1}' \
  --instance "$INSTANCE_ID"
```

`call` uses the HTTP action schema and a temporary forward. It rejects a mismatched ID before sending the action. For writes, enable `requireInstanceId = true` in the app so the server also checks the ID if the process restarts between discovery and execution. Refresh the ID after every restart. ADB reverse mappings and any shared backend remain under your control.

Run `python3 -B scripts/test_mcp_devices.py` for the host routing tests.
