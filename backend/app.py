"""Flask application factory."""

import logging

from flask import Flask
from flask_cors import CORS

from .api import register_api
from .extensions import sock


def create_app():
    logging.basicConfig(level=logging.INFO, format='%(asctime)s %(levelname)s %(name)s: %(message)s')
    app = Flask(__name__)
    CORS(app, resources={r"/api/*": {"origins": "*"}})  # the web app is served from another port
    register_api(app)
    sock.init_app(app)
    return app
