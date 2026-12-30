#!/bin/bash
set -euo pipefail
mkdir -p media
# Repeat a short silent test pattern into one long seekable movie. No APK restarts.
ffmpeg -v error -f lavfi -i testsrc2=size=1280x720:rate=24:duration=24 -f lavfi -i anullsrc=r=48000:cl=stereo -t 24 -map 0:v -map 1:a -c:v libx264 -threads 2 -preset veryfast -b:v 620k -maxrate 870k -bufsize 1200k -g 48 -bf 0 -pix_fmt yuv420p -c:a aac -y media/loop.mp4
ffmpeg -v error -stream_loop 650 -i media/loop.mp4 -c copy -t 15300 -movflags +faststart -y media/v264.mp4
ffprobe -v error -show_entries format=duration,size -of csv=p=0 media/v264.mp4
