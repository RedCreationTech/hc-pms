#!/usr/bin/env python3
"""合成尚水 PMO 实操说明视频 v3：逐拍 (Beat) 1:1 音画锁帧拼接，彻底消除累积漂移."""
import json
import re
import subprocess
from pathlib import Path

HERE = Path(__file__).resolve().parent
REPO = HERE.parent.parent.parent
OUT = REPO / "outputs" / "pms-shangshui-pmo"
AUDIO_DIR = OUT / "audio"
BUILD_DIR = OUT / "_beats_build"


def fmt_srt(ms: int) -> str:
    h, ms = divmod(max(0, ms), 3600000)
    m, ms = divmod(ms, 60000)
    s, ms = divmod(ms, 1000)
    return f"{h:02d}:{m:02d}:{s:02d},{ms:03d}"


def fmt_mmss(ms: int) -> str:
    s = max(0, ms) // 1000
    m, s = divmod(s, 60)
    return f"{m:02d}:{s:02d}"


def probe_ms(path: Path) -> int:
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
            cut = max_len if cut < 10 else cut + 1
            out.append(p[:cut].strip())
            p = p[cut:].strip()
        if p:
            out.append(p)
    return out or [text]


def main():
    sb = json.loads((HERE / "storyboard.json").read_text(encoding="utf-8"))
    tl = json.loads((OUT / "timeline.json").read_text(encoding="utf-8"))
    scene_meta = {s["id"]: s for s in sb["scenes"]}

    BUILD_DIR.mkdir(parents=True, exist_ok=True)
    for old in BUILD_DIR.glob("*.mp4"):
        old.unlink()

    concat_list = []
    srt_entries = []
    cursor_ms = 0
    scene_starts = {}

    print("=== Beat-locked Video/Audio Alignment Report ===")
    for sc in tl["scenes"]:
        clip = Path(sc["clip"])
        clip_ms = probe_ms(clip)
        wall_ms = max(1, int(sc["wall_total_ms"]))
        scale = clip_ms / float(wall_ms)
        scene_starts[sc["id"]] = cursor_ms

        for beat in sc["beats"]:
            bid = beat["id"]
            wav = AUDIO_DIR / f"{bid}.wav"
            aud_ms = probe_ms(wav)
            v0 = max(0, int(round(beat["wall_start_ms"] * scale)))
            v1 = min(clip_ms, int(round(beat["wall_end_ms"] * scale)))
            v_dur_ms = max(250, v1 - v0)
            target_ms = max(v_dur_ms, aud_ms)
            pad_v_s = max(0.0, (target_ms - v_dur_ms) / 1000.0)
            pad_a_s = max(0.0, (target_ms - aud_ms) / 1000.0)

            seg_path = BUILD_DIR / f"{bid}.mp4"
            vf = (
                f"scale=1440:900,fps=25,format=yuv420p"
                + (f",tpad=stop_mode=clone:stop_duration={pad_v_s:.3f}" if pad_v_s > 0.005 else "")
            )
            af = (
                "aresample=48000,aformat=sample_fmts=fltp:channel_layouts=stereo"
                + (f",apad=pad_dur={pad_a_s:.3f}" if pad_a_s > 0.005 else "")
            )
            cmd = [
                "ffmpeg", "-y", "-v", "error",
                "-ss", f"{v0 / 1000.0:.3f}",
                "-t", f"{v_dur_ms / 1000.0:.3f}",
                "-i", str(clip),
                "-i", str(wav),
                "-filter_complex", f"[0:v]{vf}[v];[1:a]{af}[a]",
                "-map", "[v]", "-map", "[a]",
                "-t", f"{target_ms / 1000.0:.3f}",
                "-c:v", "libx264", "-preset", "veryfast", "-crf", "22", "-pix_fmt", "yuv420p",
                "-c:a", "aac", "-b:a", "128k", "-ar", "48000", "-ac", "2",
                str(seg_path),
            ]
            subprocess.run(cmd, check=True)
            actual_ms = probe_ms(seg_path)
            drift_ms = actual_ms - target_ms
            print(f"  {bid:10s} | v_src={v_dur_ms/1000:5.2f}s | aud={aud_ms/1000:5.2f}s | out={actual_ms/1000:5.2f}s | drift={drift_ms:+4d}ms")
            concat_list.append(seg_path)

            lines = split_srt_lines(beat["text"])
            total_chars = sum(len(ln) for ln in lines) or 1
            cur = cursor_ms
            for i, ln in enumerate(lines):
                dur = aud_ms - (cur - cursor_ms) if i == len(lines) - 1 else int(round(aud_ms * len(ln) / total_chars))
                dur = max(600, dur)
                srt_entries.append((cur, cur + dur, ln))
                cur += dur

            cursor_ms += actual_ms

    list_file = BUILD_DIR / "concat.txt"
    list_file.write_text("\n".join(f"file '{p.name}'" for p in concat_list) + "\n", encoding="utf-8")
    mp4_path = OUT / "hc-pms-shangshui-pmo.mp4"
    subprocess.run(
        [
            "ffmpeg", "-y", "-v", "error",
            "-f", "concat", "-safe", "0", "-i", str(list_file),
            "-c", "copy", "-movflags", "+faststart",
            str(mp4_path),
        ],
        check=True,
    )

    srt_path = OUT / "hc-pms-shangshui-pmo.zh-CN.srt"
    with srt_path.open("w", encoding="utf-8") as f:
        for i, (a, b, txt) in enumerate(srt_entries, 1):
            f.write(f"{i}\n{fmt_srt(a)} --> {fmt_srt(b)}\n{txt}\n\n")

    md_path = OUT / "storyboard.md"
    lines = [
        f"# {sb['title']}",
        "",
        f"- **示范项目**：{sb['project_name']}（`{sb['project_no']}`）",
        f"- **成片文件**：`hc-pms-shangshui-pmo.mp4`（1440×900，H.264 / AAC 48kHz，逐拍 1:1 锁帧拼接，MiMo TTS 音色 `{sb['voice']}`）",
        f"- **字幕文件**：`hc-pms-shangshui-pmo.zh-CN.srt`（共 {len(srt_entries)} 条精确时间轴字幕）",
        f"- **视频总时长**：{fmt_mmss(probe_ms(mp4_path))}",
        f"- **录制环境**：`{tl.get('base_url')}`",
        "",
        "## 分镜总览表",
        "",
        "| 镜头 | 时间点 | 阶段 / 主题 | 视角角色 | 画面标题 |",
        "|------|--------|-------------|---------|---------|",
    ]
    for idx, sc in enumerate(sb["scenes"], 1):
        lines.append(
            f"| {idx:02d} | {fmt_mmss(scene_starts.get(sc['id'], 0))} | {sc.get('stage', '')} | {sc.get('role', '')} | {sc.get('title', '')} |"
        )
    lines.append("")
    lines.append("## 逐拍解说剧本")
    lines.append("")
    for idx, sc in enumerate(sb["scenes"], 1):
        lines.append(f"### {idx:02d}｜{sc.get('stage', '')} · {sc.get('role', '')} — {sc.get('title', '')}（{fmt_mmss(scene_starts.get(sc['id'], 0))}）")
        lines.append("")
        for b in sc["beats"]:
            lines.append(f"- **`{b['id']}`**：{b['text']}")
        lines.append("")
    md_path.write_text("\n".join(lines), encoding="utf-8")

    # 清理中间片段节约空间
    for p in BUILD_DIR.glob("*"):
        p.unlink(missing_ok=True)
    BUILD_DIR.rmdir()

    final_dur = probe_ms(mp4_path) / 1000.0
    size_mb = mp4_path.stat().st_size / (1024 * 1024)
    print(f"COMPOSED: {mp4_path} | duration={final_dur:.2f}s | size={size_mb:.2f} MiB | beats={len(concat_list)} | srt_cues={len(srt_entries)}")


if __name__ == "__main__":
    main()