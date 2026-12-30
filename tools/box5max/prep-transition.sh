#!/bin/bash
set -euo pipefail
python3 -m pip install --disable-pip-version-check --only-binary=:all: --no-deps --target lab_deps --python-version 3.12 --abi cp312 --require-hashes -r tools/box5max/probe-requirements.txt
export PYTHONPATH="$PWD/lab_deps"
/usr/bin/python3 -c 'import PIL.Image;print(PIL.__version__)'
export PATH="$PWD/lab_bin:$PATH"
mkdir -p lab_bin
ln -s "$(find "$PWD/lab_deps/imageio_ffmpeg/binaries" -type f -name 'ffmpeg-linux*' | head -1)" lab_bin/ffmpeg
ffmpeg -version
# The transition job only needs AVC.
sed -e 's/for codec in 264 265/for codec in 264/' -e '/^ffmpeg .*hls_playlist_type/d' tools/box5max/media.sh | bash -e
