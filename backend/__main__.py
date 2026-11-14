"""Run the backend: python -m backend"""

import logging

from . import config
from .app import create_app

app = create_app()

if __name__ == '__main__':
    logging.getLogger(__name__).info("Smart Remote backend · TV wss://%s:%s", config.TV_IP, config.TV_PORT)
    # The TV is not contacted at startup: with the debug reloader this module runs twice,
    # which would show two pairing prompts. The web app connects on page load.
    app.run(host=config.BACKEND_HOST, port=config.BACKEND_PORT, debug=config.DEBUG, threaded=True)
