#!/usr/bin/env python3
"""Serve the remote web app on port 8080 with caching disabled, so phones always get the latest page."""

import http.server
import os
import socketserver

PORT = 8080


class NoCacheHandler(http.server.SimpleHTTPRequestHandler):
    def end_headers(self):
        self.send_header('Cache-Control', 'no-store, must-revalidate')
        self.send_header('Expires', '0')
        super().end_headers()


class Server(socketserver.ThreadingMixIn, http.server.HTTPServer):
    daemon_threads = True
    allow_reuse_address = True


if __name__ == '__main__':
    os.chdir(os.path.dirname(os.path.abspath(__file__)))
    with Server(('0.0.0.0', PORT), NoCacheHandler) as httpd:
        print(f'Remote web app: http://localhost:{PORT}/smart-remote-updated.html')
        httpd.serve_forever()
