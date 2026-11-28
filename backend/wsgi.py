"""Production entry point: gunicorn -c deploy/gunicorn.conf.py backend.wsgi:app

Serves the API and the web app from one process. It must run as a single worker: the TV connection
and the live status shared by every open remote live in this process.
"""

from .app import create_app
from .extensions import status_hub

app = create_app(serve_frontend=True)
status_hub.start()
