"""Infrared frames as on/off times in microseconds. The apps build the same frames."""


def _pulse_distance(data, head, unit=560, one=1690):
    p = list(head)
    for byte in data:
        for i in range(8):
            p += [unit, one if byte >> i & 1 else unit]
    return p + [unit]


def nec(address, command):
    return _pulse_distance([address & 255, address >> 8, command, command ^ 255], (9000, 4500))


def samsung(address, command):
    return _pulse_distance([address & 255, address >> 8, command, command ^ 255], (4500, 4500))


def sirc(bits, device, command, frames=3):
    """Sony TVs ignore a frame that comes fewer than three times, one every 45 ms."""
    one = [2400, 600]
    for i in range(bits):
        one += [1200 if (command | device << 7) >> i & 1 else 600, 600]
    one.pop()
    return (one + [45000 - sum(one)]) * (frames - 1) + one


def _levels(levels, unit):
    """Joins equal neighbours of [(on, units)] into on/off times, starting with on."""
    out = []
    while levels and not levels[0][0]:
        levels = levels[1:]
    last = None
    for on, n in levels:
        if on == last:
            out[-1] += n * unit
        else:
            out.append(n * unit)
        last = on
    return out if len(out) % 2 else out[:-1]


def rc5(address, command, toggle=0):
    bits = [1, 0 if command & 64 else 1, toggle & 1]
    bits += [address >> i & 1 for i in range(4, -1, -1)] + [command >> i & 1 for i in range(5, -1, -1)]
    return _levels([x for b in bits for x in ((not b, 1), (bool(b), 1))], 889)


def rc6(address, command, toggle=0):
    lv = [(True, 6), (False, 2)]
    bits = [(1, 1), (0, 1), (0, 1), (0, 1), (toggle & 1, 2)]
    bits += [(address >> i & 1, 1) for i in range(7, -1, -1)] + [(command >> i & 1, 1) for i in range(7, -1, -1)]
    for b, n in bits:
        lv += [(bool(b), n), (not b, n)]
    return _levels(lv, 444)


CARRIER = {"nec": 38000, "samsung": 38000, "sirc": 40000, "rc5": 36000, "rc6": 36000}


def frame(ir, key):
    """(carrier, times) for a key of a TV file's `ir` part."""
    v, kind = ir["keys"][key], ir["protocol"]
    if kind == "raw":
        return ir.get("carrier", 38000), v
    if kind == "sirc":
        p = sirc(*map(int, v.split(":")))
    else:
        p = {"nec": nec, "samsung": samsung, "rc5": rc5, "rc6": rc6}[kind](int(ir["address"], 0), int(v, 0))
    return ir.get("carrier", CARRIER[kind]), p
