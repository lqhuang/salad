"""Exercise the release executable over the same two pipes as an editor."""

import json
import subprocess
import sys
import tempfile
from pathlib import Path
from threading import Timer


def exercise(command, folder, mode):
    file = folder / "Example.scala"
    uri = file.as_uri()
    args = [*command, mode, "--lsp"]
    if mode == "format":
        args += ["--config", "format.json"]
    with subprocess.Popen(
        args, cwd=folder, stdin=subprocess.PIPE, stdout=subprocess.PIPE
    ) as p:
        timeout = Timer(30, p.kill)
        timeout.start()
        try:

            def send(method, params=None, **extra):
                msg = {"jsonrpc": "2.0", "method": method, **extra}
                if params is not None:
                    msg["params"] = params
                body = json.dumps(msg, ensure_ascii=False).encode("utf-8")
                p.stdin.write(f"Content-Length: {len(body)}\r\n\r\n".encode() + body)
                p.stdin.flush()

            def read():
                headers = {}
                while (line := p.stdout.readline()) != b"\r\n":
                    assert line, f"{mode} closed stdout before replying"
                    key, value = line.split(b":", 1)
                    headers[key.lower()] = value.strip()
                return json.loads(p.stdout.read(int(headers[b"content-length"])))

            def request(method, params=None):
                send(method, params, id=1)
                reply = read()
                assert reply.get("id") == 1, reply
                return reply

            def change(version, text, **event):
                send(
                    "textDocument/didChange",
                    {
                        "textDocument": {"uri": uri, "version": version},
                        "contentChanges": [{"text": text, **event}],
                    },
                )

            def diagnostics(version):
                msg = read()
                assert msg["method"] == "textDocument/publishDiagnostics", msg
                params = msg["params"]
                assert params["uri"] == uri and params.get("version") == version, params
                return params["diagnostics"]

            result = request(
                "initialize",
                {
                    "processId": None,
                    "rootUri": folder.as_uri(),
                    "capabilities": {
                        "general": {"positionEncodings": ["utf-8", "utf-16"]},
                        "textDocument": {
                            "publishDiagnostics": {"versionSupport": True}
                        },
                    },
                },
            )
            caps = result["result"]["capabilities"]
            assert (
                caps["positionEncoding"] == "utf-16" and caps["textDocumentSync"] == 1
            ), caps
            assert caps.get("documentFormattingProvider", False) == (
                mode == "format"
            ), caps
            send("initialized", {})
            text = 'final object Café { val s = "🥗" }'
            send(
                "textDocument/didOpen",
                {
                    "textDocument": {
                        "uri": uri,
                        "languageId": "scala",
                        "version": 1,
                        "text": text,
                    }
                },
            )
            fmt = {
                "textDocument": {"uri": uri},
                "options": {"insertSpaces": True, "tabSize": 8},
            }
            if mode == "format":
                edits = request("textDocument/formatting", fmt)["result"]
                expected = 'final object Café:\n    val s = "🥗"\n'
                assert edits == [
                    {
                        "newText": expected,
                        "range": {
                            "start": {"line": 0, "character": 0},
                            "end": {
                                "line": 0,
                                "character": len(text.encode("utf-16-le")) // 2,
                            },
                        },
                    }
                ], edits
                change(2, "object A { val x = }")
                assert (
                    request("textDocument/formatting", fmt)["error"]["code"] == -32803
                )
                start = {"line": 0, "character": 0}
                change(3, "x", range={"start": start, "end": start})
                assert (
                    request("textDocument/formatting", fmt)["error"]["code"] == -32602
                )
                change(4, expected)
                change(
                    3, text
                )  # An older version must not replace the recovered full text.
                assert request("textDocument/formatting", fmt)["result"] == []
            else:
                (warning,) = diagnostics(1)
                assert (warning["code"], warning["severity"], warning["source"]) == (
                    "RedundantFinalObject",
                    2,
                    "salad",
                ), warning
                change(2, '// first line\r\nval s = "🥗é"; val x = null\r\n')
                (error,) = diagnostics(2)
                assert (error["code"], error["severity"]) == ("NoNull", 1), error
                assert error["range"] == {
                    "start": {"line": 1, "character": 23},
                    "end": {"line": 1, "character": 27},
                }, error
                change(3, "object A { val x = }")
                (problem,) = diagnostics(3)
                assert (
                    problem["severity"] == 1 and "cannot parse" in problem["message"]
                ), problem
                change(4, "object Clean\n")
                assert diagnostics(4) == []
            send("textDocument/didClose", {"textDocument": {"uri": uri}})
            if mode == "lint":
                assert diagnostics(None) == []
            else:
                assert (
                    request("textDocument/formatting", fmt)["error"]["code"] == -32602
                )
            assert request("shutdown")["result"] is None
            send("exit")
            assert p.wait(timeout=10) == 0  # The editor has not closed stdin.
            assert not p.stdout.read(), "non-protocol output after exit"
        finally:
            timeout.cancel()
            if p.poll() is None:
                p.kill()


if __name__ == "__main__":
    command = [str(Path(sys.argv[1]).resolve()), *sys.argv[2:]]
    with tempfile.TemporaryDirectory() as tmp:
        folder = Path(tmp).resolve()
        (folder / "Example.scala").write_text("object OnDisk\n")
        (folder / "salad.json").write_text('{"lint":{"rules":{"NoNull":"error"}}}')
        (folder / "format.json").write_text('{"indentWidth":4}')
        for mode in ("format", "lint"):
            exercise(command, folder, mode)
            assert (folder / "Example.scala").read_text() == "object OnDisk\n"
            print(f"{mode} --lsp: OK", flush=True)
