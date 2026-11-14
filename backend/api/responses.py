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
    """data[key] converted with `kind`; 400 Bad Request if it is missing or invalid."""
    value = data.get(key)
    if value is None or value == '':
        raise BadRequest(f'Missing "{key}"')
    try:
        return kind(value)
    except (TypeError, ValueError) as e:
        raise BadRequest(f'Invalid "{key}"') from e


def clamp(value, low, high):
    return max(low, min(high, int(value)))
