"""Compare a real teaching image with separate probes and center zooms on one CPU thread."""
import argparse
import resource
import time
from PIL import Image
import numpy as np
from knowledge import Embedder

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("model")
parser.add_argument("reference")
parser.add_argument("probes", nargs="+")
args = parser.parse_args()
embed = Embedder(args.model)
with Image.open(args.reference) as image:
    ref = embed(image)
    print("same", float(ref @ embed(image)))
    for scale in [1.1, 1.25, 1.5]:
        w, h = image.size
        x, y = round(w*(1-1/scale)/2), round(h*(1-1/scale)/2)
        print("center zoom", scale, float(ref @ embed(image.crop((x, y, w-x, h-y)))))
elapsed = []
for path in args.probes:
    with Image.open(path) as image:
        image.load()
        start = time.perf_counter()
        score = ref @ embed(image)
        elapsed.append((time.perf_counter() - start)*1000)
        print(path, round(float(score), 5))
print("median ms", np.median(elapsed), "peak process RSS (Linux KiB)", resource.getrusage(resource.RUSAGE_SELF).ru_maxrss)
