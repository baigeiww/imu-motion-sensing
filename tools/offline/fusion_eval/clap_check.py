"""Check retimed s2 against calibration audio only. Never used for detection."""
import shutil
import subprocess
import sys
import tempfile
import zipfile
from contextlib import contextmanager
from pathlib import Path

import numpy as np

from imu_eval import DATA, HERE, SKIP

sys.path.insert(0, str(HERE.parent))
import audio_taps


@contextmanager
def decoder():
    installed = shutil.which('ffmpeg')
    if installed:
        yield installed
        return
    # Local macOS fallback. Extract only the installed FFmpeg runtime, in our directory.
    lib = Path('/Applications/Android Studio.app/Contents/plugins/android/lib')
    jar = next(lib.glob('ffmpeg-*-macosx-arm64.jar'))
    with tempfile.TemporaryDirectory(dir=HERE) as tmp, zipfile.ZipFile(jar) as z:
        for name in z.namelist():
            if name.endswith(('/ffmpeg', '.dylib')) and '/libjni' not in name:
                dest = Path(tmp)/Path(name).name
                dest.write_bytes(z.read(name))
                dest.chmod(0o755)
        yield str(Path(tmp)/'ffmpeg')


def check(signals):
    results = {}
    with decoder() as ffmpeg:
        for session, end in SKIP.items():
            s = signals[session, 'right']
            sr = 16000
            # Place audio at its MP4 presentation time, including initial silence.
            cmd = [ffmpeg, '-v', 'error', '-copyts', '-i', str(DATA/session/'video.mp4'),
                   '-t', str(end), '-af', f'aresample={sr}:first_pts=0', '-ac', '1',
                   '-f', 's16le', '-']
            x = np.frombuffer(subprocess.check_output(cmd), dtype='<i2') / 32768.
            env, d, hop = audio_taps.envelope(x, sr)
            mask = ~s.use
            taps = audio_taps.detect_imu_taps(s.ns[mask], s.acc[mask], 2.5)
            results[session] = {ratio: audio_taps.sync_sensor(
                (env, d, sr, hop), taps, s.t0, tol=.025, impulse_ratio=ratio) for ratio in (8, 5)}
    return results


if __name__ == '__main__':
    from imu_eval import inputs
    for k, r in check(inputs()[2]).items():
        print(k, r)
