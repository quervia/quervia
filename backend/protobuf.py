"""Just enough protocol buffers for OSM headers and GTFS-Realtime, so neither needs a third-party package."""


def varint(data, index):
    result = shift = 0
    while True:
        if index >= len(data) or shift > 63:
            raise ValueError("varint")
        byte = data[index]
        index += 1
        result |= (byte & 0x7F) << shift
        shift += 7
        if byte < 0x80:
            return result, index


def fields(data):
    index = 0
    while index < len(data):
        key, index = varint(data, index)
        number, wire = key >> 3, key & 7
        if wire == 0:
            value, index = varint(data, index)
        elif wire == 2:
            size, index = varint(data, index)
            value, index = data[index : index + size], index + size
        elif wire in (1, 5):
            size = 8 if wire == 1 else 4
            value, index = data[index : index + size], index + size
        else:
            raise ValueError("wire type")
        if index > len(data):
            raise ValueError("truncated")
        yield number, value


def encode_varint(value):
    """Negative numbers as 64-bit two's complement, as protocol buffers write int32 and int64."""
    value &= (1 << 64) - 1
    out = bytearray()
    while value >= 0x80:
        out.append(value & 0x7F | 0x80)
        value >>= 7
    out.append(value)
    return bytes(out)


def field(number, value):
    if isinstance(value, int):
        return encode_varint(number << 3) + encode_varint(value)
    return encode_varint(number << 3 | 2) + encode_varint(len(value)) + value
