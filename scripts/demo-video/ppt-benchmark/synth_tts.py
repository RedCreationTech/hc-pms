#!/usr/bin/env python3
"""使用小米 MiMo TTS (mimo-v2.5-tts, 音色 冰糖) 合成 62 页蓝图对标视频解说音频."""
import base64
import importlib.util
import json
import os
import subprocess
import sys
import time
from concurrent.futures import ThreadPoolExecutor, as_completed
from pathlib import Path
from openai import OpenAI

HERE = Path(__file__).resolve().parent
REPO = HERE.parent.parent.parent
STORYBOARD = HERE / "storyboard.json"
OUT = REPO / "outputs" / "pms-ppt-benchmark"
AUDIO = OUT / "audio"


def load_mimo_credentials():
    key = os.environ.get("MIMO_API_KEY", "").strip()
    base_url = os.environ.get("MIMO_BASE_URL", "https://api.xiaomimimo.com/v1").strip()
    model = os.environ.get("MIMO_MODEL", "mimo-v2.5-tts").strip()
    if key:
        return key, base_url, model
    skill_path = Path.home() / ".agents" / "skills" / "mimo-tts-audiobook" / "tts.py"
    if skill_path.is_file():
        spec = importlib.util.spec_from_file_location("mimo_skill_tts", str(skill_path))
        mod = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(mod)
        return mod.API_KEY, getattr(mod, "BASE_URL", base_url), getattr(mod, "MODEL", model)
    raise SystemExit("未找到 MIMO_API_KEY 环境变量或 ~/.agents/skills/mimo-tts-audiobook/tts.py")


def probe_duration_ms(wav_path: Path) -> int:
    out = subprocess.check_output(
        ["ffprobe", "-v", "error", "-show_entries", "format=duration",
         "-of", "default=noprint_wrappers=1:nokey=1", str(wav_path)],
        text=True,
    ).strip()
    return int(round(float(out) * 1000))


def synth_one(api_key: str, base_url: str, model: str, voice: str, style: str, item: dict):
    lid = item["id"]
    wav = AUDIO / f"{lid}.wav"
    if wav.exists() and wav.stat().st_size > 1000:
        ms = probe_duration_ms(wav)
        print(f"[Cached]   {lid} -> {ms / 1000:.2f}s", flush=True)
        return lid, ms
    client = OpenAI(api_key=api_key, base_url=base_url)
    for attempt in range(3):
        try:
            comp = client.chat.completions.create(
                model=model,
                messages=[
                    {"role": "user", "content": f"请按以下风格朗读，不要添加额外词语：{style}"},
                    {"role": "assistant", "content": item["text"]},
                ],
                audio={"format": "wav", "voice": voice},
                timeout=120,
            )
            wav.write_bytes(base64.b64decode(comp.choices[0].message.audio.data))
            ms = probe_duration_ms(wav)
            print(f"[MiMo TTS] {lid} ({voice}) -> {ms / 1000:.2f}s", flush=True)
            return lid, ms
        except Exception as e:
            if attempt < 2:
                print(f"  retry {lid} #{attempt + 1}: {e}", file=sys.stderr, flush=True)
                time.sleep(2 ** attempt)
            else:
                raise


def main():
    data = json.loads(STORYBOARD.read_text(encoding="utf-8"))
    api_key, base_url, model = load_mimo_credentials()
    voice = os.environ.get("MIMO_VOICE", data.get("voice", "冰糖"))
    style = data.get("style", "沉稳自信的企业级方案专家风格。")
    model = data.get("model", model)
    AUDIO.mkdir(parents=True, exist_ok=True)

    durations = {}
    with ThreadPoolExecutor(max_workers=5) as ex:
        futs = [ex.submit(synth_one, api_key, base_url, model, voice, style, item) for item in data["lines"]]
        for f in as_completed(futs):
            lid, ms = f.result()
            durations[lid] = ms

    ordered = {item["id"]: durations[item["id"]] for item in data["lines"]}
    dur_file = OUT / "durations.json"
    dur_file.write_text(json.dumps(ordered, ensure_ascii=False, indent=2), encoding="utf-8")
    print(f"Done: {len(ordered)} lines, total = {sum(ordered.values()) / 1000:.1f}s -> {dur_file}")


if __name__ == "__main__":
    main()
