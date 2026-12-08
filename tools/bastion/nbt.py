import gzip
import io
import struct


def read(data, compressed=True):
    stream = io.BytesIO(gzip.decompress(data) if compressed else data)

    def unpack(fmt):
        return struct.unpack(">" + fmt, stream.read(struct.calcsize(">" + fmt)))[0]

    def string():
        return stream.read(unpack("H")).decode("utf8", errors="replace")

    def value(tag):
        if 1 <= tag <= 6:
            return unpack("bhiqfd"[tag - 1])
        if tag == 7:
            return stream.read(unpack("i"))
        if tag == 8:
            return string()
        if tag == 9:
            child = unpack("b")
            return [value(child) for _ in range(unpack("i"))]
        if tag == 10:
            result = {}
            while child := unpack("b"):
                key = string()
                result[key] = value(child)
            return result
        if tag in (11, 12):
            return [unpack("i" if tag == 11 else "q") for _ in range(unpack("i"))]
        raise ValueError(tag)

    assert unpack("b") == 10
    string()
    return value(10)
