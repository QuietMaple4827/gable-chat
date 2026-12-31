# Compiled libraries record the folders they were built in. Overwrite the builder's
# folder with a neutral one of exactly the same length, so nothing else moves.
import os, pathlib, sys

mine = str(pathlib.Path(__file__).resolve().parent).encode()
neutral = b"/build/gable".ljust(len(mine), b"_")[:len(mine)]
for name in sys.argv[1:]:
    p = pathlib.Path(name)
    data = p.read_bytes()
    print(p.name, "replaced", data.count(mine))
    p.write_bytes(data.replace(mine, neutral))
