"""Prepare native player captures and package them for the static project site."""
import argparse
from io import BytesIO
import os
from pathlib import Path
import subprocess

import imageio_ffmpeg
from PIL import Image

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[1]
ASSETS = ROOT / "site" / "assets"
FPS = 30
LYRIC_CROP = (566, 100, 1248, 660)
CLIPS = {
    "hero": (300, 45, 15, None),
    "portrait": (240, 35, 15, None),
    "voices": (270, 54, 15, LYRIC_CROP),
    "annotations": (270, 40, 15, LYRIC_CROP),
    "immersive": (270, 25, 24, None),
    "standard": (270, 25, 24, None),
    "poetry": (210, 35, 18, LYRIC_CROP),
}


README_CLIPS = ("hero", "immersive")


def prepare_artwork(scratch):
    for name, asset in (
        ("earthrise", HERE / "earthrise.webp"),
        ("cosmic-reef", ASSETS / "cosmic-reef.webp"),
        ("earthset", HERE / "earthset.webp"),
    ):
        with Image.open(asset) as image:
            image.convert("RGB").save(scratch / f"{name}.png")


def loop_frames(source, frame_count, overlap):
    def frame(number):
        return source / f"{number:04}.jpg"

    # Start immediately after the frame at which the wrap ends. Each endpoint
    # then meets the adjacent original frame on both sides of the blend.
    for number in range(overlap + 1, frame_count - overlap + 1):
        yield frame(number).read_bytes()
    for index in range(overlap):
        incoming = frame(index + 1)
        outgoing = frame(frame_count - overlap + index + 1)
        if index == 0 or index == overlap - 1:
            yield (outgoing if index == 0 else incoming).read_bytes()
            continue
        t = index / (overlap - 1)
        weight = t * t * (3 - 2 * t)
        with Image.open(outgoing) as end, Image.open(incoming) as start:
            buffer = BytesIO()
            Image.blend(end, start, weight).save(buffer, "JPEG", quality=94)
            yield buffer.getvalue()


def package_clip(scratch, name):
    frames, poster_frame, overlap, crop = CLIPS[name]
    source = scratch / name
    if not all((source / f"{number:04}.jpg").is_file() for number in range(1, frames + 1)):
        raise SystemExit(f"{name}: expected {frames} native frames in {source}")
    destination = ASSETS / "demos"
    destination.mkdir(exist_ok=True)
    video_filter = []
    if crop:
        left, top, right, bottom = crop
        video_filter = ["-vf", f"crop={right-left}:{bottom-top}:{left}:{top}"]
    # Short, fixed groups let the browser seek responsively in the scroll story.
    seeking_options = ["-g", "10", "-keyint_min", "10", "-sc_threshold", "0"] if name in ("immersive", "standard") else []
    command = [
        imageio_ffmpeg.get_ffmpeg_exe(), "-hide_banner", "-loglevel", "error", "-y",
        "-f", "image2pipe", "-framerate", str(FPS), "-vcodec", "mjpeg", "-i", "pipe:0",
        *video_filter, "-an", "-c:v", "libx264", "-crf", "22", "-preset", "medium",
        *seeking_options, "-pix_fmt", "yuv420p", "-movflags", "+faststart", str(destination / f"{name}.mp4"),
    ]
    with subprocess.Popen(command, stdin=subprocess.PIPE) as encoder:
        with encoder.stdin as stream:
            for data in loop_frames(source, frames, overlap):
                stream.write(data)
        if encoder.wait():
            raise subprocess.CalledProcessError(encoder.returncode, command)
    with Image.open(source / f"{poster_frame:04}.jpg") as image:
        poster = image.crop(crop) if crop else image
        poster.save(destination / f"{name}.webp", quality=88, method=6)
    print(f"{name}: encoded {frames - overlap} frames with a continuous wrap", flush=True)


def package_readme_preview(name):
    destination = ASSETS / "readme"
    destination.mkdir(exist_ok=True)
    filters = (
        "fps=10,scale=480:-1:flags=lanczos,split[frames][colors];"
        "[colors]palettegen=max_colors=72:stats_mode=diff[palette];"
        "[frames][palette]paletteuse=dither=none:diff_mode=rectangle"
    )
    subprocess.run([
        imageio_ffmpeg.get_ffmpeg_exe(), "-hide_banner", "-loglevel", "error", "-y",
        "-i", str(ASSETS / "demos" / f"{name}.mp4"), "-filter_complex", filters,
        "-loop", "0", str(destination / f"{name}.gif"),
    ], check=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("scratch", nargs="?", type=Path, help="directory outside the repository for captures")
    parser.add_argument("--clip", choices=CLIPS, action="append", help="repeat to select clips")
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--encode-only", action="store_true", help="use existing native frames")
    mode.add_argument("--readme-only", action="store_true", help="update the README GIFs from existing videos")
    args = parser.parse_args()

    if args.readme_only:
        for name in args.clip or README_CLIPS:
            if name not in README_CLIPS:
                parser.error(f"{name} has no README preview")
            package_readme_preview(name)
        return
    if args.scratch is None:
        parser.error("provide a scratch directory when rendering or encoding videos")

    scratch = args.scratch.resolve()
    if scratch.is_relative_to(ROOT):
        parser.error("scratch directory must be outside the repository")
    scratch.mkdir(parents=True, exist_ok=True)
    clips = args.clip or list(CLIPS)
    if not args.encode_only:
        prepare_artwork(scratch)
        wrapper = ROOT / ("gradlew.bat" if os.name == "nt" else "gradlew")
        environment = os.environ | {
            "ORG_GRADLE_PROJECT_captureDir": str(scratch),
            "ORG_GRADLE_PROJECT_captureClips": ",".join(clips),
        }
        subprocess.run([
            str(wrapper), "-I", str(HERE / "capture.init.gradle"), "captureWebsiteDemos",
        ], cwd=ROOT, env=environment, check=True)
    for name in clips:
        package_clip(scratch, name)
        if name in README_CLIPS:
            package_readme_preview(name)


if __name__ == "__main__":
    main()
