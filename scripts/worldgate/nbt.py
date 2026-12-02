"""Read-only Java NBT and Anvil decoding for offline comparisons (Python 3.9+)."""
import gzip
import io
import struct
import zlib
from typing import NamedTuple


class Tag(NamedTuple):
    kind: int
    value: object


class Reader:
    def __init__(self, data):
        self.stream = io.BytesIO(data)

    def take(self, size):
        data = self.stream.read(size)
        if len(data) != size:
            raise ValueError("truncated NBT")
        return data

    def number(self, fmt):
        return struct.unpack(">" + fmt, self.take(struct.calcsize(">" + fmt)))[0]

    def string(self):
        # DataInput.readUTF uses modified UTF-8 (including surrogate pairs).
        raw = self.take(self.number("H")).replace(b"\xc0\x80", b"\x00")
        return raw.decode("utf-8", "surrogatepass").encode(
            "utf-16-be", "surrogatepass").decode("utf-16-be", "surrogatepass")

    def count(self):
        count = self.number("i")
        if count < 0:
            raise ValueError("negative NBT length")
        return count

    def tag(self, kind):
        if 1 <= kind <= 4:
            value = self.number("bhiq"[kind - 1])
        elif kind in (5, 6):
            # Preserve signed zero and NaN payloads through JSON.
            value = self.take(4 if kind == 5 else 8).hex()
        elif kind == 8:
            value = self.string()
        elif kind in (7, 11, 12):
            fmt = {7: "b", 11: "i", 12: "q"}[kind]
            count = self.count()
            value = list(struct.unpack(f">{count}{fmt}", self.take(count * struct.calcsize(">" + fmt))))
        elif kind == 9:
            subtype = self.number("B")
            value = (subtype, [self.tag(subtype).value for _ in range(self.count())])
        elif kind == 10:
            value = {}
            while child := self.number("B"):
                key = self.string()
                if key in value:
                    raise ValueError(f"duplicate NBT key {key!r}")
                value[key] = self.tag(child)
        else:
            raise ValueError(f"unknown NBT type {kind}")
        return Tag(kind, value)


def parse(data):
    reader = Reader(data)
    if reader.number("B") != 10:
        raise ValueError("expected compound root")
    reader.string()
    root = reader.tag(10)
    if reader.stream.read(1):
        raise ValueError("trailing NBT bytes")
    return root.value


def field(compound, name, kind):
    tag = compound[name]
    if tag.kind != kind:
        raise ValueError(f"{name}: expected type {kind}, found {tag.kind}")
    return tag.value


def items(compound, name, kind):
    subtype, entries = field(compound, name, 9)
    if subtype != kind and (entries or subtype != 0):
        raise ValueError(f"{name}: expected list of {kind}, found {subtype}")
    return entries


def lz4_blocks(data):
    """Minecraft uses lz4-java's block stream with a seeded XXHash32."""
    import lz4.block
    import xxhash

    stream = io.BytesIO(data)
    output = bytearray()
    while stream.read(8) == b"LZ4Block":
        token, compressed, size, checksum = struct.unpack("<BIII", stream.read(13))
        if compressed == size == checksum == 0:
            if stream.read(1):
                raise ValueError("trailing LZ4 data")
            return bytes(output)
        if not 0 < size <= 1 << (10 + (token & 15)):
            raise ValueError("invalid LZ4 block length")
        payload = stream.read(compressed)
        if len(payload) != compressed:
            raise ValueError("truncated LZ4 payload")
        if token >> 4 == 2:
            payload = lz4.block.decompress(payload, uncompressed_size=size)
        elif token >> 4 != 1:
            raise ValueError("unknown LZ4 method")
        if len(payload) != size or xxhash.xxh32(payload, seed=0x9747B28C).intdigest() & 0x0fffffff != checksum:
            raise ValueError("LZ4 checksum or length mismatch")
        output.extend(payload)
    raise ValueError("missing LZ4 stream header")


def chunks(path):
    """Yield Anvil chunks by absolute chunk position, including external streams."""
    _, rx, rz, _ = path.name.split(".")
    with path.open("rb") as stream:
        header = stream.read(8192)
        if not header:
            # RegionFile creates an empty file on first access, before any chunks are saved.
            return
        if len(header) != 8192:
            raise ValueError(f"truncated Anvil header in {path}")
        occupied = {0, 1}
        for i in range(1024):
            entry = int.from_bytes(header[4*i:4*i+4], "big")
            if not entry:
                continue
            start, size = entry >> 8, entry & 255
            sectors = set(range(start, start + size))
            if not size or occupied & sectors:
                raise ValueError(f"invalid allocation at slot {i}")
            occupied.update(sectors)
            stream.seek(start * 4096)
            length, codec = struct.unpack(">IB", stream.read(5))
            if not 1 <= length <= size * 4096 - 4:
                raise ValueError(f"invalid Anvil length at slot {i}")
            x, z = int(rx) * 32 + i % 32, int(rz) * 32 + i // 32
            if codec & 128:
                data = path.with_name(f"c.{x}.{z}.mcc").read_bytes()
            else:
                data = stream.read(length - 1)
                if len(data) != length - 1:
                    raise ValueError("truncated Anvil payload")
            codec &= 127
            if codec == 1:
                data = gzip.decompress(data)
            elif codec == 2:
                data = zlib.decompress(data)
            elif codec == 4:
                data = lz4_blocks(data)
            elif codec != 3:
                raise ValueError(f"unsupported Anvil compression {codec} at {path} {x},{z}")
            yield (x, z), parse(data)
