"""Compose the README demos: python3 docs/readme/demo.py chat|desktop PHONE.mp4

PHONE.mp4 is a cut of a real `adb shell screenrecord` (720x1488 at 30 fps, status bar cropped) made against a
throwaway herdr session (`herdr --session readme-demo`) and a private herdr-core, never a personal one.
The cut is made beforehand: idle waits sped up, navigation slides past the dashboard header cut, and the
header's "user@host" line painted over with its own background. Check every shipped frame before committing.
This script frames it on a Graphite stage, renders it with HyperFrames and writes docs/readme/<name>.gif
plus <name>.mp4. Needs Node 22+, npm and FFmpeg.
"""

import json
import shutil
import subprocess
import sys
import tarfile
import tempfile
from pathlib import Path

HERE = Path(__file__).resolve().parent
FONTS = HERE.parents[1] / "app/src/main/res/font"
NEEDS_YOU, WORKING, DONE, IDLE = "#FF8F7A", "#8CC4FF", "#86DCA9", "#9D9EA6"

FILMS = {
    "chat": {
        "title": "Answer your agents from the phone",
        "note": "Real recording. The wait while an agent works is sped up.",
        "steps": [
            {"at": 0.0, "text": "Claude needs you", "color": NEEDS_YOU},
            {"at": 2.16, "text": "Answer its prompt from the chat", "color": NEEDS_YOU},
            {"at": 6.3, "text": "Done, with a notification", "color": DONE},
            {"at": 8.89, "text": "Send Pi its next task", "color": IDLE},
            {"at": 14.4, "text": "It works, then replies", "color": WORKING},
        ],
    },
    "desktop": {
        "title": "Herdr desktop, next to the TUI",
        "note": "Real recording, typing sped up.",
        "steps": [
            {"at": 0.0, "text": "Terminal and Desktop in one list", "color": IDLE},
            {"at": 3.0, "text": "Pick where a new one opens", "color": IDLE},
            {"at": 9.52, "text": "Plain shells are first-class", "color": IDLE},
        ],
    },
}


def duration(video):
    out = subprocess.check_output(["ffprobe", "-v", "error", "-show_entries", "format=duration",
                                   "-of", "csv=p=0", str(video)], text=True)
    return round(float(out), 2)


def main():
    name, phone = sys.argv[1], Path(sys.argv[2]).resolve()
    film_spec = FILMS[name]
    length = duration(phone)
    assert film_spec["steps"][-1]["at"] < length, "last step starts after the video ends"
    with tempfile.TemporaryDirectory(prefix="demo.", dir="/tmp") as folder:
        work = Path(folder)
        film = work / "film"
        film.mkdir()
        page = (HERE / "demo.html").read_text()
        page = (page.replace("__TITLE__", film_spec["title"]).replace("__NOTE__", film_spec["note"])
                .replace("__STEPS__", json.dumps(film_spec["steps"])).replace("__DURATION__", str(length)))
        (film / "index.html").write_text(page)
        shutil.copyfile(phone, film / "phone.mp4")
        for font in ("unbounded.ttf", "geist.ttf"):
            shutil.copyfile(FONTS / font, film / font)
        archive = subprocess.check_output(["npm", "pack", "--silent", "gsap@3.14.2"], cwd=work, text=True).strip()
        with tarfile.open(work / archive) as package:
            (film / "gsap.min.js").write_bytes(package.extractfile("package/dist/gsap.min.js").read())
        if "--keep" in sys.argv:
            shutil.copytree(film, Path(f"/tmp/demo-film-{name}"), dirs_exist_ok=True)

        mp4 = work / "demo.mp4"
        subprocess.run(["npx", "--yes", "hyperframes@0.9.104", "render", str(film), "--fps", "30",
                        "-o", str(mp4)], check=True)
        subprocess.run(["ffmpeg", "-y", "-loglevel", "error", "-i", str(mp4), "-vf", "scale=960:-2",
                        "-c:v", "libx264", "-crf", "26", "-preset", "slow", "-pix_fmt", "yuv420p",
                        "-movflags", "+faststart", "-an", str(HERE / f"{name}.mp4")], check=True)
        palette = work / "palette.png"
        scale = "fps=12,scale=960:-1:flags=lanczos"
        subprocess.run(["ffmpeg", "-y", "-loglevel", "error", "-i", str(mp4), "-vf",
                        f"{scale},palettegen=max_colors=128:stats_mode=diff", str(palette)], check=True)
        subprocess.run(["ffmpeg", "-y", "-loglevel", "error", "-i", str(mp4), "-i", str(palette), "-lavfi",
                        f"{scale}[x];[x][1:v]paletteuse=dither=bayer:bayer_scale=5:diff_mode=rectangle",
                        str(HERE / f"{name}.gif")], check=True)


if __name__ == "__main__":
    main()
