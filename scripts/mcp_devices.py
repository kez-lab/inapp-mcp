#!/usr/bin/env python3
"""Discover Android MCP servers, open separate client URLs, or call one selected device."""
import argparse
import http.client
import json
import signal
import subprocess
import sys
from contextlib import ExitStack, contextmanager
from threading import Event
from urllib.parse import quote


class TargetError(RuntimeError):
    pass


def adb(*args):
    try:
        proc = subprocess.run(["adb", *args], text=True, capture_output=True, timeout=12)
    except subprocess.TimeoutExpired as exc:
        raise TargetError("ADB timed out") from exc
    if proc.returncode:
        raise TargetError(proc.stderr.strip() or "ADB failed")
    return proc.stdout.strip()


def mappings():
    return {tuple(row.split()) for row in adb("forward", "--list").splitlines()}


@contextmanager
def forward(serial, device_port, host_port=0):
    remote = f"tcp:{device_port}"
    assigned = adb("-s", serial, "forward", "--no-rebind", f"tcp:{host_port}", remote)
    local = host_port or int(assigned)
    binding = (serial, f"tcp:{local}", remote)
    try:
        yield local
    finally:
        # A disconnected serial may have lost its forward, and another device may now own the port.
        if binding in mappings():
            adb("-s", serial, "forward", "--remove", binding[1])


def request(port, path, arguments=None):
    conn = http.client.HTTPConnection("127.0.0.1", port, timeout=5)
    try:
        if arguments is None:
            conn.request("GET", path)
        else:
            conn.request("POST", path, json.dumps(arguments), {"Content-Type": "application/json"})
        res = conn.getresponse()
        body = json.loads(res.read())
        if not isinstance(body, dict):
            raise TargetError("Expected a JSON object from InApp MCP")
        if res.status != 200 or body.get("ok") is False:
            raise TargetError(body.get("error", f"HTTP {res.status}"))
        return body
    finally:
        conn.close()


def identify(serial, local, args):
    info = request(local, "/health")
    if (info.get("status") != "ok" or info.get("endpoint") != "/mcp"
            or info.get("port") != args.device_port or not info.get("instanceId")
            or not info.get("serverName")):
        raise TargetError(f"{serial}: unexpected /health response")
    if args.server and info["serverName"] != args.server:
        raise TargetError(f"{serial}: expected {args.server}, got {info['serverName']}")
    return {"serial": serial, "serverName": info["serverName"], "instanceId": info["instanceId"]}


ERRORS = (TargetError, OSError, ValueError, http.client.HTTPException)


def inventory(args):
    """Probe all connected emulators, including failures in the JSON result."""
    rows = []
    for line in adb("devices").splitlines():
        fields = line.split()
        if len(fields) < 2 or not fields[0].startswith("emulator-"):
            continue
        serial, state = fields[:2]
        try:
            if state != "device":
                raise TargetError(state)
            with forward(serial, args.device_port) as local:
                target = identify(serial, local, args)
            rows.append(target)
        except ERRORS as exc:
            rows.append({"serial": serial, "error": str(exc)})
    print(json.dumps(rows, indent=2))
    return int(not rows or any("error" in row for row in rows))


def call(args):
    """Call one action on a selected device. Writes require --instance."""
    if not args.serial or not args.tool:
        raise TargetError("Select one device serial and one action")
    if not isinstance(args.arguments, dict) or "instance_id" in args.arguments:
        raise TargetError("Pass a JSON object and use --instance for the process ID")
    with forward(args.serial, args.device_port) as local:
        target = identify(args.serial, local, args)
        if args.instance is not None and args.instance != target["instanceId"]:
            raise TargetError("Instance ID mismatch. List devices again.")
        path = "/actions/" + quote(args.tool, safe="")
        schema = request(local, path)
        if schema.get("name") != args.tool:
            raise TargetError("Unexpected action schema")
        arguments = args.arguments.copy()
        if schema.get("readOnly") is not True:
            if not args.instance:
                raise TargetError("Mutations require --instance from the selected device's list result")
            arguments["instance_id"] = args.instance
        result = request(local, path, arguments)
        if result.get("action") != args.tool or "result" not in result:
            raise TargetError("Unexpected action response")
        print(json.dumps({**target, "result": result["result"]}, ensure_ascii=False, indent=2))


def port(value):
    number = int(value)
    if not 1 <= number <= 65535:
        raise ValueError("Port must be between 1 and 65535")
    return number


def connect(args):
    """Hold one MCP URL per serial until Ctrl+C. ADB assigns unused ports by default."""
    targets = {}
    for label in args.targets:
        serial, sep, value = label.partition("=")
        if not serial or serial in targets:
            raise TargetError("Supply each device serial once")
        targets[serial] = port(value) if sep else 0
    done = Event()
    for sig in (signal.SIGTERM, signal.SIGINT):
        signal.signal(sig, lambda *_: done.set())
    with ExitStack() as stack:
        rows = []
        # Reserve requested ports before asking ADB to allocate dynamic ones.
        for serial, fixed in sorted(targets.items(), key=lambda item: not item[1]):
            local = stack.enter_context(forward(serial, args.device_port, fixed))
            target = identify(serial, local, args)
            rows.append({**target, "url": f"http://127.0.0.1:{local}/mcp"})
        if done.is_set():
            return
        print(json.dumps(rows), flush=True)
        done.wait()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest="command", required=True)
    for name, action in (("list", inventory), ("connect", connect), ("call", call)):
        cmd = commands.add_parser(name, help=action.__doc__)
        cmd.set_defaults(run=action)
        cmd.add_argument("--device-port", type=port, default=8787, help="Port inside Android (default 8787)")
        cmd.add_argument("--server", help="Require this serverName from /health")
        if name == "connect":
            cmd.add_argument("targets", nargs="+", metavar="SERIAL[=HOST_PORT]")
        if name == "call":
            cmd.add_argument("serial")
            cmd.add_argument("tool")
            cmd.add_argument("arguments", type=json.loads, nargs="?", default={})
            cmd.add_argument("--instance", help="Expected instanceId, required for writes")
    args = parser.parse_args()
    try:
        return args.run(args)
    except ERRORS as exc:
        parser.exit(1, f"{args.command}: {exc}\n")


if __name__ == "__main__":
    sys.exit(main())
