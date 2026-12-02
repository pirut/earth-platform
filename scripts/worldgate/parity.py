"""D5 attribution rules. The caller joins all three snapshots at the same full key."""
import json
import math
import struct

TREE = {"minecraft:air", *("regions_unexplored:" + name for name in
        ("pine_leaves", "pine_branch", "pine_log", "larch_leaves", "larch_branch", "larch_log"))}


def entropy(entity):
    """Extract just the two typed random values observed in old drowned entities."""
    amounts = {}
    attributes = entity.get("attributes")
    if attributes and attributes[:1] == [9] and attributes[1][0] == 10:
        for attr in attributes[1][1]:
            name = attr.get("id")
            if name == [8, "minecraft:zombie.spawn_reinforcements"]:
                take_amount(attr, "base", "reinforcements", amounts)
            if name == [8, "minecraft:generic.knockback_resistance"]:
                modifiers = attr.get("modifiers")
                if modifiers and modifiers[0] == 9 and modifiers[1][0] == 10:
                    for modifier in modifiers[1][1]:
                        if (modifier.get("id") == [8, "minecraft:random_spawn_bonus"]
                                and modifier.get("operation") == [8, "add_value"]):
                            take_amount(modifier, "amount", "knockback", amounts)
    return amounts


def take_amount(compound, field, name, amounts):
    tag = compound.get(field)
    if tag and tag[0] == 6:
        number, = struct.unpack(">d", bytes.fromhex(tag[1]))
        if math.isfinite(number):
            amounts[name] = number
            compound[field] = [6, "attributed"]


def attribution_for(category, old, repeat, new):
    if None in (old, repeat, new):
        return None
    if category == "blocks":
        if new == repeat and all(json.loads(value)[0] in TREE for value in (old, new)):
            return "Regions Unexplored pine/larch generation"
    if category not in ("entities", "live_entities"):
        return None
    a, b, c = (json.loads(value) for value in (old, repeat, new))
    if any(v.get("id") != [8, "minecraft:drowned"] for v in (a, b, c)):
        return None
    left, witness, candidate = map(entropy, (a, b, c))
    if a != c or left.keys() != candidate.keys() or left.keys() != witness.keys():
        return None
    # A different draw is admissible only on the same field of the same entity slot,
    # inside the interval actually observed there. A wider interval needs more evidence.
    if all(min(left[k], witness[k]) <= n <= max(left[k], witness[k]) for k, n in candidate.items()):
        return "vanilla drowned spawn attributes"
    return None


class StructureWitnesses:
    """Summarize exact evidence in each placed cube box in comparator key order."""

    def __init__(self, db, bounds):
        import hashlib
        self.natural = {row[0] for row in db.execute("select cube from records where category='untouched' and value='1'")}
        self.bounds = bounds
        self.counts = [dict(ores=0, chests=0, entities=0, block_ticks=0, fluid_ticks=0,
                            carrier_block_ticks=0, carrier_fluid_ticks=0) for _ in bounds]
        self.ore_hashes = [hashlib.sha256() for _ in bounds]

    def observe(self, key, value):
        category, cube, xyz, slot = key
        if category == "blocks":
            if cube not in self.natural or '_ore"' not in value:
                return
            name = json.loads(value)[0]
            if name.startswith("minecraft:") or not name.endswith("_ore"):
                return
            kind, count = "ores", 1
        elif category == "block_entities":
            if json.loads(value).get("id") not in ([8, "minecraft:chest"], [8, "minecraft:trapped_chest"]):
                return
            kind, count = "chests", 1
        elif category in ("entities", "live_entities"):
            from generated_ids import entities
            kind, count = "entities", sum(1 for _ in entities(json.loads(value)))
        elif category in ("block_ticks", "fluid_ticks", "carrier_block_ticks", "carrier_fluid_ticks"):
            kind, count = category, 1
        else:
            return
        pos = json.loads(cube)
        for i, box in enumerate(self.bounds):
            if all(lo <= v <= hi for v, lo, hi in zip(pos, box[::2], box[1::2])):
                self.counts[i][kind] += count
                if kind == "ores":
                    self.ore_hashes[i].update(json.dumps([xyz, value]).encode() + b"\n")

    def report(self):
        return [dict(bounds=box, **counts, orePositionsAndStatesSHA256=h.hexdigest())
                for box, counts, h in zip(self.bounds, self.counts, self.ore_hashes)]
