#!/usr/bin/env python3
"""Give the guest's network namespace the machine's HTTPS proxy, for tests whose mods need the internet (Essential's
own download and services, AutoModpack's Modrinth lookups), and logs each CONNECT line (the host:port the guest asked for). It forwards TCP from LISTEN_HOST:PORT (the host's LAN
address, which the guest can reach) to 127.0.0.1:PORT (the proxy, which listens on loopback only). It adds no
policy and removes none: every request still goes through the same proxy. Run it only for the length of a test.

    python3 egress-bridge.py [--listen 10.99.0.1] [--port N]     (default N: the port in $HTTPS_PROXY)
Standard library only.
"""
import argparse, os, re, socket, threading


def pipe(a, b):
    try:
        while True:
            d = a.recv(65536)
            if not d:
                break
            b.sendall(d)
    except OSError:
        pass
    finally:
        for s in (a, b):
            try:
                s.shutdown(socket.SHUT_RDWR)
            except OSError:
                pass


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--listen", default="10.99.0.1")
    m = re.search(r":(\d+)/?$", os.environ.get("HTTPS_PROXY", "") or os.environ.get("https_proxy", ""))
    ap.add_argument("--port", type=int, default=int(m.group(1)) if m else 0)
    a = ap.parse_args()
    if not a.port:
        raise SystemExit("no proxy port: set HTTPS_PROXY or pass --port")
    srv = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
    srv.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
    srv.bind((a.listen, a.port))
    srv.listen(64)
    print(f"egress-bridge: {a.listen}:{a.port} -> 127.0.0.1:{a.port}", flush=True)
    while True:
        c, _ = srv.accept()
        try:
            u = socket.create_connection(("127.0.0.1", a.port))
        except OSError:
            c.close()
            continue
        try:   # log where the guest goes (the CONNECT line names the host; nothing else is read or kept)
            c.settimeout(10)
            first = c.recv(65536)
            c.settimeout(None)
        except OSError:
            first = b""
        line = first.split(b"\r\n", 1)[0].decode("latin-1", "replace")
        print(f"egress-bridge: {line[:200] if line.startswith('CONNECT ') else '(not a CONNECT)'}", flush=True)
        if first:
            u.sendall(first)
        threading.Thread(target=pipe, args=(c, u), daemon=True).start()
        threading.Thread(target=pipe, args=(u, c), daemon=True).start()


if __name__ == "__main__":
    main()
