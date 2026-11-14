"""Errors raised by the TV client."""


class TVError(Exception):
    """A TV command failed: the TV refused it, didn't answer, or isn't reachable."""


class TVTimeout(TVError):
    """The TV didn't answer a request in time. The connection itself is still usable."""
