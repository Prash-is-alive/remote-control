#!/usr/bin/env python3
"""Serve the web app (frontend/) on port 8080 with caching disabled, so phones always get the latest page."""

import functools
import http.server
import os
import socketserver

PORT = int(os.environ.get('FRONTEND_PORT', 8080))
FRONTEND_DIR = os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))), 'frontend')


class NoCacheHandler(http.server.SimpleHTTPRequestHandler):
    def end_headers(self):
        self.send_header('Cache-Control', 'no-store, must-revalidate')
        self.send_header('Expires', '0')
        super().end_headers()


class Server(socketserver.ThreadingMixIn, http.server.HTTPServer):
    daemon_threads = True
    allow_reuse_address = True
    request_queue_size = 64  # the page loads ~20 JS modules at once; the default backlog of 5 drops some


if __name__ == '__main__':
    handler = functools.partial(NoCacheHandler, directory=FRONTEND_DIR)
    with Server(('0.0.0.0', PORT), handler) as httpd:
        print(f'Web app: http://localhost:{PORT}/')
        httpd.serve_forever()
