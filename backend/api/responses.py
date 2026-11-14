"""Small helpers shared by the API modules."""

from flask import jsonify, request
from werkzeug.exceptions import BadRequest


def ok(**extra):
    return jsonify({'status': 'success', **extra})


def body():
    """The JSON request body as a dict (empty if missing or invalid)."""
    data = request.get_json(silent=True)
    return data if isinstance(data, dict) else {}


def require(data, key, kind=str):
    value = data.get(key)
    if value is None or value == '':
        raise BadRequest(f'Missing "{key}"')
    try:
        return kind(value)
    except (TypeError, ValueError):
        raise BadRequest(f'Invalid "{key}"')


def clamp(value, low, high):
    return max(low, min(high, int(value)))
