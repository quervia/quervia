"""The steps of a release: download and check the public sources, build what the services plan with, probe it on a stack of
its own and switch the live stack over. data_release.py is the command line."""


class Rejected(Exception):
    """This release must not become active; the message says why."""
