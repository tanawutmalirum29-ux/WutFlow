#!/usr/bin/env python3
"""Run WP Shot Atlas offline on the JVM. Uses the Android Gradle project's exact Kotlin sources."""
import argparse
import os
from pathlib import Path
import subprocess

ROOT = Path(__file__).resolve().parents[1]
CACHE = ROOT / "app/build/wp-atlas"


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("command", choices=("smoke", "train", "extend", "pack", "tune", "bench",
                                            "inspect", "verify", "replay", "proposers"))
    parser.add_argument("--out", type=Path, default=CACHE)
    parser.add_argument("--model", choices=("grid", "baseline"), default="grid")
    parser.add_argument("--threads", type=int, default=min(4, os.cpu_count() or 1))
    parser.add_argument("--limit", type=int, help="scenes per split (0 = full; defaults: train/extend 1200, comparisons 100, pack/verify/replay all)")
    parser.add_argument("--revision", type=int, default=1, help="monotonic data version")
    parser.add_argument("--from-archive", type=Path, help="prior simulation-only solutions.jsonl.gz to recheck")
    parser.add_argument("--holdout-split", type=int, choices=(2,3), default=2, help="reserve split 3 for a second independent comparison")
    parser.add_argument("--rounds", type=int, default=1, help="timed rounds after warmup")
    parser.add_argument("--profile", choices=("quick", "standard", "deep"), default="quick")
    parser.add_argument("--skip-build", action="store_true", help="only when classpath and sources are unchanged")
    args = parser.parse_args()
    if args.limit is None:
        args.limit = (1200 if args.command in ("train", "extend") else
                      100 if args.command in ("smoke", "tune", "bench", "proposers") else 0)
    if not 1 <= args.threads <= 32 or args.limit < 0 or args.revision < 1 or args.rounds < 1:
        parser.error("invalid count")
    if not args.skip_build:
        subprocess.run([str(ROOT / "gradlew"), "-I", "tools/wp_atlas.gradle", "--max-workers=3",
                        "--console=plain", ":app:wpAtlasClasspath"], cwd=ROOT, check=True)
    java_home = os.environ.get("JAVA_HOME")
    java = str(Path(java_home) / "bin/java") if java_home else "java"
    cp = (CACHE / "classpath.txt").read_text().strip()
    # PoolPhysics.play exceeds HotSpot's default huge-method limit. Allow
    # compilation on a host JVM, without changing any integration steps.
    subprocess.run([java, "-Xms128m", "-Xmx3000m", "-XX:-DontCompileHugeMethods",
                    "-XX:MaxNodeLimit=260000", "-XX:NodeLimitFudgeFactor=8000",
                    "-XX:ActiveProcessorCount=" + str(max(2, args.threads)),
                    "-cp", cp, "com.wutflow.app.pool.AtlasToolKt", args.command, str(args.out.resolve()),
                    args.model, str(args.threads), str(args.limit), str(args.revision),
                    str(args.rounds), args.profile, str(args.from_archive.resolve()) if args.from_archive else "",
                    str(args.holdout_split)],
                   cwd=ROOT, check=True)


if __name__ == "__main__":
    main()
