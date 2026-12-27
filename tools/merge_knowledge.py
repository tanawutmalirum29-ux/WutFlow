"""Merge reviewed WFAI archives or release directories. Reject label and model conflicts."""
import argparse
from knowledge import merge, pack, write_zip

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("output")
parser.add_argument("sources", nargs="+")
args = parser.parse_args()
write_zip(args.output, pack(*merge(args.sources)))
