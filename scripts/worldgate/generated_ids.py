"""Map fresh entity identities across two matched, pre-dispatch generation fixtures."""
import json
import sqlite3


def entities(entity, path=()):
    yield path, entity
    passengers = entity.get("Passengers", [9, [10, []]])
    if passengers[0] != 9 or passengers[1][0] not in (0, 10):
        raise ValueError("invalid Passengers list")
    for index, child in enumerate(passengers[1][1]):
        yield from entities(child, path + (index,))


def identity(tag):
    if tag and tag[0] == 11 and len(tag[1]) == 4:
        return tuple(tag[1])
    return None


def definitions(path, metadata):
    db = sqlite3.connect(path.resolve().as_uri() + "?mode=ro", uri=True)
    result = {}
    seen = set()
    try:
        meta = json.loads(db.execute("select value from metadata").fetchone()[0])
        if meta != dict(metadata, phase="before-dispatch"):
            raise ValueError("UUID sources must be pre-dispatch captures of the same seed and pin")
        for cube, xyz, slot, value in db.execute(
                "select cube,xyz,slot,value from records where category='entities'"):
            for passenger, entity in entities(json.loads(value)):
                uid = identity(entity.get("UUID"))
                if uid is None:
                    continue
                if uid in seen:
                    raise ValueError(f"duplicate generated UUID {uid} in {path}")
                seen.add(uid)
                entity_type = entity["id"]
                if entity_type[0] != 8:
                    raise ValueError("invalid generated entity type")
                result[cube, xyz, slot, passenger, entity_type[1]] = uid
    finally:
        db.close()
    return result


def bijection(old, new, metadata):
    left, right = definitions(old, metadata), definitions(new, metadata)
    return {left[k]: right[k] for k in left.keys() & right.keys()}


def translate(entity, mapping):
    """Translate only Minecraft's named entity identity/reference fields, in place."""
    def replace(tag):
        uid = identity(tag)
        if uid in mapping:
            tag[1] = list(mapping[uid])

    for _, node in entities(entity):
        for key in ("UUID", "Owner", "LoveCause", "AngryAt", "Thrower", "HurtBy", "Target"):
            if key in node:
                replace(node[key])
        leash = node.get("Leash") or node.get("leash")
        if leash and leash[0] == 10 and "UUID" in leash[1]:
            replace(leash[1]["UUID"])
        trusted = node.get("Trusted")
        if trusted and trusted[0] == 9 and trusted[1][0] == 11:
            for index, value in enumerate(trusted[1][1]):
                uid = tuple(value)
                if uid in mapping:
                    trusted[1][1][index] = list(mapping[uid])
    return entity


def opaque_references(tag, changed, strings, path=()):
    """Refuse to certify an unrecognized occurrence of a remapped identity."""
    kind, value = tag
    if kind == 11 and len(value) == 4 and tuple(value) in changed:
        yield path
    elif kind == 8 and value.lower() in strings:
        yield path
    elif kind == 10:
        for key, child in value.items():
            yield from opaque_references(child, changed, strings, (*path, key))
    elif kind == 9:
        element_kind, children = value
        for i, child in enumerate(children):
            yield from opaque_references((element_kind, child), changed, strings, (*path, i))
