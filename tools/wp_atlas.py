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
    parser.add_argument("command", choices=("smoke", "train", "bench", "inspect", "verify", "replay"))
    parser.add_argument("--out", type=Path, default=CACHE)
    parser.add_argument("--model", choices=("grid", "baseline"), default="grid")
    parser.add_argument("--threads", type=int, default=min(4, os.cpu_count() or 1))
    parser.add_argument("--limit", type=int, default=0, help="smaller smoke or debug run per split")
    parser.add_argument("--revision", type=int, default=1, help="monotonic data version")
    parser.add_argument("--rounds", type=int, default=1, help="timed rounds after warmup")
    parser.add_argument("--profile", choices=("quick", "standard", "deep"), default="standard")
    parser.add_argument("--skip-build", action="store_true", help="only when classpath and sources are unchanged")
    args = parser.parse_args()
    if not 1 <= args.threads <= 32 or args.limit < 0 or args.revision < 1 or args.rounds < 1:
        parser.error("invalid count")
    if not args.skip_build:
        subprocess.run([str(ROOT / "gradlew"), "-I", "tools/wp_atlas.gradle", "--max-workers=3",
                        "--console=plain", ":app:wpAtlasClasspath"], cwd=ROOT, check=True)
    java_home = os.environ.get("JAVA_HOME")
    java = str(Path(java_home) / "bin/java") if java_home else "java"
    cp = (CACHE / "classpath.txt").read_text().strip()
    subprocess.run([java, "-Xms128m", "-Xmx3000m", "-XX:ActiveProcessorCount=" + str(max(2, args.threads)),
                    "-cp", cp, "com.wutflow.app.pool.AtlasToolKt", args.command, str(args.out.resolve()),
                    args.model, str(args.threads), str(args.limit), str(args.revision),
                    str(args.rounds), args.profile], cwd=ROOT, check=True)


if __name__ == "__main__":
    main()
