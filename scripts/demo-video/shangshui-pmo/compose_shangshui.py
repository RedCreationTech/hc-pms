#!/usr/bin/env python3
"""合成尚水 PMO 实操说明视频 MP4 + SRT + storyboard.md."""
import json
import re
import subprocess
import wave
from pathlib import Path

import numpy as np

HERE = Path(__file__).resolve().parent
REPO = HERE.parent.parent.parent
OUT = REPO / "outputs" / "pms-shangshui-pmo"
AUDIO_DIR = OUT / "audio"
SAMPLE_RATE = 48000


def fmt_srt(ms: int) -> str:
    h, ms = divmod(max(0, ms), 3600000)
    m, ms = divmod(ms, 60000)
    s, ms = divmod(ms, 1000)
    return f"{h:02d}:{m:02d}:{s:02d},{ms:03d}"


def fmt_mmss(ms: int) -> str:
    s = max(0, ms) // 1000
    m, s = divmod(s, 60)
    return f"{m:02d}:{s:02d}"


def load_wav_48k_mono(path: Path) -> np.ndarray:
    tmp = path.with_suffix(".48k.wav")
    subprocess.run(
        ["ffmpeg", "-y", "-v", "error", "-i", str(path), "-ar", str(SAMPLE_RATE),
         "-ac", "1", "-c:a", "pcm_s16le", str(tmp)],
        check=True,
    )
    with wave.open(str(tmp), "rb") as wf:
        raw = wf.readframes(wf.getnframes())
    tmp.unlink(missing_ok=True)
    return np.frombuffer(raw, dtype=np.int16).astype(np.float32) / 32768.0


def probe_duration_ms(path: Path) -> int:
    out = subprocess.check_output(
        ["ffprobe", "-v", "error", "-show_entries", "format=duration",
         "-of", "default=noprint_wrappers=1:nokey=1", str(path)],
        text=True,
    ).strip()
    return int(round(float(out) * 1000))


def split_srt_lines(text: str, max_len: int = 26):
    parts = [s.strip() for s in re.split(r"(?<=[。！？；])", text) if s.strip()]
    out = []
    for p in parts:
        while len(p) > max_len:
            cut = p.rfind("，", 0, max_len)
            if cut < 10:
                cut = max_len
            else:
                cut += 1
            out.append(p[:cut].strip())
            p = p[cut:].strip()
        if p:
            out.append(p)
    return out or [text]


def main():
    sb = json.loads((HERE / "storyboard.json").read_text(encoding="utf-8"))
    tl = json.loads((OUT / "timeline.json").read_text(encoding="utf-8"))
    scene_meta = {s["id"]: s for s in sb["scenes"]}
    raw_video = Path(tl["raw_video"])
    video_ms = probe_duration_ms(raw_video)
    total_samples = int((video_ms / 1000.0 + 0.5) * SAMPLE_RATE)
    mix = np.zeros(total_samples, dtype=np.float32)

    srt_entries = []
    for sc in tl["scenes"]:
        wav = AUDIO_DIR / f"{sc['id']}.wav"
        samples = load_wav_48k_mono(wav)
        start_idx = int((sc["start_ms"] / 1000.0) * SAMPLE_RATE)
        end_idx = min(total_samples, start_idx + len(samples))
        if end_idx > start_idx:
            mix[start_idx:end_idx] += samples[: end_idx - start_idx]

        lines = split_srt_lines(sc["text"])
        total_chars = sum(len(ln) for ln in lines) or 1
        cur = sc["start_ms"]
        audio_ms = sc["audio_ms"]
        for i, ln in enumerate(lines):
            dur = audio_ms - (cur - sc["start_ms"]) if i == len(lines) - 1 else int(round(audio_ms * len(ln) / total_chars))
            dur = max(650, dur)
            srt_entries.append((cur, cur + dur, ln))
            cur += dur

    peak = float(np.max(np.abs(mix))) if len(mix) else 0.0
    if peak > 0.95:
        mix = mix * (0.95 / peak)
    mixed_wav = OUT / "mixed_narration.wav"
    with wave.open(str(mixed_wav), "wb") as wf:
        wf.setnchannels(1)
        wf.setsampwidth(2)
        wf.setframerate(SAMPLE_RATE)
        wf.writeframes((np.clip(mix, -1.0, 1.0) * 32767.0).astype(np.int16).tobytes())

    srt_path = OUT / "hc-pms-shangshui-pmo.zh-CN.srt"
    with srt_path.open("w", encoding="utf-8") as f:
        for i, (a, b, txt) in enumerate(srt_entries, 1):
            f.write(f"{i}\n{fmt_srt(a)} --> {fmt_srt(b)}\n{txt}\n\n")

    md_path = OUT / "storyboard.md"
    lines = [
        f"# {sb['title']}",
        "",
        f"- **示范项目**：{sb['project_name']}（`{sb['project_no']}`）",
        f"- **成片文件**：`hc-pms-shangshui-pmo.mp4`（1440×900，H.264 / AAC 48kHz，MiMo TTS 音色 `{sb['voice']}`）",
        f"- **字幕文件**：`hc-pms-shangshui-pmo.zh-CN.srt`（共 {len(srt_entries)} 条时间轴字幕）",
        f"- **视频总时长**：{fmt_mmss(video_ms)}",
        f"- **录制环境**：`{tl.get('base_url')}`",
        "",
        "## 分镜总览与操作路线表",
        "",
        "| 镜头 | 时间点 | 阶段 / 主题 | 视角角色 | 画面标题 |",
        "|------|--------|-------------|---------|---------|",
    ]
    for idx, sc in enumerate(tl["scenes"], 1):
        meta = scene_meta.get(sc["id"], {})
        lines.append(
            f"| {idx:02d} | {fmt_mmss(sc['start_ms'])} | {meta.get('stage', '')} | {meta.get('role', '')} | {meta.get('title', '')} |"
        )
    lines.append("")
    lines.append("## 逐镜解说剧本")
    lines.append("")
    for idx, sc in enumerate(tl["scenes"], 1):
        meta = scene_meta.get(sc["id"], {})
        lines.append(f"### {idx:02d}｜{meta.get('stage', '')} · {meta.get('role', '')} — {meta.get('title', '')}（{fmt_mmss(sc['start_ms'])}）")
        lines.append("")
        lines.append(sc["text"])
        lines.append("")
    md_path.write_text("\n".join(lines), encoding="utf-8")

    mp4_path = OUT / "hc-pms-shangshui-pmo.mp4"
    subprocess.run(
        [
            "ffmpeg", "-y", "-v", "error",
            "-i", str(raw_video),
            "-i", str(mixed_wav),
            "-c:v", "libx264", "-preset", "medium", "-crf", "23", "-pix_fmt", "yuv420p",
            "-c:a", "aac", "-b:a", "128k", "-ar", "48000", "-ac", "2",
            "-shortest", "-movflags", "+faststart",
            str(mp4_path),
        ],
        check=True,
    )
    mixed_wav.unlink(missing_ok=True)

    dur = probe_duration_ms(mp4_path) / 1000.0
    size_mb = mp4_path.stat().st_size / (1024 * 1024)
    print(f"COMPOSED: {mp4_path} | duration={dur:.1f}s | size={size_mb:.2f} MiB | peak={peak:.2f}")
    print(f"SRT: {srt_path} ({len(srt_entries)} cues)")
    print(f"STORYBOARD: {md_path}")


if __name__ == "__main__":
    main()
