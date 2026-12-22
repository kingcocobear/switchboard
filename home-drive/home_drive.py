#!/usr/bin/env python3
"""Home Drive: shares one folder on this computer with the Switchboard app.

Needs only Python 3.9 or newer.   python home_drive.py [folder] [--port 8765]

It can list, download and add files. It can't delete or replace anything.
"""
import argparse, hmac, json, re, secrets, shutil, socket, sys
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.parse import parse_qs, quote, urlsplit


class Refused(Exception):
    def __init__(self, status, message):
        self.status, self.message = status, message


class Handler(BaseHTTPRequestHandler):
    root = code = None
    timeout = 60

    def target(self):
        """Turn ?path= into a real path that is certain to be inside the shared folder."""
        sent = self.headers.get("Authorization", "").encode("utf-8", "replace")
        if not hmac.compare_digest(sent, f"Bearer {self.code}".encode()):
            raise Refused(401, "That access code is wrong.")
        url = urlsplit(self.path)
        parts = [p for p in parse_qs(url.query).get("path", [""])[0].split("/") if p]
        if any(p.startswith(".") or re.search(r'[\\:\x00-\x1f]', p) for p in parts):
            raise Refused(400, "That name isn't allowed.")
        path = self.root.joinpath(*parts).resolve()
        if path != self.root and self.root not in path.parents:
            raise Refused(400, "That is outside the shared folder.")
        return url.path, path

    def answer(self, status, data):
        body = json.dumps(data).encode()
        self.send_response(status)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def guarded(self, work):
        try:
            work()
        except Refused as e:
            self.answer(e.status, {"error": {"message": e.message}})
        except (BrokenPipeError, ConnectionResetError, TimeoutError):
            pass
        except OSError:
            self.answer(500, {"error": {"message": "The computer couldn't read or save that."}})

    def do_GET(self):
        self.guarded(self.get)

    def do_PUT(self):
        self.guarded(self.put)

    def get(self):
        route, path = self.target()
        if route == "/list" and path.is_dir():
            items = []
            for p in path.iterdir():
                if p.name.startswith(".") or p.is_symlink():
                    continue
                items.append({"name": p.name, "folder": p.is_dir(), "size": 0 if p.is_dir() else p.stat().st_size})
            items.sort(key=lambda i: (not i["folder"], i["name"].lower()))
            return self.answer(200, {"items": items})
        if route == "/file" and path.is_file():
            with path.open("rb") as f:
                self.send_response(200)
                self.send_header("Content-Type", "application/octet-stream")
                self.send_header("Content-Length", str(path.stat().st_size))
                self.send_header("Content-Disposition", "attachment; filename*=UTF-8''" + quote(path.name))
                self.end_headers()
                shutil.copyfileobj(f, self.wfile)
            return
        raise Refused(404, "That isn't there any more.")

    def put(self):
        route, path = self.target()
        if route != "/file" or path == self.root or not path.parent.is_dir():
            raise Refused(404, "That folder isn't there any more.")
        try:
            left = int(self.headers["Content-Length"])
            assert left >= 0
        except (TypeError, ValueError, AssertionError):
            raise Refused(411, "The size of the file is missing.")
        if left > shutil.disk_usage(path.parent).free - 500_000_000:
            raise Refused(507, "The home drive is full.")
        name = re.sub(r'[<>"|?*]', "_", path.name)
        stem, dot, end = name.rpartition(".")
        n, spot = 1, path.with_name(name)
        while True:  # "x" mode never replaces a file, so try the next free name
            try:
                out = spot.open("xb")
                break
            except FileExistsError:
                n += 1
                spot = path.with_name(f"{stem} ({n}).{end}" if stem else f"{name} ({n})")
        try:
            with out:
                while left:
                    chunk = self.rfile.read(min(left, 1 << 20))
                    if not chunk:
                        raise ConnectionResetError
                    out.write(chunk)
                    left -= len(chunk)
        except BaseException:
            spot.unlink(missing_ok=True)
            raise
        self.answer(201, {"name": spot.name})


def address():
    s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    try:
        s.connect(("10.255.255.255", 1))  # sends nothing; it only finds this computer's own address
        return s.getsockname()[0]
    except OSError:
        return "127.0.0.1"
    finally:
        s.close()


def main():
    a = argparse.ArgumentParser(description="Share one folder with the Switchboard app.")
    a.add_argument("folder", nargs="?", default=str(Path.home() / "Home Drive"))
    a.add_argument("--port", type=int, default=8765)
    a = a.parse_args()
    root = Path(a.folder).expanduser()
    root.mkdir(parents=True, exist_ok=True)
    saved = Path.home() / ".switchboard-home-drive"
    if not saved.exists():
        saved.touch(mode=0o600)
        saved.write_text(secrets.token_hex(8))
    Handler.root, Handler.code = root.resolve(), saved.read_text().strip()
    if not Handler.code:
        sys.exit(f"The access code file is empty. Delete {saved} and start again.")
    server = ThreadingHTTPServer(("0.0.0.0", a.port), Handler)
    print(f"Sharing:      {Handler.root}\nAddress:      http://{address()}:{a.port}\nAccess code:  {Handler.code}\n\nKeep this window open. Press Ctrl+C to stop.", flush=True)
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        pass


if __name__ == "__main__":
    main()
