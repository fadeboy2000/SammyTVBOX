#!/bin/bash
set -euo pipefail
mkdir -p gray
lab_bin/ffmpeg -v error -i media/short264.mp4 -vf hue=s=0 -c:v libx264 -threads 2 -g 48 -crf 27 -preset ultrafast -pix_fmt yuv420p -c:a copy gray/short.mp4
(cd gray && ../lab_bin/ffmpeg -v error -stream_loop 19 -i short.mp4 -t 120 -c copy -hls_playlist_type vod -hls_time 2 -hls_list_size 0 -hls_segment_filename seg%03d.ts index.m3u8)
