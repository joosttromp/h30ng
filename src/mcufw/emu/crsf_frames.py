"""CRSF frame parsing (shared by the emulator test and the USB-UART decoder)."""

CRSF_SYNCS = (0xC8, 0xEE, 0xEA, 0xEC)
TYPE_NAMES = {0x16: "RC_CHANNELS_PACKED", 0x14: "LINK_STATISTICS", 0x08: "BATTERY",
              0x02: "GPS", 0x1E: "ATTITUDE", 0x21: "FLIGHT_MODE", 0x3A: "RADIO_ID",
              0x29: "DEVICE_INFO", 0x28: "DEVICE_PING", 0x2B: "PARAM_ENTRY"}


def crc8_d5(data):
    c = 0
    for b in data:
        c ^= b
        for _ in range(8):
            c = ((c << 1) ^ 0xD5) & 0xFF if c & 0x80 else (c << 1) & 0xFF
    return c


def unpack_channels(payload):
    """22 bytes -> 16 x 11-bit ticks (LSB first)."""
    v = int.from_bytes(payload[:22], "little")
    return [(v >> (11 * i)) & 0x7FF for i in range(16)]


def ticks_to_us(t):
    return (t - 992) * 5 / 8 + 1500


class Parser:
    """Feed bytes, get (sync, type, payload, crc_ok) tuples. Resyncs on garbage."""

    def __init__(self):
        self.buf = bytearray()
        self.dropped = 0

    def feed(self, data):
        self.buf += data
        out = []
        while True:
            while self.buf and self.buf[0] not in CRSF_SYNCS:
                self.buf.pop(0)
                self.dropped += 1
            if len(self.buf) < 2:
                return out
            ln = self.buf[1]
            if ln < 2 or ln > 62:
                self.buf.pop(0)
                self.dropped += 1
                continue
            if len(self.buf) < ln + 2:
                return out
            fr = bytes(self.buf[:ln + 2])
            ok = crc8_d5(fr[2:-1]) == fr[-1]
            if not ok:          # maybe a false sync: skip one byte and retry
                self.buf.pop(0)
                self.dropped += 1
                out.append((fr[0], fr[2], fr[3:-1], False))
                continue
            del self.buf[:ln + 2]
            out.append((fr[0], fr[2], fr[3:-1], True))
