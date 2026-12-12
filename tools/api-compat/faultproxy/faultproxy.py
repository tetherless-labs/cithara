#!/usr/bin/env python3
"""Fault-injection HTTP proxy for device checks of Cithara (offline UX, OUX-0.03).

Python 3.9, standard library only. Host-side tool, not part of Gradle.

  faultproxy.py --upstream 127.0.0.1:<server port> [--listen-port 4599] [--control-port 4598]
                [--rules rules.json]
  faultproxy.py --self-test

Listens on 127.0.0.1 only (the emulator reaches the host's loopback as 10.0.2.2) and forwards every
request to the upstream unchanged, unless a rule applies. A rule list is evaluated per request; the
first rule whose `match` matches the Subsonic endpoint name (the last path segment without `.view`,
for example /rest/getAlbum.view -> getAlbum) applies:

  match           regex (re.search) on the endpoint name; empty or absent = every request
  delay_ms        sleep this long first, then do whatever else the rule says (or forward)
  status          answer this HTTP status with a short text body (never forwards)
  stall           accept the request and never answer; the socket is kept until the client closes it
  subsonic_error  HTTP 200 with a Subsonic "failed" envelope. An int code, or {"code": N, "message": "..."}.
                  JSON when the request's `f` parameter is json (or jsonp), XML when `f` is absent or xml
  redirect        3xx status: Location is the same path (and query) on the origin the client used,
                  built from the request's Host header, never from the upstream

Where the rules come from (precedence):
  1. Rules sent to the control port (POST /__fault) win while they are set; an empty list means "no
     rules" and also wins over the file.
  2. DELETE /__fault clears them; then the --rules file applies (re-read on every request; a missing or
     invalid file means no rules).
Control port (127.0.0.1 only), body = JSON list of rules, or {"rules": [...]}, or one rule object:
  POST /__fault    replace the rules          GET /__fault     {"source": ..., "rules": [...],
                                                              "upstream": "127.0.0.1:<port>"}
  DELETE /__fault  clear the control rules
--upstream is required and its port is never 4533 (the developer's own server): the proxy refuses to
start. GET /__fault reports the upstream so that a test can check where its traffic would go.

Logging: one line per request on stdout: time, endpoint name, outcome. Query strings, headers and
bodies are never logged (Subsonic query strings carry credentials).
"""
import argparse
import http.client
import json
import os
import re
import select
import socket
import sys
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import parse_qs, urlsplit
from xml.sax.saxutils import quoteattr

LOOPBACK = "127.0.0.1"
HOP = {"connection", "keep-alive", "proxy-authenticate", "proxy-authorization", "te", "trailers",
       "transfer-encoding", "upgrade", "proxy-connection"}
RULE_KEYS = {"match", "delay_ms", "status", "stall", "subsonic_error", "redirect"}
ERROR_TEXT = {0: "Generic error", 10: "Required parameter is missing", 20: "Incompatible client version",
              30: "Incompatible server version", 40: "Wrong username or password",
              41: "Token authentication not supported", 50: "User is not authorized",
              60: "Trial period is over", 70: "The requested data was not found"}
STALL_LIMIT_S = 3600

_log_lock = threading.Lock()
_log_sink = None  # replaced by the self-test


def log(msg):
    line = time.strftime("%H:%M:%S ") + msg
    with _log_lock:
        if _log_sink is not None:
            _log_sink(line)
        else:
            sys.stdout.write(line + "\n")
            sys.stdout.flush()


def endpoint_name(path):
    p = path.split("?", 1)[0].rstrip("/")
    seg = p.rsplit("/", 1)[-1]
    if seg.endswith(".view"):
        seg = seg[:-5]
    return seg or p or "/"


def validate_rules(data):
    """Returns a clean list of rules; raises ValueError with a clear message."""
    if isinstance(data, dict) and "rules" in data:
        data = data["rules"]
    elif isinstance(data, dict):
        data = [data]
    if not isinstance(data, list):
        raise ValueError("rules must be a JSON list of rule objects")
    out = []
    for i, r in enumerate(data):
        if not isinstance(r, dict):
            raise ValueError("rule %d is not an object" % i)
        unknown = set(r) - RULE_KEYS - {"comment"}
        if unknown:
            raise ValueError("rule %d: unknown field(s) %s" % (i, ", ".join(sorted(unknown))))
        m = r.get("match") or ""
        if not isinstance(m, str):
            raise ValueError("rule %d: match must be a string" % i)
        try:
            re.compile(m)
        except re.error as e:
            raise ValueError("rule %d: bad match regex: %s" % (i, e))
        for k in ("delay_ms", "status", "redirect"):
            if k in r and (isinstance(r[k], bool) or not isinstance(r[k], int)):
                raise ValueError("rule %d: %s must be an integer" % (i, k))
        if "status" in r and not 100 <= r["status"] <= 599:
            raise ValueError("rule %d: status out of range" % i)
        if "redirect" in r and not 300 <= r["redirect"] <= 399:
            raise ValueError("rule %d: redirect must be a 3xx status" % i)
        if "delay_ms" in r and r["delay_ms"] < 0:
            raise ValueError("rule %d: delay_ms must be >= 0" % i)
        se = r.get("subsonic_error")
        if se is not None:
            if isinstance(se, dict):
                if isinstance(se.get("code"), bool) or not isinstance(se.get("code"), int):
                    raise ValueError("rule %d: subsonic_error.code must be an integer" % i)
            elif isinstance(se, bool) or not isinstance(se, int):
                raise ValueError("rule %d: subsonic_error must be an integer or {code, message}" % i)
        out.append(r)
    return out


class RuleStore(object):
    def __init__(self, rules_file=None):
        self.rules_file = rules_file
        self.control_rules = None  # None = never set (or cleared)
        self.lock = threading.Lock()

    def set(self, rules):
        with self.lock:
            self.control_rules = rules

    def clear(self):
        with self.lock:
            self.control_rules = None

    def _file_rules(self):
        if not self.rules_file:
            return []
        try:
            with open(self.rules_file) as f:
                return validate_rules(json.load(f))
        except (OSError, ValueError):
            return []

    def current(self):
        """Returns (source, rules)."""
        with self.lock:
            cr = self.control_rules
        if cr is not None:
            return "control", cr
        fr = self._file_rules()
        return ("file" if self.rules_file else "none"), fr

    def find(self, ep):
        for r in self.current()[1]:
            m = r.get("match") or ""
            if not m or re.search(m, ep):
                return r
        return None


def subsonic_failed(code, message, as_json):
    if as_json:
        body = {"subsonic-response": {"status": "failed", "version": "1.16.1",
                                      "error": {"code": code, "message": message}}}
        return json.dumps(body).encode("utf-8"), "application/json"
    xml = ('<?xml version="1.0" encoding="UTF-8"?>'
           '<subsonic-response xmlns="http://subsonic.org/restapi" status="failed" version="1.16.1">'
           '<error code="%d" message=%s/></subsonic-response>' % (code, quoteattr(message)))
    return xml.encode("utf-8"), "text/xml"


class ProxyHandler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def log_message(self, *args):
        pass

    def _reply(self, status, body, ctype="text/plain", extra=None):
        self.send_response(status)
        self.send_header("Content-Type", ctype)
        self.send_header("Content-Length", str(len(body)))
        for k, v in (extra or {}).items():
            self.send_header(k, v)
        self.end_headers()
        if self.command != "HEAD":
            self.wfile.write(body)

    def _stall(self):
        self.close_connection = True
        end = time.time() + STALL_LIMIT_S
        while time.time() < end:
            try:
                ready, _, _ = select.select([self.connection], [], [], 1.0)
                if ready and not self.connection.recv(4096):
                    return
            except (OSError, ValueError):
                return

    def _params(self, body):
        params = parse_qs(urlsplit(self.path).query)
        ctype = self.headers.get("Content-Type", "")
        if body and "application/x-www-form-urlencoded" in ctype:
            try:
                for k, v in parse_qs(body.decode("utf-8", "replace")).items():
                    params.setdefault(k, []).extend(v)
            except ValueError:
                pass
        return params

    def _handle(self):
        store = self.server.store
        ep = endpoint_name(self.path)
        try:
            length = int(self.headers.get("Content-Length") or 0)
        except ValueError:
            length = 0
        body = self.rfile.read(length) if length else b""
        rule = store.find(ep)
        delayed = ""
        if rule and rule.get("delay_ms"):
            time.sleep(rule["delay_ms"] / 1000.0)
            delayed = " +%dms" % rule["delay_ms"]
        try:
            if rule and rule.get("stall"):
                log("%s STALL%s" % (ep, delayed))
                self._stall()
                return
            if rule and rule.get("status"):
                st = rule["status"]
                self._reply(st, b"Service Unavailable" if st >= 500 else b"Error")
                log("%s injected %d%s" % (ep, st, delayed))
                return
            if rule and rule.get("subsonic_error") is not None:
                se = rule["subsonic_error"]
                code = se["code"] if isinstance(se, dict) else se
                msg = (se.get("message") if isinstance(se, dict) else None) or ERROR_TEXT.get(code, "Injected error")
                fmt = (self._params(body).get("f") or ["xml"])[0].lower()
                payload, ctype = subsonic_failed(code, msg, fmt in ("json", "jsonp"))
                self._reply(200, payload, ctype)
                log("%s injected subsonic error %d%s" % (ep, code, delayed))
                return
            if rule and rule.get("redirect"):
                st = rule["redirect"]
                host = self.headers.get("Host") or "%s:%d" % self.server.server_address[:2]
                self._reply(st, b"", "text/plain", {"Location": "http://%s%s" % (host, self.path)})
                log("%s injected redirect %d%s" % (ep, st, delayed))
                return
            self._forward(ep, body, delayed)
        except (BrokenPipeError, ConnectionResetError, socket.timeout):
            self.close_connection = True
            log("%s client closed%s" % (ep, delayed))

    def _forward(self, ep, body, delayed):
        up = self.server.upstream
        headers = {k: v for k, v in self.headers.items() if k.lower() not in HOP and k.lower() != "host"}
        headers["Host"] = "%s:%d" % up
        conn = http.client.HTTPConnection(up[0], up[1], timeout=120)
        try:
            conn.request(self.command, self.path, body=body or None, headers=headers)
            r = conn.getresponse()
        except (OSError, http.client.HTTPException):
            conn.close()
            self._reply(502, b"Bad Gateway")
            log("%s upstream error%s" % (ep, delayed))
            return
        n = 0
        try:
            no_body = self.command == "HEAD" or r.status in (204, 304) or 100 <= r.status < 200
            chunked = r.getheader("Content-Length") is None and not no_body
            self.send_response(r.status, r.reason)
            for k, v in r.getheaders():
                if k.lower() in HOP:
                    continue
                self.send_header(k, v)
            if chunked:
                self.send_header("Transfer-Encoding", "chunked")
            self.end_headers()
            if not no_body:
                while True:
                    data = r.read(65536)
                    if not data:
                        break
                    n += len(data)
                    if chunked:
                        self.wfile.write(b"%x\r\n" % len(data) + data + b"\r\n")
                    else:
                        self.wfile.write(data)
                if chunked:
                    self.wfile.write(b"0\r\n\r\n")
            log("%s %d %dB%s" % (ep, r.status, n, delayed))
        except (OSError, http.client.HTTPException):
            self.close_connection = True
            log("%s %d aborted after %dB%s" % (ep, r.status, n, delayed))
        finally:
            conn.close()

    do_GET = _handle
    do_POST = _handle
    do_HEAD = _handle
    do_PUT = _handle
    do_DELETE = _handle
    do_OPTIONS = _handle


class ControlHandler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def log_message(self, *args):
        pass

    def _json(self, status, obj):
        body = json.dumps(obj).encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def _route(self):
        if urlsplit(self.path).path != "/__fault":
            self._json(404, {"error": "only /__fault exists"})
            return False
        return True

    def do_GET(self):
        if self._route():
            source, rules = self.server.store.current()
            self._json(200, {"source": source, "rules": rules,
                             "upstream": "%s:%d" % self.server.upstream})

    def do_POST(self):
        length = int(self.headers.get("Content-Length") or 0)
        raw = self.rfile.read(length) if length else b""
        if not self._route():
            return
        try:
            rules = validate_rules(json.loads(raw.decode("utf-8") or "[]"))
        except ValueError as e:
            self._json(400, {"error": str(e)})
            return
        self.server.store.set(rules)
        log("control: %d rule(s) set" % len(rules))
        self._json(200, {"source": "control", "rules": rules})

    def do_DELETE(self):
        if self._route():
            self.server.store.clear()
            log("control: rules cleared")
            self._json(200, {"source": "none", "rules": []})


class QuietServer(ThreadingHTTPServer):
    daemon_threads = True
    allow_reuse_address = True


def make_servers(listen_port, control_port, upstream, rules_file):
    store = RuleStore(rules_file)
    proxy = QuietServer((LOOPBACK, listen_port), ProxyHandler)
    try:
        control = QuietServer((LOOPBACK, control_port), ControlHandler)
    except OSError:
        proxy.server_close()
        raise
    proxy.store = control.store = store
    proxy.upstream = control.upstream = upstream
    return proxy, control


FORBIDDEN_UPSTREAM_PORT = 4533  # the developer's own server: tests never reach it through the proxy


def parse_upstream(text):
    host, _, port = text.rpartition(":")
    if not host or not port.isdigit():
        raise argparse.ArgumentTypeError("expected host:port, got %r" % text)
    if int(port) == FORBIDDEN_UPSTREAM_PORT:
        raise argparse.ArgumentTypeError(
            "refusing upstream port %d: it is the developer's own server, never a test upstream" % FORBIDDEN_UPSTREAM_PORT)
    return host, int(port)


# ---------------------------------------------------------------- self-test

class FakeUpstream(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"
    DATA = bytes(bytearray(i % 251 for i in range(300000)))
    seen_host = []

    def log_message(self, *args):
        pass

    def do_GET(self):
        ep = endpoint_name(self.path)
        FakeUpstream.seen_host.append(self.headers.get("Host"))
        if ep == "ping":
            body = b'{"subsonic-response":{"status":"ok","version":"1.16.1"}}'
            self.send_response(200)
            self.send_header("Content-Type", "application/json")
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)
        elif ep == "stream":
            rng = self.headers.get("Range")
            if rng:
                m = re.match(r"bytes=(\d+)-(\d*)$", rng)
                a = int(m.group(1))
                b = int(m.group(2)) if m.group(2) else len(self.DATA) - 1
                part = self.DATA[a:b + 1]
                self.send_response(206)
                self.send_header("Content-Range", "bytes %d-%d/%d" % (a, b, len(self.DATA)))
            else:
                part = self.DATA
                self.send_response(200)
            self.send_header("Content-Type", "audio/mpeg")
            self.send_header("Accept-Ranges", "bytes")
            self.send_header("Content-Length", str(len(part)))
            self.end_headers()
            self.wfile.write(part)
        elif ep == "noLength":
            self.send_response(200)
            self.send_header("Content-Type", "text/plain")
            self.send_header("Connection", "close")
            self.end_headers()
            self.wfile.write(b"x" * 100000)
            self.close_connection = True
        else:
            self.send_response(404)
            self.send_header("Content-Length", "0")
            self.end_headers()


def _self_test():
    global _log_sink
    lines = []
    _log_sink = lines.append
    results = []

    def check(name, cond, detail=""):
        results.append((name, bool(cond)))
        print("%s %s%s" % ("ok  " if cond else "FAIL", name, (" (%s)" % detail) if detail and not cond else ""))

    fake = QuietServer((LOOPBACK, 0), FakeUpstream)
    threading.Thread(target=fake.serve_forever, daemon=True).start()
    proxy, control = make_servers(0, 0, (LOOPBACK, fake.server_address[1]), None)
    for s in (proxy, control):
        threading.Thread(target=s.serve_forever, daemon=True).start()
    pport, cport = proxy.server_address[1], control.server_address[1]
    creds = "u=alice&t=tok123&s=salt456&p=secretpw&apiKey=key789&c=test"

    def get(path, method="GET", headers=None, body=None, timeout=10, port=pport):
        c = http.client.HTTPConnection(LOOPBACK, port, timeout=timeout)
        try:
            c.request(method, path, body=body, headers=headers or {})
            r = c.getresponse()
            return r.status, dict((k.lower(), v) for k, v in r.getheaders()), r.read()
        finally:
            c.close()

    def setrules(rules):
        st, _, _ = get("/__fault", "POST", {"Content-Type": "application/json"}, json.dumps(rules), port=cport)
        return st

    # pass-through
    st, h, b = get("/rest/ping.view?%s&f=json" % creds)
    check("pass-through status and body", st == 200 and b.startswith(b'{"subsonic-response"'))
    check("Host rewritten to the upstream", FakeUpstream.seen_host[-1] == "%s:%d" % (LOOPBACK, fake.server_address[1]),
          str(FakeUpstream.seen_host[-1]))
    st, h, b = get("/rest/stream.view?%s&id=1" % creds)
    check("large body streamed intact", st == 200 and b == FakeUpstream.DATA)
    st, h, b = get("/rest/stream.view?%s&id=1" % creds, headers={"Range": "bytes=1000-1999"})
    check("Range request answered 206 with the slice", st == 206 and b == FakeUpstream.DATA[1000:2000]
          and h.get("content-range") == "bytes 1000-1999/300000", "%s %s" % (st, h.get("content-range")))
    st, h, b = get("/rest/noLength.view?%s" % creds)
    check("no Content-Length -> chunked", st == 200 and h.get("transfer-encoding") == "chunked" and b == b"x" * 100000)
    st, _, _ = get("/rest/missing.view?%s" % creds)
    check("upstream status preserved", st == 404)

    # control port
    up = "%s:%d" % (LOOPBACK, fake.server_address[1])
    check("control GET starts empty and reports the upstream",
          json.loads(get("/__fault", port=cport)[2]) == {"source": "none", "rules": [], "upstream": up})
    try:
        parse_upstream("127.0.0.1:4533")
        check("upstream port 4533 is refused", False)
    except argparse.ArgumentTypeError:
        check("upstream port 4533 is refused", True)
    check("another upstream port is accepted", parse_upstream("127.0.0.1:4601") == ("127.0.0.1", 4601))
    st, _, b = get("/__fault", "POST", {}, "not json", port=cport)
    check("control POST rejects bad JSON", st == 400)
    st, _, b = get("/__fault", "POST", {}, json.dumps([{"match": "("}]), port=cport)
    check("control POST rejects bad regex", st == 400)

    # delay
    check("control POST ok", setrules([{"delay_ms": 600}]) == 200)
    got = json.loads(get("/__fault", port=cport)[2])
    check("control GET returns the rules", got == {"source": "control", "rules": [{"delay_ms": 600}], "upstream": up}, str(got))
    t0 = time.time()
    st, _, _ = get("/rest/ping.view?%s" % creds)
    dt = time.time() - t0
    check("delay_ms delays then forwards", st == 200 and dt >= 0.55, "%.2fs" % dt)

    # status, with match precedence (first matching rule wins)
    setrules([{"match": "^getAlbum$", "status": 503}, {"match": "", "status": 401}])
    st, _, b = get("/rest/getAlbum.view?%s" % creds)
    check("status injected by first matching rule", st == 503 and b, str(st))
    st, _, b = get("/rest/ping.view?%s" % creds)
    check("non-matching endpoint falls to next rule", st == 401, str(st))
    setrules([{"match": "^getAlbum$", "status": 503}])
    st, _, _ = get("/rest/ping.view?%s" % creds)
    check("endpoint without a matching rule passes through", st == 200)

    # stall
    setrules([{"match": "^getAlbum$", "stall": True}])
    t0 = time.time()
    timed_out = False
    try:
        get("/rest/getAlbum.view?%s" % creds, timeout=1.0)
    except (socket.timeout, OSError):
        timed_out = True
    check("stall never answers (client times out)", timed_out and time.time() - t0 >= 0.9)
    st, _, _ = get("/rest/ping.view?%s" % creds)
    check("other endpoints still answer during a stall rule", st == 200)

    # subsonic_error
    setrules([{"match": "^ping$", "subsonic_error": 40}])
    st, h, b = get("/rest/ping.view?%s&f=json" % creds)
    j = json.loads(b.decode("utf-8")) if b else {}
    check("subsonic_error JSON", st == 200 and j.get("subsonic-response", {}).get("status") == "failed"
          and j["subsonic-response"]["error"]["code"] == 40 and j["subsonic-response"]["version"] == "1.16.1", str(b))
    st, h, b = get("/rest/ping.view?%s" % creds)
    check("subsonic_error XML when f is absent", st == 200 and b'status="failed"' in b and b'<error code="40"' in b
          and b'xmlns="http://subsonic.org/restapi"' in b and b'version="1.16.1"' in b, str(b))
    st, h, b = get("/rest/ping.view?%s&f=xml" % creds)
    check("subsonic_error XML when f=xml", b'<error code="40"' in b)

    # redirect
    setrules([{"match": "^getCoverArt$", "redirect": 302}])
    st, h, b = get("/rest/getCoverArt.view?id=7", headers={"Host": "10.0.2.2:4533"})
    check("redirect to the same origin and path", st == 302 and h.get("location") == "http://10.0.2.2:4533/rest/getCoverArt.view?id=7",
          "%s %s" % (st, h.get("location")))

    # file rules and precedence
    import tempfile
    d = tempfile.mkdtemp()
    rf = os.path.join(d, "rules.json")
    with open(rf, "w") as f:
        json.dump([{"match": "^ping$", "status": 500}], f)
    p2, c2 = make_servers(0, 0, (LOOPBACK, fake.server_address[1]), rf)
    for s in (p2, c2):
        threading.Thread(target=s.serve_forever, daemon=True).start()
    st, _, _ = get("/rest/ping.view", port=p2.server_address[1])
    check("--rules file applies", st == 500)
    get("/__fault", "POST", {}, "[]", port=c2.server_address[1])
    st, _, _ = get("/rest/ping.view", port=p2.server_address[1])
    check("control rules (even empty) win over the file", st == 200)
    get("/__fault", "DELETE", port=c2.server_address[1])
    st, _, _ = get("/rest/ping.view", port=p2.server_address[1])
    check("DELETE falls back to the file", st == 500)
    for s in (p2, c2):
        s.shutdown()
        s.server_close()
    try:
        os.remove(rf)
        os.rmdir(d)
    except OSError:
        pass

    # DELETE
    st, _, _ = get("/__fault", "DELETE", port=cport)
    check("control DELETE", st == 200 and json.loads(get("/__fault", port=cport)[2])["rules"] == [])
    st, _, _ = get("/rest/ping.view?%s" % creds)
    check("pass-through again after DELETE", st == 200)

    # log never has credentials
    blob = "\n".join(lines)
    leaks = [k for k in ("u=", "t=", "s=", "p=", "apiKey=", "alice", "tok123", "salt456", "secretpw", "key789", "?") if k in blob]
    check("log has no query strings or credentials", not leaks and "ping" in blob and "STALL" in blob
          and "injected 503" in blob and "+600ms" in blob, "found %s" % leaks)

    # bind failure is detected, not silent
    try:
        make_servers(pport, 0, (LOOPBACK, 1), None)
        check("bind failure raises", False)
    except OSError:
        check("bind failure raises", True)

    for s in (proxy, control, fake):
        s.shutdown()
        s.server_close()
    failed = [n for n, ok in results if not ok]
    print("self-test: %d checks, %d failed" % (len(results), len(failed)))
    return 1 if failed else 0


def main():
    ap = argparse.ArgumentParser(description="Loopback fault-injection proxy for Subsonic servers (see the module docstring).")
    ap.add_argument("--upstream", type=parse_upstream, help="host:port of the test server (required; port 4533 is refused)")
    ap.add_argument("--listen-port", type=int, default=4599)
    ap.add_argument("--control-port", type=int, default=4598)
    ap.add_argument("--rules", help="JSON rules file, re-read on every request")
    ap.add_argument("--self-test", action="store_true", help="run against an in-process fake upstream and exit")
    a = ap.parse_args()
    if a.self_test:
        return _self_test()
    if a.upstream is None:
        ap.error("--upstream is required (host:port of the test server; there is no default)")
    try:
        proxy, control = make_servers(a.listen_port, a.control_port, a.upstream, a.rules)
    except OSError as e:
        sys.stderr.write("error: cannot bind %s ports %d / %d: %s (is another faultproxy running?)\n"
                         % (LOOPBACK, a.listen_port, a.control_port, e))
        return 1
    threading.Thread(target=control.serve_forever, daemon=True).start()
    log("faultproxy on %s:%d -> %s:%d, control on %s:%d" % (LOOPBACK, a.listen_port, a.upstream[0],
                                                          a.upstream[1], LOOPBACK, a.control_port))
    try:
        proxy.serve_forever()
    except KeyboardInterrupt:
        pass
    return 0


if __name__ == "__main__":
    sys.exit(main())
