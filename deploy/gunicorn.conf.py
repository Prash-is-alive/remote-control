"""gunicorn settings for the production service (see deploy/service.sh)."""

import os
import subprocess
import threading
import time

# Same ports as development: 8080 for the web app (the address phones use), 8000 for the API.
bind = [
    f"0.0.0.0:{os.environ.get('FRONTEND_PORT', '8080')}",
    f"0.0.0.0:{os.environ.get('BACKEND_PORT', '8000')}",
]

# One worker: the TV connection and the live status are shared state in this process.
# Threads serve requests; each open remote holds one for its WebSocket.
workers = 1
worker_class = 'gthread'
threads = 64

timeout = 120          # pairing waits up to 60 s for "Allow" on the TV
graceful_timeout = 5
keepalive = 5

accesslog = None       # every touchpad move would be a line; the app logs what matters
errorlog = '-'
loglevel = 'info'
proc_name = 'tv-remote'


def when_ready(server):
    """Keep the Mac from idle sleeping while the service runs; caffeinate -w exits with this process."""
    if os.path.exists('/usr/bin/caffeinate'):
        subprocess.Popen(['/usr/bin/caffeinate', '-i', '-s', '-w', str(os.getpid())])
        server.log.info("Holding a sleep assertion while running")


def post_worker_init(worker):
    """Exit if the master dies abruptly. Open WebSocket threads would otherwise keep an orphaned worker
    alive, still holding the listening ports alongside the replacement that launchd starts."""
    def watch():
        while True:
            if os.getppid() != worker.ppid:
                os._exit(1)
            time.sleep(2)

    threading.Thread(target=watch, daemon=True, name='parent-watchdog').start()
