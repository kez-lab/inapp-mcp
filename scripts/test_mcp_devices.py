"""Host routing tests. No running ADB server or emulator is needed."""
import io
import json
import unittest
from contextlib import nullcontext, redirect_stdout
from types import SimpleNamespace
from unittest.mock import patch

import mcp_devices as cli


class DeviceRoutingTest(unittest.TestCase):
    def setUp(self):
        self.args = SimpleNamespace(device_port=8787, server="test", serial="emulator-5554",
                                    instance=None, tool="reset", arguments={})
        self.health = dict(status="ok", endpoint="/mcp", port=8787,
                           serverName="test", instanceId="first")

    @patch.object(cli, "forward", return_value=nullcontext(12345))
    @patch.object(cli, "request")
    def test_write_requires_current_instance_before_post(self, request, _forward):
        for instance in (None, "second"):
            self.args.instance = instance
            request.side_effect = [self.health, {"name": "reset", "readOnly": False}]
            with self.assertRaises(cli.TargetError):
                cli.call(self.args)
            self.assertTrue(all(len(call.args) == 2 for call in request.call_args_list))
        self.args.instance = "first"
        request.side_effect = [self.health, {"name": "reset", "readOnly": False},
                               {"action": "reset", "result": "done"}]
        with redirect_stdout(io.StringIO()):
            cli.call(self.args)
        request.assert_called_with(12345, "/actions/reset", {"instance_id": "first"})

    @patch.object(cli, "adb")
    def test_reassigned_port_is_preserved(self, adb):
        adb.side_effect = ["12345", "emulator-5556 tcp:12345 tcp:8787"]
        with cli.forward(self.args.serial, 8787) as port:
            self.assertEqual(port, 12345)
        self.assertEqual(adb.call_count, 2)

    @patch.object(cli.signal, "signal")
    @patch.object(cli, "request")
    @patch.object(cli, "adb")
    def test_second_device_failure_rolls_back_first_without_publishing(self, adb, request, _signal):
        self.args.targets = [self.args.serial, "emulator-5556"]
        request.return_value = self.health
        adb.side_effect = ["12345", cli.TargetError("offline"),
                           "emulator-5554 tcp:12345 tcp:8787", ""]
        with redirect_stdout(io.StringIO()) as output, self.assertRaisesRegex(cli.TargetError, "offline"):
            cli.connect(self.args)
        self.assertEqual(output.getvalue(), "")
        adb.assert_called_with("-s", self.args.serial, "forward", "--remove", "tcp:12345")

    @patch.object(cli, "forward", return_value=nullcontext(12345))
    @patch.object(cli, "request")
    @patch.object(cli, "adb")
    def test_list_keeps_healthy_results_on_partial_failure(self, adb, request, _forward):
        adb.return_value = "emulator-5554 offline\nemulator-5556 device\nusb-serial device"
        request.return_value = self.health
        with redirect_stdout(io.StringIO()) as output:
            self.assertEqual(cli.inventory(self.args), 1)
        self.assertEqual(json.loads(output.getvalue()), [
            {"serial": "emulator-5554", "error": "offline"},
            {"serial": "emulator-5556", "serverName": "test", "instanceId": "first"},
        ])


if __name__ == "__main__":
    unittest.main()
