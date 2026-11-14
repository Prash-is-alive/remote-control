"""HTTP + WebSocket API. Every route lives under /api; errors are always JSON."""

from flask import jsonify
from werkzeug.exceptions import HTTPException

from ..tv import TVError
from . import live, media, remote, system  # noqa: F401  (live registers the websocket route)

BLUEPRINTS = (system.bp, remote.bp, media.bp)


def register_api(app):
    for bp in BLUEPRINTS:
        app.register_blueprint(bp)

    @app.errorhandler(TVError)
    def tv_error(e):
        return jsonify(status='error', message=str(e) or 'TV command failed'), 502

    @app.errorhandler(HTTPException)
    def http_error(e):
        return jsonify(status='error', message=e.description), e.code
