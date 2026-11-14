"""Run the backend: python -m backend"""

import logging
import os

from . import config
from .app import create_app
from .extensions import status_hub

app = create_app()

if __name__ == '__main__':
    # With the debug reloader this module runs in two processes; only the one serving
    # requests (WERKZEUG_RUN_MAIN) should hold the TV connection.
    if not config.DEBUG or os.environ.get('WERKZEUG_RUN_MAIN') == 'true':
        logging.getLogger(__name__).info("Smart Remote backend · TV wss://%s:%s", config.TV_IP, config.TV_PORT)
        status_hub.start()
    app.run(host=config.BACKEND_HOST, port=config.BACKEND_PORT, debug=config.DEBUG, threaded=True)
