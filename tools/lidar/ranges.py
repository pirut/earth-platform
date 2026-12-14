# SPDX-License-Identifier: LGPL-3.0-only
"""LGPL-3.0-only. Bounded, content-pinned byte ranges for the offline 3DEP probe.

The loopback bridge lets GDAL decode only requested TIFF blocks, while all actual
source traffic passes through one byte budget. It is never part of the game.
"""
import hashlib
import re
import threading
import multiprocessing
import urllib.request
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from contextlib import contextmanager


def digest(data):
    return hashlib.sha256(data).hexdigest()


class RangeError(IOError):
    pass


class Ranges:
    def __init__(self, url, limit=8 * 1024 * 1024, pins=None):
        if not url.startswith('https://prd-tnm.s3.amazonaws.com/StagedProducts/Elevation/'):
            raise ValueError('Only anonymous USGS staged elevation sources are allowed')
        self.url, self.limit, self.pins = url, limit, pins
        self.bytes = 0
        self.requests = []
        self.error = None
        self.lock = threading.Lock()
        self.size = None

    def get(self, start, end):
        with self.lock:
            if start < 0 or end < start or end - start + 1 > self.limit - self.bytes:
                raise RangeError('Cold-read byte budget exceeded')
            key = f'{start}-{end}'
            if self.pins is not None and key not in self.pins:
                raise RangeError('Unpinned range: ' + key)
            request = urllib.request.Request(self.url, headers={
                'Range': 'bytes=' + key, 'Accept-Encoding': 'identity',
                'User-Agent': 'EarthPlatform-offline-3dep-research/1'})
            with urllib.request.urlopen(request, timeout=20) as response:
                match = re.fullmatch(r'bytes (\d+)-(\d+)/(\d+)', response.headers.get('Content-Range', ''))
                if response.status != 206 or not match:
                    raise RangeError('Server must honor exact byte ranges with HTTP 206')
                a, b, size = map(int, match.groups())
                if (a, b) != (start, end) or b >= size:
                    raise RangeError('Wrong Content-Range')
                if self.size is not None and self.size != size:
                    raise RangeError('Object size changed during read')
                self.size = size
                # Never read an unbounded body, even from a broken server.
                body = response.read(end - start + 2)
                self.bytes += len(body)
                if len(body) != end - start + 1:
                    raise RangeError('Truncated or oversized range')
                sha = digest(body)
                if self.pins is not None and sha != self.pins[key]:
                    raise RangeError('Source bytes changed: ' + key)
                self.requests.append({'range': key, 'sha256': sha, 'bytes': len(body)})
                return body

    def head(self):
        # HEAD has no body; it cannot supply identity. The range SHA-256 pins do.
        with urllib.request.urlopen(urllib.request.Request(self.url, method='HEAD'), timeout=20) as response:
            size = int(response.headers['Content-Length'])
            if self.size is not None and self.size != size:
                raise RangeError('Object size changed')
            self.size = size
            return size

    @contextmanager
    def bridge(self):
        # Rasterio retains the GIL while scanning some TIFF mask directories.
        # A Python HTTP thread in the same interpreter deadlocks on those calls.
        # Spawn a separate interpreter; do not fork an initialized GDAL runtime.
        context = multiprocessing.get_context('spawn')
        parent, child = context.Pipe()
        stop = context.Event()
        process = context.Process(target=_serve, args=(self.url, self.limit, self.pins, child, stop), daemon=True)
        process.start()
        child.close()
        try:
            if not parent.poll(10):
                raise RangeError('Range bridge failed to start')
            yield parent.recv()
        finally:
            stop.set()
            process.join(25)
            if process.is_alive():
                process.terminate()
                process.join(5)
                self.error = RangeError('Range bridge did not shut down')
            if parent.poll():
                state = parent.recv()
                self.bytes, self.requests, self.size = state['bytes'], state['requests'], state['size']
                if state['error']:
                    self.error = RangeError(state['error'])
            parent.close()
            if self.error:
                raise self.error


def _serve(url, limit, pins, connection, stop):
    source = Ranges(url, limit, pins)

    class Handler(BaseHTTPRequestHandler):
        protocol_version = 'HTTP/1.0'

        def log_message(self, *_):
            pass

        def do_HEAD(self):
            try:
                if self.path != '/source.tif':
                    raise RangeError('Unregistered source')
                size = source.head()
                self.send_response(200)
                self.send_header('Content-Length', str(size))
                self.send_header('Accept-Ranges', 'bytes')
                self.end_headers()
            except Exception as exc:
                source.error = exc
                self.send_error(502, 'Source HEAD failed')

        def do_GET(self):
            try:
                if self.path != '/source.tif':
                    raise RangeError('Only the registered TIFF is available')
                match = re.fullmatch(r'bytes=(\d+)-(\d+)', self.headers.get('Range', ''))
                if not match:
                    raise RangeError('Full downloads and multipart ranges forbidden')
                start, end = map(int, match.groups())
                body = source.get(start, end)
                self.send_response(206)
                self.send_header('Content-Range', f'bytes {start}-{end}/{source.size}')
                self.send_header('Content-Length', str(len(body)))
                self.send_header('Content-Type', 'image/tiff')
                self.end_headers()
                self.wfile.write(body)
            except Exception as exc:
                source.error = exc
                self.send_error(502, 'Bounded range failed')

    server = ThreadingHTTPServer(('127.0.0.1', 0), Handler)
    server.timeout = .2
    server.daemon_threads = True
    connection.send(f'/vsicurl/http://127.0.0.1:{server.server_port}/source.tif')
    try:
        while not stop.is_set():
            server.handle_request()
    finally:
        # Requests have finished before GDAL closes and the parent sets stop.
        server.server_close()
        connection.send(dict(bytes=source.bytes, requests=source.requests, size=source.size,
                             error=str(source.error) if source.error else None))
        connection.close()
