"""Writes the frames ZstdTest reads, from the same integer arithmetic it uses to check them. Requires zstandard.

    python3 -I zstd-fixtures.py ../../minecraft/src/test/resources/zstd
"""
import struct
import sys
from pathlib import Path

import zstandard


def terrain(side=48):
    """Float32 heights, each row's bits less those of the pixel before: a GeoTIFF block with predictor 2."""
    out = b""
    for j in range(side):
        before = 0
        for i in range(side):
            bits, = struct.unpack("<I", struct.pack("<f", (i * i * 7 + i * j * 3 + j * j * 5) % 2000 / 8))
            out += struct.pack("<I", (bits - before) & 0xFFFFFFFF)
            before = bits
    return out


def skewed(size=5000):
    """Bytes with nothing to copy but few values, which the literals' Huffman table carries."""
    out, state = bytearray(), 1
    for _ in range(size):
        state = (state * 1103515245 + 12345) & 0x7FFFFFFF
        out.append(min((state >> 8 & 0xFF) * (state >> 16 & 0xFF) >> 10, 63))
    return bytes(out)


def words(size=140000):
    """Text of a few words in no order, longer than two blocks, so later blocks take up earlier ones' tables and offsets."""
    out, state, names = bytearray(), 7, [b"glacier ", b"fjord ", b"lava ", b"sand ", b"waterfall ", b"moss ", b"a ", b"heath\n"]
    while len(out) < size:
        state = (state * 1103515245 + 12345) & 0x7FFFFFFF
        out += names[state >> 16 & 7]
    return bytes(out[:size])


def main():
    out = Path(sys.argv[1])
    for name, raw, options in (("terrain-1", terrain(), {"level": 1}), ("terrain-9", terrain(), {"level": 9, "write_content_size": False}),
                               ("terrain-19", terrain(), {"level": 19, "write_checksum": True}), ("skewed", skewed(), {"level": 3}),
                               ("words", words(), {"level": 19}), ("zeros", bytes(300000), {"level": 3}), ("empty", b"", {"level": 3})):
        (out / (name + ".zst")).write_bytes(zstandard.ZstdCompressor(**options).compress(raw))


if __name__ == "__main__":
    main()
