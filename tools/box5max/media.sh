#!/bin/bash
set -euo pipefail
mkdir -p media
cd media
for codec in 264 265; do
  size=1280x720
  args=(-threads 2)
  if [ "$codec" = 265 ]; then size=1920x1080; args+=(-x265-params "pools=2:frame-threads=2:log-level=error" -tag:v hvc1); fi
  ffmpeg -hide_banner -loglevel error -y -f lavfi -i "testsrc2=size=$size:rate=24:duration=6" -f lavfi -i anullsrc=r=48000:cl=stereo -t 6 -c:v libx$codec -g 48 -crf 27 -preset ultrafast "${args[@]}" -c:a aac -pix_fmt yuv420p short$codec.mp4
  ffmpeg -hide_banner -loglevel error -y -stream_loop 19 -i short$codec.mp4 -t 120 -c copy -movflags +faststart v$codec.mp4
done
ffmpeg -hide_banner -loglevel error -y -i v264.mp4 -c copy -hls_playlist_type vod -hls_time 2 -hls_list_size 0 -hls_segment_filename 'seg%03d.ts' index.m3u8
