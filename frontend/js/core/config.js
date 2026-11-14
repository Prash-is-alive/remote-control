// The backend runs on the same machine that serves this page, on port 8000.
// Using the page's own hostname makes it work from a phone (http://<mac-ip>:8080/).
const HOST = location.hostname || 'localhost';

export const API_BASE = `http://${HOST}:8000/api`;
export const WS_URL = `ws://${HOST}:8000/api/tv/ws`;
