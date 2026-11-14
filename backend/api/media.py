"""Apps, inputs, icons and YouTube links."""

from flask import Blueprint
from werkzeug.exceptions import BadRequest

from ..extensions import tv
from ..services.youtube import parse_video_id
from .responses import body, ok, require

bp = Blueprint('media', __name__, url_prefix='/api/tv')


@bp.get('/apps')
def apps():
    """Installed apps plus the app currently on screen."""
    return ok(apps=tv.list_apps(), foreground=tv.foreground_app())


@bp.post('/apps/launch')
def launch():
    """{"id": "netflix"}"""
    app_id = require(body(), 'id')
    tv.launch(app_id)
    return ok(id=app_id)


@bp.post('/youtube')
def youtube():
    """{"url": "https://youtu.be/..."}: opens the video in the TV's YouTube app."""
    video_id = parse_video_id(body().get('url'))
    if not video_id:
        raise BadRequest("That doesn't look like a YouTube video link")
    tv.play_youtube(video_id)
    return ok(videoId=video_id)


@bp.get('/inputs')
def inputs():
    """External inputs (HDMI 1, AV, ...) plus the app currently on screen."""
    return ok(inputs=tv.list_inputs(), foreground=tv.foreground_app())


@bp.post('/inputs/switch')
def switch_input():
    """{"id": "HDMI_1"}"""
    input_id = require(body(), 'id')
    tv.switch_input(input_id)
    return ok(id=input_id)


@bp.get('/icon/<path:item_id>')
def icon(item_id):
    """App or input icon, proxied from the TV."""
    data, content_type = tv.fetch_icon(item_id)
    return data, 200, {'Content-Type': content_type, 'Cache-Control': 'public, max-age=86400'}
