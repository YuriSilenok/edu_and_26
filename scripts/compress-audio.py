"""Encode generated WAV speech to app-ready Ogg Vorbis; original WAVs stay local."""
import argparse, concurrent.futures, pathlib, shutil, subprocess
p=argparse.ArgumentParser();p.add_argument('--ffmpeg',default=shutil.which('ffmpeg'));args=p.parse_args()
if not args.ffmpeg:p.error('Supply --ffmpeg with the encoder executable path')
root=pathlib.Path(__file__).resolve().parents[1]/'android/src/main/assets/audio/ru'
def encode(path):
    subprocess.run([args.ffmpeg,'-nostdin','-loglevel','error','-y','-i',str(path),'-c:a','libvorbis','-q:a','0',str(path.with_suffix('.ogg'))],check=True)
with concurrent.futures.ThreadPoolExecutor(max_workers=4) as pool:list(pool.map(encode,root.glob('*.wav')))
print('Encoded bundled speech to Ogg Vorbis.')
