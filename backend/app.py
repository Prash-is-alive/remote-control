"""Flask application factory."""

import logging
import logging.handlers
import os

from flask import Blueprint, Flask, send_from_directory
from flask_cors import CORS

from . import config
from .api import register_api
from .extensions import sock

LOG_FORMAT = '%(asctime)s %(levelname)s %(name)s: %(message)s'


def configure_logging():
    handlers = [logging.StreamHandler()]
    if config.LOG_FILE:
        os.makedirs(os.path.dirname(config.LOG_FILE), exist_ok=True)
        handlers = [logging.handlers.RotatingFileHandler(config.LOG_FILE, maxBytes=1_000_000, backupCount=3)]
    logging.basicConfig(level=logging.INFO, format=LOG_FORMAT, handlers=handlers, force=True)


def frontend_blueprint(directory):
    """Serve the web app's static files. No caching, so phones always get the current version."""
    bp = Blueprint('frontend', __name__)

    @bp.get('/', defaults={'path': 'index.html'})
    @bp.get('/<path:path>')
    def static_file(path):
        response = send_from_directory(directory, path)
        response.headers['Cache-Control'] = 'no-store, must-revalidate'
        return response

    return bp


def create_app(serve_frontend=False):
    configure_logging()
    app = Flask(__name__)
    CORS(app, resources={r"/api/*": {"origins": "*"}})  # the page is served from another port
    register_api(app)
    if serve_frontend:
        app.register_blueprint(frontend_blueprint(config.FRONTEND_DIR))
    sock.init_app(app)
    return app
