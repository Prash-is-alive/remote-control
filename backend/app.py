"""Flask application factory."""

import logging

from flask import Flask
from flask_cors import CORS

from .routes import api, sock


def create_app():
    logging.basicConfig(level=logging.INFO)
    app = Flask(__name__)
    CORS(app, resources={r"/api/*": {"origins": "*"}})  # the web app is served from another port
    app.register_blueprint(api)
    sock.init_app(app)
    return app
