#!/usr/bin/env python3
"""为尚水 PMO 实操说明视频 v3 按 Beat 并行合成 MiMo TTS 语音并生成 durations.json."""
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
OUT = REPO / "outputs" / "pms-shangshui-pmo"
AUDIO = OUT / "audio"

PRONUNCIATION_RULE = (
    "遇到所有英文缩写（如 H-C-P-M-S、M-E-S、Q-M-S、P-L-M、P-D-M、E-R-P、P-M-O、P-M-S、"
    "W-B-S、P-B-S、B-O-M、O-A、C-S-V、B-I、P-M、P-L-C、S-I-T、F-A-T、S-A-T）"
    "必须按英文字母逐个清晰拼读，严禁连读成英文单词。"
)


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


def probe_ms(wav_path: Path) -> int:
    out = subprocess.check_output(
        ["ffprobe", "-v", "error", "-show_entries", "format=duration",
         "-of", "default=noprint_wrappers=1:nokey=1", str(wav_path)],
        text=True,
    ).strip()
    return int(round(float(out) * 1000))


def synth_one(api_key, base_url, model, voice, style, beat):
    bid = beat["id"]
    wav = AUDIO / f"{bid}.wav"
    if wav.exists() and wav.stat().st_size > 1000:
        ms = probe_ms(wav)
        print(f"[Cached] {bid} -> {ms/1000:.2f}s", flush=True)
        return bid, ms
    speak_text = beat.get("tts_text") or beat["text"]
    client = OpenAI(api_key=api_key, base_url=base_url)
    for attempt in range(3):
        try:
            comp = client.chat.completions.create(
                model=model,
                messages=[
                    {"role": "user", "content": f"请按以下风格朗读，不要添加额外词语。{PRONUNCIATION_RULE} 风格：{style}"},
                    {"role": "assistant", "content": speak_text},
                ],
                audio={"format": "wav", "voice": voice},
                timeout=90,
            )
            wav.write_bytes(base64.b64decode(comp.choices[0].message.audio.data))
            ms = probe_ms(wav)
            print(f"[MiMo TTS] {bid} ({voice}) -> {ms/1000:.2f}s", flush=True)
            return bid, ms
        except Exception as e:
            if attempt < 2:
                print(f"  retry {bid} #{attempt+1}: {e}", file=sys.stderr, flush=True)
                time.sleep(2 ** attempt)
            else:
                raise


def main():
    AUDIO.mkdir(parents=True, exist_ok=True)
    data = json.loads(STORYBOARD.read_text(encoding="utf-8"))
    api_key, base_url, model = load_mimo_credentials()
    voice = data.get("voice", "冰糖")
    style = data.get("style", "沉稳专业、条理清晰的企业级方案演示风格。")
    beats = [b for sc in data["scenes"] for b in sc["beats"]]
    durations = {}
    with ThreadPoolExecutor(max_workers=5) as ex:
        futs = [ex.submit(synth_one, api_key, base_url, model, voice, style, b) for b in beats]
        for f in as_completed(futs):
            bid, ms = f.result()
            durations[bid] = ms
    ordered = {b["id"]: durations[b["id"]] for b in beats}
    (OUT / "durations.json").write_text(json.dumps(ordered, indent=2, ensure_ascii=False), encoding="utf-8")
    total = sum(ordered.values()) / 1000.0
    print(f"TOTAL_TTS_DURATION: {total:.2f}s ({len(ordered)} beats across {len(data['scenes'])} scenes)", flush=True)


if __name__ == "__main__":
    main()