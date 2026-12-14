"""Validate Loop Live on one USB-connected Android phone. Video stays in memory.
Use --preview for an optional local window with the FFmpeg SDL build.
"""

import argparse
import json
import os
import pathlib
import re
import shutil
import socket
import struct
import subprocess
import sys
import threading
import time

ROOT = pathlib.Path(__file__).resolve().parent


def find_adb():
    binary = shutil.which("adb")
    if binary:
        return binary
    local = (
        pathlib.Path(os.environ.get("LOCALAPPDATA", str(pathlib.Path.home())))
        / "Android"
        / "Sdk"
    )
    sdk = pathlib.Path(
        os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT") or local
    )
    binary = sdk / "platform-tools" / ("adb.exe" if os.name == "nt" else "adb")
    if not binary.is_file():
        raise SystemExit("Install Android platform-tools and put adb on PATH.")
    return str(binary)


def find_ffmpeg():
    binary = shutil.which("ffmpeg") or next(
        (
            pathlib.Path(sys.base_prefix) / "Lib/site-packages/imageio_ffmpeg/binaries"
        ).glob("ffmpeg*.exe"),
        None,
    )
    if binary is None:
        raise SystemExit("Install FFmpeg and put ffmpeg on PATH.")
    return str(binary)


def adb(*a):
    r = subprocess.run(
        [find_adb(), "-d", *a], capture_output=True, timeout=12, text=True
    )
    if r.returncode:
        raise RuntimeError("Connect one authorized Android phone over USB")
    return r.stdout.strip()


def read(sock, n):
    buf = bytearray()
    while len(buf) < n:
        data = sock.recv(n - len(buf))
        if not data:
            raise EOFError()
        buf.extend(data)
    return bytes(buf)


def verify(s, preview, dest):
    n = struct.unpack(">I", read(s, 4))[0]
    if not 0 < n <= 2048:
        raise ValueError("Unexpected codec headers")
    config = read(s, n)
    args = [
        find_ffmpeg(),
        "-nostdin",
        "-hide_banner",
        "-loglevel",
        "error",
        "-probesize",
        "4096",
        "-analyzeduration",
        "0",
        "-f",
        "h264",
        "-i",
        "pipe:0",
        "-map",
        "0:v:0",
        "-vsync",
        "0",
        "-f",
        "framemd5",
        "pipe:1",
    ]
    if preview:
        args += [
            "-map",
            "0:v:0",
            "-vf",
            "scale=1024:576",
            "-pix_fmt",
            "yuv420p",
            "-f",
            "sdl",
            "Loop Live / USB",
        ]
    proc = subprocess.Popen(
        args, stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL
    )
    stats = dict(
        width=None,
        height=None,
        decoded=0,
        adjacent_equal=0,
        frames=0,
        invalid_pts=0,
        bytes=0,
        gaps_over_250ms=0,
        max_gap_ms=0,
        intervals=[],
    )

    def hashes():
        prev = None
        for line in proc.stdout:
            if line.startswith(b"#dimensions"):
                dims = re.search(rb"(\d+)x(\d+)", line)
                if dims:
                    stats.update(width=int(dims[1]), height=int(dims[2]))
            if line.startswith(b"0,"):
                value = line.split(b",")[-1].strip()
                stats["decoded"] += 1
                stats["adjacent_equal"] += int(value == prev)
                prev = value

    reader = threading.Thread(target=hashes, daemon=True)
    reader.start()
    proc.stdin.write(config)
    start = last = prev_pts = first_pts = last_report = None
    wall = []
    reported = 0
    total = 0

    def save():
        dest.write_text(json.dumps(stats, indent=2) + "\n", encoding="utf-8")

    try:
        while True:
            pts, n = struct.unpack(">qI", read(s, 12))
            if not 0 < n <= 4194304:
                raise ValueError("Unexpected frame size")
            unit = read(s, n)
            t = time.perf_counter()
            if start is None:
                start = last = last_report = t
                first_pts = pts
            else:
                dt = (t - last) * 1000
                stats["invalid_pts"] += int(pts <= prev_pts)
                stats["max_gap_ms"] = round(max(stats["max_gap_ms"], dt), 2)
                stats["gaps_over_250ms"] += int(dt > 250)
                wall.append(dt)
            stats["frames"] += 1
            stats["bytes"] += n
            last = t
            prev_pts = pts
            proc.stdin.write(unit)
            if t - last_report >= 5:
                delta = t - last_report
                fps = (stats["frames"] - reported) / delta
                rate = (stats["bytes"] - total) * 8e-6 / delta
                sample = dict(
                    t=round(t - start, 2),
                    fps=round(fps, 3),
                    mbps=round(rate, 3),
                    frames=stats["frames"],
                    decoded=stats["decoded"],
                    max_gap_ms=stats["max_gap_ms"],
                    drift_ms=round((t - start) * 1000 - (pts - first_pts) / 1000, 2),
                )
                stats["intervals"].append(sample)
                print("USB", sample, flush=True)
                last_report = t
                reported = stats["frames"]
                total = stats["bytes"]
                save()
    except (
        EOFError,
        socket.timeout,
        ConnectionResetError,
        BrokenPipeError,
        KeyboardInterrupt,
    ):
        pass
    finally:
        try:
            proc.stdin.close()
        except BrokenPipeError:
            pass
        try:
            stats["decoder_exit"] = proc.wait(timeout=7)
        except subprocess.TimeoutExpired:
            proc.kill()
            proc.wait()
        reader.join(2)
        if last is not None and last > start and prev_pts > first_pts:
            stats.update(
                duration=round(last - start, 4),
                wall_fps=round((stats["frames"] - 1) / (last - start), 4),
                codec_fps=round(
                    1e6 * (stats["frames"] - 1) / (prev_pts - first_pts), 4
                ),
                p99_ms=round(sorted(wall)[int(0.99 * (len(wall) - 1))], 3),
            )
        save()
        print("Final", {k: v for k, v in stats.items() if k != "intervals"}, flush=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--preview", action="store_true")
    a = parser.parse_args()
    find_ffmpeg()
    if not adb("shell", "pm", "path", "dev.oa4.loop").startswith("package:"):
        raise RuntimeError("Install Loop Live on the connected Android phone")
    port = int(adb("forward", "tcp:0", "localabstract:dev.oa4.loop.monitor"))
    try:
        print(
            "In Loop Live, turn on USB monitor in Settings, then connect and tap Start display.",
            flush=True,
        )
        while True:
            try:
                with socket.create_connection(("127.0.0.1", port), timeout=2) as s:
                    s.settimeout(40)
                    if not s.recv(1, socket.MSG_PEEK):
                        raise EOFError()
                    verify(
                        s,
                        a.preview,
                        ROOT / ("run-" + time.strftime("%Y%m%d-%H%M%S") + ".json"),
                    )
                    break
            except (
                EOFError,
                ConnectionResetError,
                ConnectionRefusedError,
                socket.timeout,
            ):
                time.sleep(0.6)
    finally:
        adb("forward", "--remove", "tcp:" + str(port))


if __name__ == "__main__":
    main()
