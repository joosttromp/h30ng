#!/usr/bin/env python3
"""Client for the H30NG API (docs/API.md). Python 3, no extra packages.
  api.py [--url http://127.0.0.1:8030] [--key-file FILE] get /radio
  api.py post /radio/power mw=25 confirm_not_in_flight=true
  api.py put file.zip                 send a file for a later request
  api.py stream /channels/stream      until Ctrl-C (or --count N)
  api.py shot screen.png              screenshot
USB: first  adb forward tcp:8030 tcp:8030 . Values: numbers, true/false and text are recognised; name:=<json> gives exact JSON.
The key: --key-file, or the environment variable H30NG_KEY_FILE. It is never printed."""
import argparse, json, os, sys, time, urllib.request, urllib.error, urllib.parse

class Api:
    def __init__(self, url, key): self.url, self.key = url.rstrip('/') + '/api/v1', key
    def raw(self, method, path, body=None, timeout=620, headers=()):
        r = urllib.request.Request(self.url + path, data=body, method=method, headers={'Authorization': 'Bearer ' + self.key, **dict(headers)})
        return urllib.request.build_opener(urllib.request.ProxyHandler({})).open(r, timeout=timeout)
    def call(self, method, path, body=None):
        """Returns (HTTP status, answer)."""
        try:
            with self.raw(method, path, None if body is None else json.dumps(body).encode()) as f: return f.status, json.load(f)
        except urllib.error.HTTPError as e: return e.code, json.loads(e.read() or b'{}')
    def get(self, path): return self.call('GET', path)
    def post(self, path, **v):
        """Follows a long change until it has ended."""
        s, o = self.call('POST', path, v)
        while s == 202:
            print(f"  {o.get('message', o['state'])} {o.get('progress', '')}", file=sys.stderr); time.sleep(2)
            _, o = self.get('/jobs/' + o['job'])
            if o['state'] not in ('running', 'waiting'): s = 200 if o['ok'] else 500
        return s, o
    def put(self, file, name=None):
        n = name or os.path.basename(file)
        with open(file, 'rb') as f:
            with self.raw('PUT', '/files/' + urllib.parse.quote(n), f, headers={'Content-Length': str(os.path.getsize(file))}.items()) as r: return json.load(r)
    def stream(self, path):
        with self.raw('GET', path, timeout=30) as f:
            for l in f:
                if l.startswith(b'data: '): yield json.loads(l[6:])

def value(s):
    try: return json.loads(s)
    except ValueError: return s

def main():
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument('--url', default=os.environ.get('H30NG_URL', 'http://127.0.0.1:8030')); p.add_argument('--key-file', default=os.environ.get('H30NG_KEY_FILE'))
    p.add_argument('--count', type=int, default=0); p.add_argument('what', choices=['get', 'post', 'put', 'delete', 'stream', 'shot']); p.add_argument('path'); p.add_argument('values', nargs='*')
    a = p.parse_args()
    if not a.key_file: p.error('--key-file or H30NG_KEY_FILE is required')
    api = Api(a.url, open(os.path.expanduser(a.key_file)).read().strip()); s = 200
    try:
        if a.what == 'get': s, o = api.get(a.path)
        elif a.what == 'delete': s, o = api.call('DELETE', a.path)
        elif a.what == 'post':
            v = {}
            for x in a.values:
                if ':=' in x: k, y = x.split(':=', 1); v[k] = json.loads(y)
                else: k, y = x.split('=', 1); v[k] = value(y)
            s, o = api.post(a.path, **v)
        elif a.what == 'put': o = api.put(a.path)
        elif a.what == 'shot':
            with api.raw('GET', '/ui/screenshot') as r, open(a.path, 'wb') as f: f.write(r.read())
            return 0
        else:
            for i, o in enumerate(api.stream(a.path), 1):
                print(json.dumps(o, ensure_ascii=False), flush=True)
                if a.count and i >= a.count: break
            return 0
    except urllib.error.HTTPError as e: s, o = e.code, json.loads(e.read() or b'{}')
    except (urllib.error.URLError, ConnectionError) as e: print(f'No connection: {e}', file=sys.stderr); return 2
    except KeyboardInterrupt: return 0
    print(json.dumps(o, indent=2, ensure_ascii=False)); return 0 if s < 300 else 1

if __name__ == '__main__': sys.exit(main())
