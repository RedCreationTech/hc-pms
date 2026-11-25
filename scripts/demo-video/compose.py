#!/usr/bin/env python3
"""Compose the HC-PMS demo video from the recorded walkthrough.

Inputs (reports/demo-video/): timeline.json (from tests/e2e/pms-demo-video.spec.js; every clip names the
per-chapter recording it was cut from, raw/ch-XX-admin.webm or raw/ch-XX-reviewer.webm), cards/*.png and
storyboard.json (from render_cards.js).
Outputs: edl.json, music.wav, subtitles.ass, hc-pms-demo.srt, hc-pms-demo.mp4.

Layout: 1920x1080 at 25 fps. Each recorded clip (1600x900 at 1:1, minus the 8 px time-code strip at
the bottom) is overlaid at (280, 40) on the chapter background (chapter rail on the left); subtitles
sit in the 140 px band at the bottom, centred under the screen; a thin red progress bar runs along the
bottom edge. Chapter cards are inserted before each chapter; screen clips fade in/out over the
background at every cut.

Sync: the recorder draws a time code into every frame; compose maps each clip start, end and caption
time to the first frame showing that moment. Under load the recording's own clock drifts from the
wall clock unevenly (measured up to 18 s over one chapter), so a fixed offset cannot align captions.

Pacing: long form-filling stretches under a single caption are fast-forwarded. Every caption interval
keeps real time up to max(HOLD, reading time + 2 s); the remainder plays at FF_RATE, so no caption
interval plays faster than about 2.3x. Sped-up intervals show a small "快进" badge at the bottom
of the chapter rail, so the viewer knows the recording was accelerated there.

Usage: python3 scripts/demo-video/compose.py [--keep] [--limit=N]
"""
import base64
import bisect
import json
import os
import shutil
import subprocess
import sys
import time
import urllib.error
import urllib.request

HERE = os.path.dirname(os.path.abspath(__file__))
OUT = os.path.abspath(os.environ.get('DEMO_VIDEO_DIR') or os.path.join(HERE, '../../reports/demo-video'))
# 成片文件名 (不含扩展名), 多支视频共用本脚本时区分输出.
NAME = os.environ.get('DEMO_VIDEO_NAME') or 'hc-pms-demo'
WORK = os.path.join(OUT, 'work')
FPS = 25
OPEN_DUR, CARD_DUR, END_DUR = 4.0, 3.2, 7.0
CLIP_FADE = 0.22
HOLD, FF_RATE, FF_BADGE = 8.0, 3.0, 1.25
FONT = 'Noto Sans CJK SC'
# 旁白解说引擎: 默认用小米 MiMo TTS (OpenAI 兼容 chat.completions), 可回退 macOS say.
# 逐镜解说词合成成音轨, 与背景音乐混音时给人声让路. API key 只从 MIMO_API_KEY 环境变量读取, 不入库/不写死.
NARR_ENGINE = (os.environ.get('DEMO_NARR_ENGINE') or 'mimo').strip().lower()
MIMO_BASE_URL = os.environ.get('MIMO_BASE_URL') or 'https://api.xiaomimimo.com/v1'
MIMO_MODEL = os.environ.get('MIMO_TTS_MODEL') or 'mimo-v2.5-tts'
MIMO_API_KEY = os.environ.get('MIMO_API_KEY') or ''
# MiMo 中文音色簇默认 "冰糖"; 可用 DEMO_NARR_VOICE 覆盖 (mimo: 冰糖/茉莉/苏打/白桦/Mia/Chloe/Milo/Dean/say:Tingting).
MIMO_VOICE = os.environ.get('DEMO_NARR_VOICE') or '冰糖'
# say 回退参数 (仅 NARR_ENGINE=='say' 时使用).
SAY_VOICE = os.environ.get('DEMO_SAY_VOICE') or 'Tingting'
SAY_RATE = int(os.environ.get('DEMO_SAY_RATE') or '195')
NARR_LEAD, NARR_TAIL = 0.25, 0.5   # 每个镜头内旁白前置/后置留白 (秒)
NARR_MUSIC_GAIN = float(os.environ.get('DEMO_NARR_MUSIC_GAIN') or '0.28')  # 有旁白时背景音乐音量系数
NARR_DIR = os.path.join(OUT, 'narration')

sys.path.insert(0, HERE)
import music  # noqa: E402


def run(cmd):
    res = subprocess.run(cmd, stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True)
    if res.returncode != 0:
        sys.stderr.write(res.stderr[-3000:])
        raise SystemExit(f'command failed: {" ".join(cmd[:6])} ...')
    return res


def probe_duration(path):
    res = run(['ffprobe', '-v', 'error', '-show_entries', 'format=duration', '-of', 'default=nw=1:nk=1', path])
    return float(res.stdout.strip())


def frame_count(path):
    res = run(['ffprobe', '-v', 'error', '-select_streams', 'v', '-count_packets',
               '-show_entries', 'stream=nb_read_packets', '-of', 'default=nw=1:nk=1', path])
    return int(res.stdout.strip())


def band_rows(rel):
    """录像底部灰色补边的行数 (从页面最后一整行往下全是同一灰度).

    取样点在页面中段: 章节卡片与登录页没有补边, 取整片都会得到的中间帧最稳.
    """
    if rel in _BANDS:
        return _BANDS[rel]
    path = os.path.join(OUT, rel)
    width, height = map(int, run(['ffprobe', '-v', 'error', '-select_streams', 'v', '-show_entries',
                                  'stream=width,height', '-of', 'csv=p=0:s=x', path]).stdout.strip().split('x'))
    at = frame_count(path) / FPS / 2
    raw = subprocess.run(['ffmpeg', '-v', 'error', '-ss', f'{at:.2f}', '-i', path, '-frames:v', '1',
                          '-f', 'rawvideo', '-pix_fmt', 'gray', '-'], capture_output=True).stdout
    rows = 0
    for y in range(height - 1, 0, -1):
        row = raw[y * width:(y + 1) * width]
        if not row or max(row) - min(row) > 2 or abs(row[0] - BAND_FILL) > 6:
            break
        rows += 1
    _BANDS[rel] = rows if rows < height // 2 else 0
    return _BANDS[rel]


_BANDS = {}


def mimo_synth(text, dest_raw_wav):
    """Synthesize one narration line via Xiaomi MiMo TTS (OpenAI-compatible chat.completions).

    Writes the base64 wav payload returned by the model to dest_raw_wav (native 24 kHz mono).
    Retries on 429 / transient errors with exponential backoff (the endpoint caps at 100 RPM).
    """
    url = MIMO_BASE_URL.rstrip('/') + '/chat/completions'
    payload = json.dumps({
        'model': MIMO_MODEL,
        'messages': [{'role': 'assistant', 'content': text}],
        'audio': {'format': 'wav', 'voice': MIMO_VOICE},
    }).encode('utf-8')
    last_err = None
    for attempt in range(6):
        req = urllib.request.Request(url, data=payload, method='POST')
        req.add_header('Authorization', f'Bearer {MIMO_API_KEY}')
        req.add_header('Content-Type', 'application/json')
        try:
            with urllib.request.urlopen(req, timeout=120) as resp:
                body = json.loads(resp.read().decode('utf-8'))
            data_b64 = body['choices'][0]['message']['audio']['data']
            with open(dest_raw_wav, 'wb') as f:
                f.write(base64.b64decode(data_b64))
            return
        except urllib.error.HTTPError as e:
            snippet = ''
            try:
                snippet = e.read().decode('utf-8', 'replace')[:300]
            except Exception:
                pass
            last_err = f'HTTP {e.code}: {snippet}'
            if e.code not in (429, 500, 502, 503, 504):
                break
        except Exception as e:  # network / decode / shape surprises
            last_err = repr(e)
        time.sleep(min(2 ** attempt, 30) + 0.5)  # backoff, also paces the batch under the 100 RPM cap
    raise SystemExit(f'MiMo TTS synthesis failed after retries: {last_err}')


def synth_narration(text, dest):
    """Synthesize one narration line into a 48 kHz stereo wav (via MiMo TTS, or `say` fallback); return duration."""
    if os.path.exists(dest) and os.path.getsize(dest) > 0:
        return probe_duration(dest)  # 已合成过的镜头直接复用 (按 shot id 命名, 文案同分镜)
    if NARR_ENGINE == 'say':
        aiff = dest + '.aiff'
        run(['say', '-v', SAY_VOICE, '-r', str(SAY_RATE), text, '-o', aiff])
        run(['ffmpeg', '-y', '-v', 'error', '-i', aiff, '-ac', '2', '-ar', '48000', dest])
        if os.path.exists(aiff):
            os.remove(aiff)
        return probe_duration(dest)
    if not MIMO_API_KEY:
        raise SystemExit('MIMO_API_KEY not set; export it or run with DEMO_NARR_ENGINE=say')
    raw = dest + '.mimo.wav'
    mimo_synth(text, raw)
    run(['ffmpeg', '-y', '-v', 'error', '-i', raw, '-ac', '2', '-ar', '48000', dest])
    if os.path.exists(raw):
        os.remove(raw)
    return probe_duration(dest)


def build_narration(edl, narr_wav, path):
    """Lay every clip's narration wav at its absolute start (clip.at + NARR_LEAD) into one full-length track."""
    items = [it for it in edl['items'] if it['type'] == 'clip' and it.get('narr')]
    if not items:
        return False
    args = ['ffmpeg', '-y', '-v', 'error']
    fc, labels = [], []
    for i, it in enumerate(items):
        args += ['-i', narr_wav[it['shot']]]
        ms = int(round((it['at'] + NARR_LEAD) * 1000))
        fc.append(f'[{i}:a]adelay={ms}|{ms}[a{i}]')
        labels.append(f'[a{i}]')
    total = edl['duration']
    fc.append(''.join(labels) + f'amix=inputs={len(items)}:normalize=0:duration=longest,apad[live]')
    fc.append('[live]loudnorm=I=-16:TP=-1.5:LRA=11,aresample=48000[n]')
    args += ['-filter_complex', ';'.join(fc), '-map', '[n]', '-t', f'{total:.3f}', '-ac', '2', '-ar', '48000', path]
    run(args)
    return True


def ts_ass(t):
    cs = int(round(t * 100))
    h, cs = divmod(cs, 360000)
    m, cs = divmod(cs, 6000)
    s, cs = divmod(cs, 100)
    return f'{h}:{m:02d}:{s:02d}.{cs:02d}'


def ts_srt(t):
    ms = int(round(t * 1000))
    h, ms = divmod(ms, 3600000)
    m, ms = divmod(ms, 60000)
    s, ms = divmod(ms, 1000)
    return f'{h:02d}:{m:02d}:{s:02d},{ms:03d}'


def frames(sec):
    return max(1, int(round(sec * FPS)))


def clip_video(timeline, clip):
    # Per-chapter recordings carry their own path; older single-take timelines map account -> video.
    return clip.get('video') or timeline['videos'][clip['who']]


_SEGMENTS = {}
_LUMA = {}
_VAR = {}


def segments(rel):
    """Split a recording where the picture is not the running app (soft/hard reloads).

    The recorder logs every main-frame navigation to <raw>.reloads.json as {t, clock, url}: t counts
    seconds into the video, clock is False for a navigation the injected overlays do not survive
    (a real document load). A navigation keeps the document alive but still blanks the screen for a
    moment (the SPA router remounts the page), so it is not usable material either: the clip is cut
    there instead of spanning the transition. Returns [(seek, length)] covering the recorded span.
    """
    if rel in _SEGMENTS:
        return _SEGMENTS[rel]
    marks = [0.0]
    rl = f'{os.path.splitext(rel)[0]}.reloads.json'
    if os.path.exists(os.path.join(OUT, rl)):
        marks += sorted({r['t'] for r in json.load(open(os.path.join(OUT, rl), encoding='utf-8')) if r['t'] > 0.05})
    # 录像起点到首个导航之间是正常画面 (登录), 不能因为没有导航记录就整段丢掉;
    # total 用帧数换算: webm 的 format duration 只是容器标称值, 个别录像会短于实际帧.
    total = frame_count(os.path.join(OUT, rel)) / FPS
    marks = [m for m in marks if m < total - 0.05] + [total]
    _SEGMENTS[rel] = [(a, b - a) for a, b in zip(marks, marks[1:]) if b > a + 0.05]
    return _SEGMENTS[rel]


def reading_time(text):
    # Same rule as storyboard.js minDuration: at least 2.8 s, 6.5 characters per second.
    return max(2.8, len(text) / 6.5)


def luma(rel):
    """Per-frame mean brightness of a recording (one byte per pixel at 80x45), for static detection."""
    if rel in _LUMA:
        return _LUMA[rel]
    raw = subprocess.run(['ffmpeg', '-v', 'error', '-i', os.path.join(OUT, rel), '-vf',
                          'fps=%d,scale=80:45,format=gray' % FPS, '-f', 'rawvideo', '-'],
                         capture_output=True).stdout
    size = 80 * 45
    _LUMA[rel] = [sum(raw[i * size:(i + 1) * size]) / size for i in range(len(raw) // size)]
    return _LUMA[rel]


def variance(rel):
    """Per-frame mean-square brightness of the content area, for blank (skeleton/spinner) detection.

    A layout skeleton and a "loading" table both look washed out: almost no dark pixels, so the
    mean square stays low.  Real pages here carry a dark sidebar and a filled table, so the same
    measure jumps well above it.  Means alone cannot tell them apart (both are near-white).
    """
    if rel in _VAR:
        return _VAR[rel]
    # Skip the sidebar so its constant dark block does not mask a blank content area.
    raw = subprocess.run(['ffmpeg', '-v', 'error', '-i', os.path.join(OUT, rel), '-vf',
                          'fps=%d,crop=iw*5/6:ih*0.8:iw/6:ih*0.1,scale=80:45,format=gray' % FPS,
                          '-f', 'rawvideo', '-'],
                         capture_output=True).stdout
    size = 80 * 45
    _VAR[rel] = [sum(b * b for b in raw[i * size:(i + 1) * size]) / size
                 for i in range(len(raw) // size)]
    return _VAR[rel]


def visual_change(rel, start, end):
    """Earliest moment in (start, end) whose picture differs from the frame before it, else None.

    Recording a long wait (a dialog submitting, a route settling) leaves the same picture on screen
    for many seconds; the clip can skip straight to the first frame that actually shows the result.
    """
    lum = luma(rel)
    a = max(1, int(start * FPS))
    for i in range(a, min(int(end * FPS), len(lum))):
        if abs(lum[i] - lum[i - 1]) > 1.5:
            return i / FPS if i / FPS - start > 0.25 else None
    return None


def trim_loading(rel, start, dur, threshold=45000):
    """Drop the skeleton/spinner stretch at the head of a piece, if any.

    A page navigation inside a shot paints a layout skeleton, then an empty content area, then the
    real table.  That middle state reads as a white flash in the video.  Keep only the first frames
    of it (so the motion still reads as a load) and resume where the content arrives.
    """
    var = variance(rel)
    a, b = int(start * FPS), min(int((start + dur) * FPS), len(var))
    if a >= b:
        return start, dur
    i = a
    while i < b and var[i] >= threshold:
        i += 1
    if i >= b or i - a > int(1.2 * FPS):  # no blank head, or the whole piece is blank: leave it alone
        return start, dur
    j = i
    while j < b and var[j] < threshold:
        j += 1
    if j >= b:  # 整段到尾都是空白, 没有可接回的画面: 原样保留
        return start, dur
    head = 0.12  # a sliver of the skeleton keeps the cut from looking like a jump
    new_start = start + min(i - a, int(head * FPS)) / FPS
    return new_start, start + dur - new_start


def pieces_for(clip):
    """Turn each caption cue into one piece of the clip (cut at the cue, each with its own speed).

    rec.cut 已在导航处把同一句话切成多段 (每个 cue 就是一段), 不需要再合并: 合并会把导航后
    才开始的画面并回导航前的时刻, 播放出来的正是加载中的白屏. 这里只按 cue 顺序取源区间.

    一段停留超过 HOLD 且画面几乎不动时, 只保留到第一次出现结果画面为止, 剩余部分按 FF_RATE 快进,
    否则"发布后等网络空闲"这类等待会把整段录像拖成十几到几十秒的静止画面.
    """
    cues = clip['cues']
    # 每个像素区间: 真实播放 keep 秒, 剩下的按 FF_RATE 快进 (或整段跳过).
    spans = []
    for i, cue in enumerate(cues):
        src_start = clip['start'] if i == 0 else cue['t']
        src_end = cues[i + 1]['t'] if i + 1 < len(cues) else clip['end']
        spans.append([src_start, max(0.04, src_end - src_start)])
    out = []
    for i, cue in enumerate(cues):
        src_start, src_dur = spans[i]
        # 导航后先出现骨架屏再空一片再出表格, 这段白色闪烁不进正片 (见 trim_loading).
        src_start, src_dur = trim_loading(clip['video'], src_start, src_dur)
        keep = max(HOLD, reading_time(cue['text']) + 2.0)
        if src_dur > keep:
            # 先按 keep 实时播放; 之后若画面一直不动, 从第一个变化帧起才继续 (变化帧留在下一段, 不吞掉结果页).
            moved = visual_change(clip['video'], src_start + keep, src_start + src_dur)
            if moved:
                src_dur = moved - src_start
        shown = src_dur if src_dur <= keep else keep + (src_dur - keep) / FF_RATE
        # cue 可能在被裁掉的开头里: 已过去的时刻按 0 处理, 保证字幕不会跑到镜头之外.
        lead_src = max(0.0, cue['t'] - src_start)
        out.append({'src': round(src_start - clip['start'], 3), 'src_dur': round(src_dur, 3),
                    'speed': round(src_dur / shown, 4), 'text': cue['text'], 'lead': min(lead_src, shown)})
    return out


CLOCK_Y, CLOCK_H, CLOCK_BITS, CLOCK_BLOCK, CLOCK_MOD = 892, 8, 27, 56, 1 << 24
# Playwright 录像在视口底部补的灰色底带 (1600x900 的录像里页面只画到第 813 行, 其余 87 行是灰块).
# 合成时裁掉并竖向放大回原高度, 否则每帧画面底部压着一条灰边. 可用 DEMO_CLOCK_BAND 覆盖.
BAND_FILL = 128


def seek_args(seek):
    return ['-ss', f'{seek:.3f}'] if seek else []


def frame_clock(rel, seek=0.0, length=None):
    """Read the time-code strip (see installClock in the spec) from every frame of a recording.

    Returns a list of (video_seconds, epoch_ms_mod_2^24) for the frames whose code decodes cleanly
    (start bits 1,0 and even parity); frames caught mid-update or before the page loaded are skipped.
    seek/length restrict the read to one recording segment (see segments()); video_seconds stay
    relative to the whole recording, i.e. seek is added back.
    """
    raw = subprocess.run(['ffmpeg', '-v', 'error'] + seek_args(seek) + ['-i', os.path.join(OUT, rel)]
                         + (['-t', f'{length:.3f}'] if length else []) + ['-vf',
                          f'fps={FPS},crop=1600:{CLOCK_H}:0:{CLOCK_Y},format=gray', '-f', 'rawvideo', '-'],
                         capture_output=True).stdout
    size = 1600 * CLOCK_H
    out = []
    for i in range(len(raw) // size):
        rows = raw[i * size:(i + 1) * size]
        mid = rows[2 * 1600:3 * 1600]  # third pixel row: away from the strip edges
        bits = []
        for b in range(CLOCK_BITS):
            seg = mid[b * CLOCK_BLOCK + 12:b * CLOCK_BLOCK + CLOCK_BLOCK - 12]
            level = sum(seg) / len(seg)
            bits.append(1 if level < 80 else 0 if level > 175 else None)
        if None in bits or bits[:2] != [1, 0] or sum(bits[2:26]) % 2 != bits[26]:
            continue
        value = 0
        for bit in bits[2:26]:
            value = value * 2 + bit
        out.append((seek + i / FPS, value))
    return out


def clock_mapper(rel, t0):
    """Map timeline seconds (relative to epoch-ms t0) to the first frame that shows that moment.

    If the recording carries no decodable time code (e.g. the injected clock strip was occluded by
    the app for most of the take), fall back to an identity mapping so composition still proceeds
    using the recorder's own per-chapter timestamps; the caller reports which recordings fell back.
    """
    frames = []
    for seek, length in segments(rel):
        frames.extend(frame_clock(rel, seek, length))
    if not frames:
        ident = lambda seconds: seconds  # noqa: E731 - 无时间码时按录像时钟近似对齐
        return (ident, ident), 0
    base = t0 - t0 % CLOCK_MOD
    stamps, times, top = [], [], None
    for vt, value in frames:
        ms = base + value
        if ms < t0 - CLOCK_MOD // 2:
            ms += CLOCK_MOD
        elif ms > t0 + CLOCK_MOD // 2:
            ms -= CLOCK_MOD
        top = ms if top is None else max(top, ms)  # keep the mapping monotonic
        stamps.append(top)
        times.append(vt)

    def to_video(seconds):
        idx = bisect.bisect_left(stamps, t0 + seconds * 1000)
        return times[min(idx, len(times) - 1)]

    def to_video_end(seconds):
        # 镜头结束取"目标时刻之前的最后一帧": 页面导航会短暂销毁注入的时间码条 (解码空洞),
        # 若取空洞之后的第一帧会把镜头结束映射到下一镜的导航画面, 冻结帧还会把该错误画面放大数秒.
        idx = bisect.bisect_right(stamps, t0 + seconds * 1000) - 1
        return times[max(idx, 0)]

    return (to_video, to_video_end), len(frames)


LAG_TOLERANCE = 0.5  # 时间码把镜头起点挪动超过该秒数即视为对齐不可信 (见 align)


def align(timeline):
    """Move clip and cue times from the timeline clock onto each recording's frames via the time code.

    to_video() 在时间码解码稀疏时只能落到"解码序列里第一个不早于目标时刻的帧": 若这段录屏
    只在很早的画面解出过时间码, 后面所有镜头都会被钉到那一帧, 先到的镜头之间会重叠, 后面的
    镜头被挤成 0 长又撑成 1 秒 (曾经的 25 秒 lag). 因此按录像逐个确认: 若该录像多数镜头迁移
    量都在容差内, 只放弃离群镜头 (回落到录制端自己的相对时间); 若整体离群, 整段录像都回落,
    并记入 report 供 main() 打印. 缺时间码的录像仍按 identity 处理 (与改动前一致).
"""
    mappers, skipped = {}, []
    groups = {}
    for c in timeline['clips']:
        if 't0' in c:
            groups.setdefault(clip_video(timeline, c), []).append(c)
    decoded = {}
    for rel, clips in groups.items():
        # decoded 是"该录像解出时间码的帧数": 0 表示整段录像回落 identity, 打印时据此提示.
        mappers[rel], decoded[rel] = clock_mapper(rel, clips[0]['t0'])
        if decoded[rel]:
            # 可信度按"起点没被时间码挪动过"的镜头数判定 (结束帧会落在导航处的解码空洞里, 不参与判定).
            # 页面导航后的解码空洞已由 segments() 标出, 但正好跨在空洞之前的镜头起点贴不住目标时刻:
            # 这类镜头在容差内即视为正确, 离群镜头单独回落到录制端时间.
            to_video = mappers[rel][0]
            moved = sum(1 for c in clips
                        if to_video(c['start']) - LAG_TOLERANCE * 2 <= c['start'] <= to_video(c['start']) + LAG_TOLERANCE)
            if moved * 2 <= len(clips):
                mappers[rel] = (lambda seconds: seconds, lambda seconds: seconds)
                skipped.append(rel)
    for clip in timeline['clips']:
        if 't0' not in clip:
            continue  # older recordings without a time code: assume the clocks match
        to_video, to_video_end = mappers[clip_video(timeline, clip)]
        start, end = to_video(clip['start']), to_video_end(clip['end'])
        clip['lag'] = round(start - clip['start'], 2)
        if abs(clip['lag']) > LAG_TOLERANCE:
            start, end = clip['start'], clip['end']
            skipped.append(f"{clip['shot']}@{clip_video(timeline, clip)}")
        else:
            for cue in clip['cues']:
                cue['t'] = max(start, to_video(cue['t']))
        clip['start'], clip['end'] = start, max(end, start + 0.2)
    return decoded, skipped


def build_edl(timeline, board, narr_durs=None):
    narr_durs = narr_durs or {}
    chapters = {c['no']: c for c in board['chapters']}
    items = [{'type': 'card', 'card': 'open', 'image': 'cards/open.png', 'duration': OPEN_DUR}]
    current = None
    for clip in timeline['clips']:
        if clip['chapter'] != current:
            current = clip['chapter']
            items.append({'type': 'card', 'card': 'chapter', 'chapter': current, 'title': chapters[current]['title'],
                          'image': f'cards/ch-{current}.png', 'duration': CARD_DUR})
        pieces = pieces_for(clip)
        at, cues = 0.0, []
        for pc in pieces:
            pc['at'] = round(at, 3)
            cues.append({'offset': round(at + pc['lead'] / pc['speed'], 3), 'text': pc['text']})
            at += pc['src_dur'] / pc['speed']
        item = {'type': 'clip', 'shot': clip['shot'], 'chapter': clip['chapter'], 'who': clip['who'],
                'video': clip_video(timeline, clip), 'start': clip['start'], 'duration': round(at, 3),
                'source_duration': round(clip['end'] - clip['start'], 3), 'pieces': pieces,
                'background': f'cards/bg-{clip["chapter"]}.png', 'cues': cues}
        nd = narr_durs.get(clip['shot'])
        if nd:
            needed = nd + NARR_LEAD + NARR_TAIL
            if needed > item['duration']:
                item['freeze'] = round(needed - item['duration'], 3)
                item['duration'] = round(needed, 3)
            item['narr'] = {'dur': round(nd, 3)}
        items.append(item)
    items.append({'type': 'card', 'card': 'end', 'image': 'cards/end.png', 'duration': END_DUR})
    # Durations are quantised to whole frames so that concatenated segments keep exact timing.
    at = 0.0
    for it in items:
        it['frames'] = frames(it['duration'])
        it['duration'] = it['frames'] / FPS
        it['at'] = round(at, 3)
        at += it['duration']
    return {'fps': FPS, 'size': [1920, 1080], 'duration': round(at, 3), 'project_no': timeline.get('project_no'), 'items': items}


def subtitle_events(edl):
    events = []
    for it in edl['items']:
        if it['type'] != 'clip':
            continue
        cues = it['cues']
        for i, cue in enumerate(cues):
            start = it['at'] + max(0.0, cue['offset'])
            end = it['at'] + (cues[i + 1]['offset'] if i + 1 < len(cues) else it['duration'] - 0.12)
            if end - start > 0.3:
                events.append((start, end, cue['text']))
    return events


def write_ass(edl, events, path):
    head = f"""[Script Info]
ScriptType: v4.00+
PlayResX: 1920
PlayResY: 1080
WrapStyle: 2
ScaledBorderAndShadow: yes

[V4+ Styles]
Format: Name, Fontname, Fontsize, PrimaryColour, SecondaryColour, OutlineColour, BackColour, Bold, Italic, Underline, StrikeOut, ScaleX, ScaleY, Spacing, Angle, BorderStyle, Outline, Shadow, Alignment, MarginL, MarginR, MarginV, Encoding
Style: Sub,{FONT},46,&H00FFFFFF,&H00FFFFFF,&H00101010,&H78000000,0,0,0,0,100,100,1,0,1,1.6,1.2,2,280,40,44,1
Style: Tag,{FONT},22,&H00B0B8C4,&H00FFFFFF,&H00101010,&H00000000,0,0,0,0,100,100,1,0,1,0,0,1,40,40,48,1
Style: Fast,{FONT},24,&H00FFFFFF,&H00FFFFFF,&H30353AE5,&H30353AE5,1,0,0,0,100,100,1,0,3,7,0,7,42,40,872,1

[Events]
Format: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text
"""
    lines = [head]
    for start, end, text in events:
        lines.append(f'Dialogue: 0,{ts_ass(start)},{ts_ass(end)},Sub,,0,0,0,,{{\\fad(160,160)}}{text}\n')
    # Small account tag at the lower left: which account is on screen.
    for it in edl['items']:
        if it['type'] == 'clip':
            who = ACCOUNTS.get(it['who']) or ('独立审核人账号' if it['who'] == 'reviewer' else '项目经理账号')
            lines.append(f"Dialogue: 0,{ts_ass(it['at'])},{ts_ass(it['at'] + it['duration'])},Tag,,0,0,0,,{who}\n")
            # Fast-forward badge in the chapter rail (below the chapter list) while a piece plays sped up.
            for pc in it.get('pieces', []):
                shown = pc['src_dur'] / pc['speed']
                if pc['speed'] >= FF_BADGE and shown > 1.2:
                    start, end = it['at'] + pc['at'] + 0.25, min(it['at'] + it['duration'], it['at'] + pc['at'] + shown) - 0.2
                    lines.append(f"Dialogue: 1,{ts_ass(start)},{ts_ass(end)},Fast,,0,0,0,,{{\\fad(120,120)}}快进 {pc['speed']:.1f}x\n")
    with open(path, 'w', encoding='utf-8') as f:
        f.writelines(lines)


def write_srt(events, path):
    with open(path, 'w', encoding='utf-8') as f:
        for i, (start, end, text) in enumerate(events, 1):
            f.write(f'{i}\n{ts_srt(start)} --> {ts_srt(end)}\n{text}\n\n')


def render_card(it, dest):
    fr = it['frames']
    dur = fr / FPS
    fade = 0.45 if it['card'] != 'chapter' else 0.35
    vf = f'fps={FPS},format=yuv420p,fade=t=in:st=0:d={fade},fade=t=out:st={dur - fade:.3f}:d={fade}'
    run(['ffmpeg', '-y', '-v', 'error', '-loop', '1', '-framerate', str(FPS), '-i', os.path.join(OUT, it['image']),
         '-vf', vf, '-frames:v', str(fr), '-c:v', 'libx264', '-preset', 'veryfast', '-crf', '14', '-pix_fmt', 'yuv420p', dest])


def render_clip(it, screen, dest):
    fr = it['frames']
    dur = fr / FPS
    pieces = it.get('pieces') or [{'src': 0.0, 'src_dur': it['duration'], 'speed': 1.0}]
    # Playwright 录像在视口底部补了一条灰带 (见 BAND_FILL): 先裁掉, 再把画面竖向放大回原高度,
    # 否则每帧屏幕底部都压着一条灰边. 灰带高度按录像实测, 不写死 (不同通道/窗口高度会不同).
    band = band_rows(it['video'])
    graph = [f'[1:v]crop=1600:{screen["h"] - band}:0:0,scale=1600:{screen["h"]}:flags=lanczos,setpts=PTS-STARTPTS' + (f',split={len(pieces)}' + ''.join(f'[i{i}]' for i in range(len(pieces))) if len(pieces) > 1 else '[i0]')]
    for i, pc in enumerate(pieces):
        graph.append(f"[i{i}]trim=start={pc['src']:.3f}:duration={pc['src_dur']:.3f},setpts=(PTS-STARTPTS)/{pc['speed']}[p{i}]")
    joined = ''.join(f'[p{i}]' for i in range(len(pieces)))
    tail = f'{joined}concat=n={len(pieces)}:v=1:a=0,' if len(pieces) > 1 else f'{joined}null,'
    if it.get('freeze'):
        tail += f"tpad=stop_mode=clone:stop_duration={it['freeze']:.3f},"
    graph.append(tail
                 + f"fps={FPS},format=yuva420p,fade=t=in:st=0:d={CLIP_FADE}:alpha=1,"
                 + f"fade=t=out:st={dur - CLIP_FADE:.3f}:d={CLIP_FADE}:alpha=1[fg]")
    graph.append(f"[0:v][fg]overlay={screen['x']}:{screen['y']}:eof_action=repeat,format=yuv420p[v]")
    fg = ';'.join(graph)
    source = sum(pc['src_dur'] for pc in pieces)
    # 背景必须用 -f lavfi 的 loop 滤镜生成: 若用 `-loop 1 -framerate 25 -i bg.png` 作输入 0,
    # ffmpeg 会把输入 1 也按输出帧率 25fps 重新打时间戳; 而录像实际比 25fps 时长多出几帧
    # (如 62.96s 却存了 1574 帧), 尾帧被挤到末尾后整段相对 -ss/trim 偏移数秒, 画面串成别的片段/白屏.
    # lavfi 循环图不参与"按帧率补齐", 录像保持原始时间戳, seek 与 timeline 记录的时刻一致.
    bg = f"loop=loop=-1:size=1:start=0,trim=duration={source + 1.0:.3f},setpts=PTS-STARTPTS,format=rgba"
    run(['ffmpeg', '-y', '-v', 'error', '-f', 'lavfi', '-i', f'movie={os.path.join(OUT, it["background"])},{bg}',
         '-ss', f"{it['start']:.3f}", '-t', f'{source + 0.5:.3f}', '-i', os.path.join(OUT, it['video']),
         '-filter_complex', fg, '-map', '[v]', '-frames:v', str(fr),
         '-c:v', 'libx264', '-preset', 'veryfast', '-crf', '14', '-pix_fmt', 'yuv420p', dest])


ACCOUNTS = {}


def main():
    keep = '--keep' in sys.argv
    limit = next((int(a.split('=')[1]) for a in sys.argv if a.startswith('--limit=')), None)
    timeline = json.load(open(os.path.join(OUT, 'timeline.json'), encoding='utf-8'))
    if limit:
        timeline['clips'] = timeline['clips'][:limit]
    board = json.load(open(os.path.join(OUT, 'storyboard.json'), encoding='utf-8'))
    # 分镜可声明各录像账号的画面标签 (accounts: {who: 标签}); 未声明时沿用 项目经理/独立审核人.
    ACCOUNTS.update(board.get('accounts') or {})
    decoded, skipped = align(timeline)
    if decoded:
        fallback = [rel for rel, n in decoded.items() if n == 0]
        lags = [c['lag'] for c in timeline['clips'] if 'lag' in c]
        if lags:
            print(f'time code: {len(decoded)} recordings, {sum(decoded.values())} frames decoded; '
                  f'clip start lag {min(lags):+.2f}..{max(lags):+.2f}s')
        if fallback:
            print(f'WARNING: {len(fallback)}/{len(decoded)} recording(s) had no decodable time code; '
                  f'used recorder timestamps (approximate caption sync) for: '
                  + ', '.join(sorted(os.path.basename(r) for r in fallback)))
        if skipped:
            print(f'WARNING: {len(skipped)} clip(s) moved more than {LAG_TOLERANCE}s or sat on an '
                  f'unreliable recording; used recorder timestamps instead: ' + ', '.join(skipped))
        short = [f"{c['shot']}={c['end'] - c['start']:.1f}s" for c in timeline['clips'] if c['end'] - c['start'] < 2.0]
        if short:
            print('WARNING: clips shorter than 2s after alignment: ' + ', '.join(short))
    for rel in sorted({clip_video(timeline, c) for c in timeline['clips']}):
        length = probe_duration(os.path.join(OUT, rel))
        last = max(c['end'] for c in timeline['clips'] if clip_video(timeline, c) == rel)
        if last > length + 0.5:
            raise SystemExit(f'{rel} is {length:.1f}s but the timeline needs {last:.1f}s')
    narr_text = {s['id']: s['narration'] for s in board.get('shots', []) if s.get('narration')}
    narr_wav, narr_durs = {}, {}
    if narr_text:
        os.makedirs(NARR_DIR, exist_ok=True)
        for clip in timeline['clips']:
            sid = clip['shot']
            if sid in narr_text and sid not in narr_wav:
                wp = os.path.join(NARR_DIR, f'{sid}.wav')
                narr_durs[sid] = synth_narration(narr_text[sid], wp)
                narr_wav[sid] = wp
        if NARR_ENGINE == 'say':
            engine_desc = f'engine=say voice={SAY_VOICE} rate={SAY_RATE}'
        else:
            engine_desc = f'engine=mimo model={MIMO_MODEL} voice={MIMO_VOICE}'
        print(f'narration: {len(narr_wav)} line(s) synthesized ({engine_desc})')
    edl = build_edl(timeline, board, narr_durs)
    json.dump(edl, open(os.path.join(OUT, 'edl.json'), 'w', encoding='utf-8'), ensure_ascii=False, indent=2)
    print(f"edl: {len(edl['items'])} items, {edl['duration']:.1f}s")

    events = subtitle_events(edl)
    write_ass(edl, events, os.path.join(OUT, 'subtitles.ass'))
    write_srt(events, os.path.join(OUT, NAME + '.srt'))
    print(f'subtitles: {len(events)} lines')

    cards = [{'start': it['at'], 'duration': it['duration'], 'kind': it['card']} for it in edl['items'] if it['type'] == 'card']
    music.render(edl['duration'], cards, os.path.join(OUT, 'music.wav'))
    print('music: rendered')

    shutil.rmtree(WORK, ignore_errors=True)
    os.makedirs(WORK)
    parts = []
    for i, it in enumerate(edl['items']):
        dest = os.path.join(WORK, f'seg_{i:03d}.mp4')
        if it['type'] == 'card':
            render_card(it, dest)
        else:
            render_clip(it, board['screen'], dest)
        parts.append(dest)
        sys.stdout.write(f'\rsegments: {i + 1}/{len(edl["items"])}')
        sys.stdout.flush()
    print()
    with open(os.path.join(WORK, 'list.txt'), 'w') as f:
        f.writelines(f"file '{p}'\n" for p in parts)
    body = os.path.join(WORK, 'body.mp4')
    run(['ffmpeg', '-y', '-v', 'error', '-f', 'concat', '-safe', '0', '-i', os.path.join(WORK, 'list.txt'), '-c', 'copy', body])

    total = edl['duration']
    ass = os.path.join(OUT, 'subtitles.ass').replace('\\', '/').replace(':', '\\:')
    video_chain = (f"[0:v]ass='{ass}'[s];color=c=0xE53935:s=1920x6:r={FPS}[bar];"
                   f"[s][bar]overlay=x='-W+W*t/{total:.3f}':y=1074:shortest=1[v]")
    narr_track = os.path.join(OUT, 'narration.wav')
    has_narr = bool(narr_wav) and build_narration(edl, narr_wav, narr_track)
    if has_narr:
        audio = (f"[1:a]volume={NARR_MUSIC_GAIN}[m];[m][2:a]amix=inputs=2:normalize=0:duration=first,"
                 f"alimiter=limit=0.95,aresample=48000[a]")
        inputs = ['-i', body, '-i', os.path.join(OUT, 'music.wav'), '-i', narr_track]
    else:
        audio = "[1:a]loudnorm=I=-20:TP=-1.5:LRA=11,aresample=48000[a]"
        inputs = ['-i', body, '-i', os.path.join(OUT, 'music.wav')]
    vf = f'{video_chain};{audio}'
    final = os.path.join(OUT, NAME + '.mp4')
    run(['ffmpeg', '-y', '-v', 'error', *inputs, '-filter_complex', vf,
         '-map', '[v]', '-map', '[a]', '-t', f'{total:.3f}', '-c:v', 'libx264', '-preset', 'slow', '-crf', '25',
         '-tune', 'stillimage', '-x264-params', 'keyint=250:min-keyint=25', '-pix_fmt', 'yuv420p',
         '-c:a', 'aac', '-b:a', '192k', '-movflags', '+faststart', final])
    size = os.path.getsize(final) / 1024 / 1024
    print(f"audio: {'narration + ducked music' if has_narr else 'music only'}")
    print(f'final: {final} {probe_duration(final):.1f}s {size:.1f} MiB')
    if not keep:
        shutil.rmtree(WORK, ignore_errors=True)


if __name__ == '__main__':
    main()
