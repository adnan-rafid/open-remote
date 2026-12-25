"""Reference TV drivers. Standard library only, except pairing with Android TV (needs `cryptography`)."""
from . import adb, androidtv, lg, samsung, sony

DRIVERS = {"adb": adb.Adb, "androidtv": androidtv.AndroidTv, "samsung": samsung.Samsung,
           "lg": lg.Lg, "sony": sony.Sony}


def driver(tv, secrets):
    """Driver for a loaded TV file, or None when it has no Wi-Fi connection."""
    w = tv.get("wifi")
    return DRIVERS[w["driver"]](w, secrets) if w else None
