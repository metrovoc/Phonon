#!/usr/bin/env python3
"""Checks FFmpeg builds against a full FFmpeg.

    check.py samples DIR                     collect samples, with the full FFmpeg on PATH
    check.py convert FFMPEG DIR OUT          convert them all the way Phonon does, on any system
    check.py compare DIR OUT...              compare length and loudness with the full FFmpeg's own conversions
"""
import concurrent.futures as futures
import json
import re
import subprocess
import sys
import urllib.request
from pathlib import Path

FATE = "https://fate-suite.ffmpeg.org/"
FOLDERS = """aac ac3 amrnb amrwb atrac1 atrac3 atrac3p audio-reference bmv caf dss dst dts eac3 g722 g723_1 gsm imc
lossless-audio mpegaudio musepack nellymoser paf qcp qt-surge-suite real sipr truehd vorbis vqf w64 wav wmapro
wmavoice""".split()
KINDS = """ogg oga mp3 wav flac m4a aac opus wma mp4 mov asf webm mkv mka ts caf ra rm amr awb ac3 eac3 dts thd ape tak
tta wv mpc qcp oma aa3 vqf au aif aiff paf voc bit dsf dff 3gp w64""".split()
# What sites serve and what phonon_music accepts, whether the test suite has it or not
MADE = {
    "adpcm_ms.wav": "-c:a adpcm_ms", "adpcm_ima.wav": "-c:a adpcm_ima_wav", "adpcm_yamaha.wav": "-c:a adpcm_yamaha",
    "g722.wav": "-ar 16000 -ac 1 -c:a g722", "g726.wav": "-ar 8000 -ac 1 -c:a g726 -b:a 32k",
    "mulaw.wav": "-c:a pcm_mulaw", "s16.wav": "", "s24.wav": "-c:a pcm_s24le", "s32.wav": "-c:a pcm_s32le",
    "f32.wav": "-c:a pcm_f32le", "f64.wav": "-c:a pcm_f64le", "u8.wav": "-c:a pcm_u8", "mp3.wav": "-c:a libmp3lame",
    "ac3.wav": "-c:a ac3", "mp2.mp3": "-c:a mp2 -f mp2", "mp3.mp3": "-c:a libmp3lame", "flac.flac": "-c:a flac",
    "adts.aac": "-c:a aac", "aac.m4a": "-c:a aac", "alac.m4a": "-c:a alac", "ac3.m4a": "-c:a ac3 -f mp4",
    "eac3.m4a": "-c:a eac3 -f mp4", "flac.m4a": "-c:a flac -strict -2 -f mp4", "opus.m4a": "-c:a libopus -f mp4",
    "mp3.m4a": "-c:a libmp3lame -f mp4", "opus.opus": "-c:a libopus", "surround.opus": "-ac 6 -c:a libopus",
    "opus.ogg": "-c:a libopus", "flac.ogg": "-c:a flac", "vorbis.oga": "-c:a libvorbis -f ogg",
    "speex.ogg": "-ar 16000 -ac 1 -c:a libspeex", "v1.wma": "-c:a wmav1", "v2.wma": "-c:a wmav2",
    "opus.webm": "-c:a libopus", "vorbis.webm": "-c:a libvorbis", "aac.ts": "-c:a aac", "mp3.ts": "-c:a libmp3lame",
    "mp2.ts": "-c:a mp2", "aac.flv": "-c:a aac", "nelly.flv": "-ar 22050 -ac 1 -c:a nellymoser",
    "fragmented.mp4": "-c:a aac -movflags frag_keyframe+empty_moov", "tta.tta": "-c:a tta", "au.au": "", "aiff.aiff": "",
}
TONE = ["-f", "lavfi", "-i", "sine=440:d=8:r=44100", "-ac", "2"]
# The same as TitleSearch.THUMBNAIL_FILTER
THUMBNAIL = ("scale=64:36:force_original_aspect_ratio=increase:flags=area,crop=64:36,split[a][b];"
             "[a]palettegen=max_colors=32[p];[b][p]paletteuse=dither=none")


def run(*command, timeout=120):
    return subprocess.run([str(c) for c in command], stdin=subprocess.DEVNULL, capture_output=True, text=True,
                          errors="replace", timeout=timeout)


def samples(folder):
    folder.mkdir(parents=True, exist_ok=True)

    def names(kind):
        page = urllib.request.urlopen(f"{FATE}{kind}/", timeout=30).read().decode()
        return [f"{kind}/{n}" for n in re.findall(r'href="([^"/?]+)"', page) if n.rsplit(".", 1)[-1] in KINDS]

    def fetch(name):
        with urllib.request.urlopen(FATE + name, timeout=60) as response:
            if int(response.headers.get("Content-Length", 0)) < 6_000_000:
                (folder / name.replace("/", "_")).write_bytes(response.read())

    with futures.ThreadPoolExecutor(12) as pool:
        list(pool.map(fetch, [name for found in pool.map(names, FOLDERS) for name in found]))
    for name, options in MADE.items():
        result = run("ffmpeg", "-v", "error", "-y", *TONE, *options.split(), folder / f"made_{name}")
        if result.returncode:
            raise SystemExit(f"Couldn't make {name}: {result.stderr}")
    for kind in ("jpg", "png", "webp"):
        run("ffmpeg", "-v", "error", "-y", "-f", "lavfi", "-i", "testsrc=s=480x360", "-frames:v", "1", folder / f"p.{kind}")
        (folder / f"p.{kind}").rename(folder / f"{kind}.picture")
    print(len(list(folder.iterdir())), "samples")


def convert(ffmpeg, folder, out):
    out.mkdir(parents=True, exist_ok=True)

    def one(sample):
        if sample.suffix == ".picture":
            result = run(ffmpeg, "-v", "error", "-y", "-protocol_whitelist", "file", "-i", sample, "-filter_complex",
                         THUMBNAIL, "-frames:v", "1", "-c:v", "png", "-f", "image2", out / f"{sample.name}.png")
        else:
            result = run(ffmpeg, "-y", "-v", "error", "-i", sample, "-vn", "-c:a", "libvorbis", "-q:a", "5",
                         out / f"{sample.name}.ogg")
        return sample.name, [result.returncode, result.stderr[:200]]

    with futures.ThreadPoolExecutor(4) as pool:
        (out / "results.json").write_text(json.dumps(dict(pool.map(one, sorted(folder.iterdir())))))
    print(run(ffmpeg, "-version").stdout.splitlines()[0])


def measure(path):
    text = run("ffmpeg", "-i", path, "-af", "volumedetect", "-f", "null", "-").stderr
    times = re.findall(r"time=(\d+):(\d+):([\d.]+)", text)
    loud = re.search(r"mean_volume: (-?[\d.]+)", text)
    length = int(times[-1][0]) * 3600 + int(times[-1][1]) * 60 + float(times[-1][2]) if times else 0
    return length, float(loud[1]) if loud else None


def compare(folder, outs):
    reference = folder.with_name("reference")
    convert("ffmpeg", folder, reference)
    expected = json.loads((reference / "results.json").read_text())
    failed = False
    with futures.ThreadPoolExecutor(4) as pool:
        wanted = dict(zip(expected, pool.map(lambda n: measure(reference / f"{n}.ogg"), expected)))
        for name, options in MADE.items():  # known from the tone they were made from, whatever the full FFmpeg says
            shape = re.findall(r"-a[rc] \d+", options)
            run("ffmpeg", "-v", "error", "-y", *TONE, *" ".join(shape).split(), reference / "tone.wav")
            wanted[f"made_{name}"] = measure(reference / "tone.wav")
            expected[f"made_{name}"][0] = 0
        for out in outs:
            results = json.loads((out / "results.json").read_text())
            got = dict(zip(results, pool.map(lambda n: measure(out / f"{n}.ogg"), results)))
            bad, good, extra = [], 0, 0
            for name, (code, _) in expected.items():
                ok = results[name][0] == 0
                if name.endswith(".picture"):
                    size = (out / f"{name}.png").read_bytes()[16:24] if ok else b""
                    if size != b"\0\0\0\x40\0\0\0\x24":
                        bad.append(f"{name}: no 64x36 picture {results[name]}")
                    good += 1
                elif code or not wanted[name][0]:
                    extra += ok and got[name][0] > 0
                elif not ok:
                    bad.append(f"{name}: {results[name][1]}")
                else:
                    (length, loud), (length2, loud2) = wanted[name], got[name]
                    if abs(length - length2) > 0.15 or (loud is None) != (loud2 is None) or loud is not None and abs(loud - loud2) > 1:
                        bad.append(f"{name}: expected {wanted[name]}, got {got[name]}")
                    good += 1
            print(f"{out.name}: {good - len(bad)} of {good} match the full FFmpeg, {extra} more than it converts")
            print("".join(f"  {line}\n" for line in bad), end="")
            failed |= bool(bad)
    raise SystemExit(failed)


if __name__ == "__main__":
    match sys.argv[1:]:
        case ["samples", folder]: samples(Path(folder))
        case ["convert", ffmpeg, folder, out]: convert(ffmpeg, Path(folder), Path(out))
        case ["compare", folder, *outs] if outs: compare(Path(folder), [Path(o) for o in outs])
        case _: raise SystemExit(__doc__)
