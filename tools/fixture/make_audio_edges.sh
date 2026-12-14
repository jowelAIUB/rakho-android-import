#!/usr/bin/env bash
# The fixture's five clips with their audio as phones and messengers deliver it (issue #66):
#   audio-1 mono 44.1 kHz, audio-2 5.1 48 kHz, audio-3 no audio track, audio-4 stereo 44.1 kHz,
#   audio-5 unchanged. Video is copied, so the frame counters, flashes and clicks stay.
# Usage: tools/fixture/make_audio_edges.sh <fixture dir> <output dir>
set -euo pipefail
in=$1; out=$2
ffmpeg -v error -y -i "$in/clip1-avc.mp4" -c:v copy -c:a aac -ac 1 -ar 44100 "$out/audio-1.mp4"
ffmpeg -v error -y -i "$in/clip2-avc.mp4" -c:v copy -c:a aac -ac 6 -ar 48000 "$out/audio-2.mp4"
ffmpeg -v error -y -i "$in/clip3-avc.mp4" -c:v copy -an "$out/audio-3.mp4"
ffmpeg -v error -y -i "$in/clip4-avc.mp4" -c:v copy -c:a aac -ac 2 -ar 44100 "$out/audio-4.mp4"
cp "$in/clip5-avc.mp4" "$out/audio-5.mp4"
