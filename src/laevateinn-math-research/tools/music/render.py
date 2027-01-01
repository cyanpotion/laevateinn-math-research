"""Rebuild the local soundtrack from the lossless Sound takes, entirely offline."""

import argparse
import hashlib
import json
import re
import subprocess as sp
import wave
from pathlib import Path

import numpy as np

HERE = Path(__file__).resolve().parent
GAME_MUSIC = HERE.parents[1] / "src/main/resources/laevateinn/music"
score = json.loads((HERE / "score.json").read_text(encoding="utf-8"))
tracks = [
    (name, entry["title"]) for name, entry in score.items() if "segments" in entry and name != "theme"
]
segments = {key: part for entry in score.values() for key, part in entry.get("segments", {}).items()}
sr = 48000


def load(seg):
    record = score["bells"] if seg == "bells" else segments[seg]
    source = HERE / "takes" / (seg + ".flac")
    pcm = sp.check_output(["ffmpeg", "-v", "error", "-i", str(source), "-f", "s16le", "pipe:1"])
    if hashlib.sha256(pcm).hexdigest() != record["pcm_sha256"]:
        raise ValueError(f"Wrong PCM, check {source} against score.json")
    if seg != "bells" and len(pcm) != round(record["seconds"] * sr) * 4:
        raise ValueError(f"Unexpected number of frames in {source}")
    return np.frombuffer(pcm, "<i2").reshape(-1, 2).astype("f") / 32768


def run(*args):
    sp.run(["ffmpeg", "-v", "error", "-y", *map(str, args)], check=True)


def filt(y, f):
    return (
        np.frombuffer(
            sp.check_output(
                [
                    "ffmpeg",
                    "-v",
                    "error",
                    "-f",
                    "f32le",
                    "-ar",
                    "48000",
                    "-ac",
                    "2",
                    "-i",
                    "pipe:0",
                    "-af",
                    f,
                    "-f",
                    "f32le",
                    "pipe:1",
                ],
                input=y.astype("f").tobytes(),
            ),
            "f",
        )
        .reshape(-1, 2)
        .copy()
    )


def loud(y):
    args = [
        "ffmpeg",
        "-v",
        "info",
        "-f",
        "f32le",
        "-ar",
        "48000",
        "-ac",
        "2",
        "-i",
        "pipe:0",
        "-af",
        "ebur128",
        "-f",
        "null",
        "-",
    ]
    result = sp.run(args, input=y.astype("f").tobytes(), capture_output=True, check=True)
    return float(re.findall(rb"I:\s*(-?\d+\.\d+) LUFS", result.stderr)[-1])


def nd(d):
    return round(sr * d)


def fade(x, fi, fo):
    x = x.copy()
    if fi:
        x[: nd(fi)] *= np.sin(np.linspace(0, np.pi / 2, nd(fi), dtype="f")[:, None]) ** 2
    if fo:
        x[-nd(fo) :] *= np.cos(np.linspace(0, np.pi / 2, nd(fo), dtype="f")[:, None]) ** 2
    return x


def save(f, y):
    assert max(abs(y.min()), abs(y.max())) < 0.998 and np.isfinite(y).all()
    with wave.open(str(f), "wb") as w:
        w.setnchannels(2)
        w.setsampwidth(2)
        w.setframerate(sr)
        w.writeframes(np.rint(y * 32767).astype("<i2").tobytes())


def smooth(z, s):
    x = np.arange(-3 * s, 3 * s + 1) / s
    k = np.exp(-x * x / 2)
    return np.convolve(np.pad(z, (s * 3, s * 3), mode="edge"), k / k.sum(), "valid")


def ride(y):
    """Follow slow level changes and gently tame attacks without raising rests to full volume."""
    step = 2400
    amp = np.mean(y.reshape(-1, step, 2) ** 2, axis=(1, 2))
    macro = 10 * np.log10(smooth(amp, 92) + 1e-12)
    micro = 10 * np.log10(smooth(amp, 4) + 1e-12)
    gain = np.clip((-38 - macro) * 0.91, -20, 29)
    gain += np.clip((macro - micro) * 0.32, -6, 4)
    gain = smooth(gain, 3)
    env = np.interp(np.arange(len(y)), np.arange(len(gain)) * step + step / 2, gain).astype("f")
    return y * 10 ** (env[:, None] / 20)


def encode(rendered, samples, rate, gain):
    if not np.isfinite(samples).all() or np.max(abs(samples)) >= 1:
        raise ValueError("Out of range")
    codec = ["-c:a", "libvorbis", "-q:a", "4"] if rendered.suffix == ".ogg" else ["-c:a", "pcm_s16le"]
    # A bit-exact muxer gives Ogg pages reproducible serial numbers.
    sp.run(
        [
            "ffmpeg",
            "-v",
            "error",
            "-y",
            "-f",
            "s16le",
            "-ar",
            str(rate),
            "-ac",
            "2",
            "-i",
            "pipe:0",
            "-bitexact",
            "-map_metadata",
            "-1",
            "-ar",
            "32000",
            "-af",
            f"volume={gain:.3f}dB",
            *codec,
            str(rendered),
        ],
        input=np.rint(samples * 32767).astype("<i2").tobytes(),
        check=True,
    )


def master(idx, title, y, game_lufs, short=None):
    db = loud(y)
    source = np.max(abs(y))
    publish = min(-22 - db, -3 - 20 * np.log10(source))
    final = y * 10 ** (publish / 20)
    # Quantize once so the optional album and game use identical source samples.
    if album:
        wav = album / f"{idx:02}-{title}.wav"
        save(wav, final)
        run(
            "-i",
            wav,
            "-codec:a",
            "libmp3lame",
            "-q:a",
            2,
            "-metadata",
            "title=" + title,
            "-metadata",
            "album=纸和笔都有",
            "-metadata",
            "track=" + str(idx),
            wav.with_suffix(".mp3"),
        )
    gain = min(game_lufs - db, -11 - 20 * np.log10(source))
    rendered = bg / ((tracks[idx - 1][0] + ".ogg") if idx <= 8 else short + ".wav")
    encode(rendered, final, 48000, gain - publish)
    print(
        idx,
        title,
        round(len(y) / sr, 2),
        "game",
        round(db + gain, 1),
        "album",
        round(db + publish, 1),
        "peak",
        round(20 * np.log10(source) + gain, 1),
        rendered.stat().st_size,
        flush=True,
    )


def long_track(i):
    a, b, c = [load(f"{i:02}" + suffix) for suffix in "abc"]
    if i == 4:
        a = np.concatenate([fade(a[: nd(60)], 0, 3), fade(a[nd(76) :], 3, 0)])
    # Remove a chair noise near the piano rest. Both edges reach zero.
    if i == 7:
        a[nd(56) : nd(58.15)] = fade(a[nd(56) : nd(58.15)], 0, 1.45)
        a[nd(58.15) : nd(59.75)] = 0
        a[nd(59.75) : nd(60.5)] = fade(a[nd(59.75) : nd(60.5)], 0.2, 0)
    if i == 3:
        a[nd(55) : nd(61)] = fade(a[nd(55) : nd(61)], 0, 4)
        a[nd(61) : nd(67)] = 0
        a[nd(67) : nd(71)] = fade(a[nd(67) : nd(71)], 2, 0)
    y = np.concatenate([a, b, c])
    y = ride(y)
    y = filt(y, "highpass=f=50,lowpass=f=10500,afftdn=nr=7:nf=-53:tn=1:gs=6")
    y = fade(y, 1.15, 7.2)
    master(i, tracks[i - 1][1], y, -31 if i < 5 else -33)


def cues():
    a = load("09a")
    q = fade(a[nd(1.85) : nd(16.85)], 0.32, 2)
    a = fade(a[nd(1.85) : nd(28.25)], 0.32, 2.5)
    master(9, "你来了", q, -32, "question")
    master(10, "纸和笔都有", a, -30, "theme")
    y = load("01a")
    draw = fade(y[: nd(3.6)], 0.15, 0.91)
    gold = fade(load("02a")[: nd(3.82)], 0.08, 1.05)
    master(11, "翻开一页", draw, -33, "draw")
    master(12, "这一题", gold, -31.8, "gold")
    bells = load("bells") * (32768 / 32767) * 10 ** (-3 / 20)
    encode(bg / "bells.wav", bells, 32000, 0)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--output", type=Path, required=True, help="Directory for game assets")
    parser.add_argument("--album", type=Path, help="Optional 48 kHz WAV and MP3 preview directory")
    parser.add_argument(
        "--only",
        choices=[name for name, _ in tracks] + ["cues"],
        help="Render only one track or the event cues",
    )
    parser.add_argument(
        "--verify", action="store_true", help="Compare output byte-for-byte with shipped files"
    )
    args = parser.parse_args()
    bg = args.output.resolve()
    if args.verify and bg == GAME_MUSIC.resolve():
        parser.error("--verify requires an independent output directory")
    album = args.album
    if album:
        if album.resolve() in {bg, GAME_MUSIC.resolve()}:
            parser.error("Choose a separate album directory")
        album.mkdir(parents=True, exist_ok=True)
    bg.mkdir(parents=True, exist_ok=True)
    names = []
    for i, (key, _) in enumerate(tracks, 1):
        if args.only is None or key == args.only:
            long_track(i)
            names.append(key + ".ogg")
    if args.only in (None, "cues"):
        cues()
        names += ["theme.wav", "question.wav", "draw.wav", "gold.wav", "bells.wav"]
    if args.verify:
        for name in names:
            if (bg / name).read_bytes() != (GAME_MUSIC / name).read_bytes():
                raise SystemExit(f"{name} differs. Check the toolchain versions and source inputs.")
        print("Verified", len(names), "game assets")
