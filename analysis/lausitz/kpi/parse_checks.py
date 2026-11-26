# -*- coding: utf-8 -*-
"""Schema assertions for the KPI readers (code-hygiene wave, handover point 3).

A reader that looks a column or attribute up with a default (`dict.get`, `getattr(..., "")`,
`attr_float(..., default=0.0)`) turns a missing column into None/0/"" without a trace, and the
KPI built on it is wrong rather than absent. The readers check the columns they depend on once
per file and raise MissingColumnError, which names the column and the file.

MissingColumnError is a defect in the INPUT, not a degraded optional layer: build_kpis lets it
through its catch-all degrade blocks so the build aborts instead of printing a skip note.
"""


class MissingColumnError(ValueError):
    """A required column/attribute is absent from an input file."""

    def __init__(self, column, source, kind="column"):
        self.column = column
        self.source = str(source)
        super().__init__("missing required {} '{}' in {}".format(kind, column, self.source))


def require_columns(columns, required, source, kind="column"):
    """Raise MissingColumnError for the first name in `required` absent from `columns`."""
    present = set(columns)
    for name in required:
        if name not in present:
            raise MissingColumnError(name, source, kind)


def require_attr(attrib, name, source, kind="attribute"):
    """attrib[name] (an XML attribute dict) or MissingColumnError."""
    value = attrib.get(name)
    if value is None:
        raise MissingColumnError(name, source, kind)
    return value
