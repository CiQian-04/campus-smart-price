"""Validate and switch an existing local model manifest without changing service mode."""
import argparse
import json
import re
import tempfile
import urllib.request
from pathlib import Path

from app import main


def replace(path, content):
    with tempfile.NamedTemporaryFile(dir=path.parent, delete=False) as tmp:
        tmp.write(content)
    Path(tmp.name).replace(path)


def switch(version, port):
    if not re.fullmatch(r"v[0-9-]+", version):
        raise ValueError("版本号不合法")
    url = f"http://127.0.0.1:{port}"
    with urllib.request.urlopen(url + "/health", timeout=5) as response:
        health = json.load(response)
    demo = main.ALLOW_DEMO and (main.MODEL_DIR/"demo.json").exists()
    active = main.MODEL_DIR/("demo.json" if demo else "active.json")
    original = active.read_bytes()
    if health["demoModel"] != demo or health["modelVersion"] != json.loads(original)["version"]:
        raise ValueError("请核对服务端口、模型目录与演示模式")
    candidate = main.MODEL_DIR/f"{version}.json"
    loaded = main.load_models(candidate)
    if not loaded or loaded[0]["version"] != version:
        raise ValueError("版本与清单不符或未达到质量要求")
    if demo and set(loaded[0]["training_sources"]) != {"synthetic"}:
        raise ValueError("演示模式仅允许模拟训练样本")

    def reload_model():
        with urllib.request.urlopen(url+"/reload",data=b"",timeout=30) as response:
            return json.load(response)["modelVersion"]

    replace(active, candidate.read_bytes())
    try:
        if reload_model() != version:
            raise RuntimeError("服务版本与预期不一致")
    except Exception:
        replace(active, original)
        reload_model()
        raise
    print(health["modelVersion"], "->", version)


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("version")
    parser.add_argument("--port",type=int,default=8001)
    args=parser.parse_args()
    switch(args.version,args.port)
