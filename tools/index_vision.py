"""Index object packs outside the Android source tree. Run after editing the packs."""
import hashlib
import json
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1] / "vision-library/hayday"


def info(path, role, state=""):
    data = path.read_bytes()
    return {"path": path.relative_to(ROOT).as_posix(), "role": role, "state": state,
            "bytes": len(data), "sha256": hashlib.sha256(data).hexdigest()}


def build():
    result = []
    for path in sorted(ROOT.rglob("object.json")):
        obj = json.loads(path.read_text(encoding="utf-8"))
        item = {key: obj[key] for key in ("id", "category", "name_th", "name_en", "version")}
        files = [info(path, "definition")]
        for reference in obj.get("references", []):
            file = (path.parent / reference["file"]).resolve()
            file.relative_to(path.parent)
            files.append(info(file, reference["role"], reference.get("state", "")))
        item.update(files=files, bytes=sum(f["bytes"] for f in files))
        result.append(item)
    assert len({r["id"] for r in result}) == len(result)
    vision = ROOT.parents[1] / "wutflow-vision"
    version = json.loads((vision / "latest-v5.json").read_text())["version"]
    release = json.loads((vision / "releases" / version / "manifest.json").read_text())
    ai = dict(id="ai.mobilenetv3-small", category="ai", name="MobileNetV3 Small Vision",
              version=version, manifest=f"wutflow-vision/releases/{version}/manifest.json",
              **release["files"]["model.tflite"])
    (ROOT / "manifest.json").write_text(json.dumps({"schema": 1, "items": result, "vision_ai": ai},
        ensure_ascii=False, indent=2) + "\n", encoding="utf-8")


if __name__ == "__main__":
    build()
