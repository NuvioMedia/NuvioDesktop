import ctypes
import os
import sys
from pathlib import Path


def main():
    library = Path(sys.argv[1]).resolve() / "libmpv.2.dylib"
    mpv = ctypes.CDLL(str(library), mode=os.RTLD_NOW)
    mpv.mpv_create.restype = ctypes.c_void_p
    mpv.mpv_initialize.argtypes = [ctypes.c_void_p]
    mpv.mpv_terminate_destroy.argtypes = [ctypes.c_void_p]
    mpv.mpv_terminate_destroy.restype = None

    player = mpv.mpv_create()
    if not player:
        raise SystemExit("mpv_create failed")
    try:
        result = mpv.mpv_initialize(player)
        if result < 0:
            raise SystemExit(f"mpv_initialize failed with code {result}")
    finally:
        mpv.mpv_terminate_destroy(player)
    print(f"Loaded and initialized {library}")


if __name__ == "__main__":
    main()
