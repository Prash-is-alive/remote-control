"""Extract a YouTube video id from whatever the user pasted."""

import re
from urllib.parse import parse_qs, urlparse

VIDEO_ID = re.compile(r'^[A-Za-z0-9_-]{11}$')
URL_IN_TEXT = re.compile(r'(?:https?://)?(?:[\w-]+\.)*(?:youtube\.com|youtu\.be|youtube-nocookie\.com)/\S*', re.I)
PATH_PREFIXES = {'shorts', 'embed', 'live', 'v', 'e'}


def parse_video_id(text):
    """Return the 11-character video id, or None.

    Accepts a bare id, any youtube.com / youtu.be / m. / music. / shorts / live / embed link,
    and text that merely contains a link (like what the share sheet copies).
    """
    text = (text or '').strip()
    if VIDEO_ID.match(text):
        return text

    match = URL_IN_TEXT.search(text)
    if not match:
        return None
    url = match.group(0)
    if '://' not in url:
        url = 'https://' + url
    parsed = urlparse(url)
    host = (parsed.hostname or '').lower()

    candidate = None
    if host == 'youtu.be' or host.endswith('.youtu.be'):
        candidate = parsed.path.strip('/').split('/')[0]
    else:
        query = parse_qs(parsed.query)
        if query.get('v'):
            candidate = query['v'][0]
        else:
            parts = [p for p in parsed.path.split('/') if p]
            if len(parts) >= 2 and parts[0].lower() in PATH_PREFIXES:
                candidate = parts[1]

    return candidate if candidate and VIDEO_ID.match(candidate) else None
