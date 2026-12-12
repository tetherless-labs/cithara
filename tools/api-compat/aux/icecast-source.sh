#!/usr/bin/env bash
# Icecast source for the test radio (DOCKER-013): loops a generated file into
# the mount /test.ogg of the "radio" service. Runs INSIDE the "radio-source"
# container of aux/compose.yaml (the dataset generator image, which has
# ffmpeg); it is not meant to be run on the host.
#
# The source is the dataset's 12-minute track, read in real time (-re) and
# restarted from the start when it ends (-stream_loop -1), encoded to Ogg
# Vorbis. If Icecast is not up yet, or drops the source, the script waits and
# connects again.
#
# Environment (set by compose.yaml):
#   SOURCE_FILE              the file to loop
#   ICECAST_SOURCE_PASSWORD  test-only password of the "source" user
#   ICECAST_HOST, ICECAST_PORT, ICECAST_MOUNT   where to connect
# The password goes to ffmpeg as an option, not in the URL, so that it does
# not appear in ffmpeg's messages. The user name is "source", the default of
# ffmpeg's icecast protocol (it has no option for it).
set -euo pipefail

SOURCE_FILE="${SOURCE_FILE:?SOURCE_FILE is not set}"
ICECAST_SOURCE_PASSWORD="${ICECAST_SOURCE_PASSWORD:?ICECAST_SOURCE_PASSWORD is not set}"
ICECAST_HOST="${ICECAST_HOST:-radio}"
ICECAST_PORT="${ICECAST_PORT:-8000}"
ICECAST_MOUNT="${ICECAST_MOUNT:-/test.ogg}"

[ -f "$SOURCE_FILE" ] || {
  echo "icecast-source: the file to loop is missing: run tools/api-compat/dataset/generate.sh first" >&2
  exit 1
}

echo "icecast-source: sending ${SOURCE_FILE##*/} to ${ICECAST_HOST}:${ICECAST_PORT}${ICECAST_MOUNT}"
while true; do
  # A non-zero exit is normal while Icecast starts: try again.
  ffmpeg -hide_banner -loglevel warning -nostdin \
    -re -stream_loop -1 -i "$SOURCE_FILE" \
    -vn -map_metadata -1 -c:a libvorbis -b:a 64k \
    -f ogg -content_type application/ogg \
    -password "$ICECAST_SOURCE_PASSWORD" \
    -ice_name "Cithara test radio" -ice_description "Generated tones, test only" \
    "icecast://${ICECAST_HOST}:${ICECAST_PORT}${ICECAST_MOUNT}" || true
  echo "icecast-source: the stream stopped, reconnecting in 2 s" >&2
  sleep 2
done
