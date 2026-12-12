#!/usr/bin/env bash
# Cut the three podcast episodes from the dataset's long track and render the
# feed (DOCKER-013). Runs INSIDE the one-shot "feed-prep" container of
# aux/compose.yaml (the dataset generator image, which has ffmpeg); it is not
# meant to be run on the host. Idempotent: every start rewrites the same files.
#
# Environment (set by compose.yaml):
#   SOURCE_FILE    the 12-minute track (dataset id t-long-01)
#   TEMPLATE       feed.xml.template
#   OUT_DIR        folder served by the feed service
#   FEED_BASE_URL  host part of every URL in the feed, no trailing slash
set -euo pipefail

SOURCE_FILE="${SOURCE_FILE:?SOURCE_FILE is not set}"
TEMPLATE="${TEMPLATE:?TEMPLATE is not set}"
OUT_DIR="${OUT_DIR:?OUT_DIR is not set}"
FEED_BASE_URL="${FEED_BASE_URL:?FEED_BASE_URL is not set}"
FEED_BASE_URL="${FEED_BASE_URL%/}"

# Three equal cuts of the 720 s track.
EPISODE_SECONDS=240
EPISODE_DURATION="00:04:00"

[ -f "$SOURCE_FILE" ] ||
  {
    echo "make-feed: the long track is missing: run tools/api-compat/dataset/generate.sh first" >&2
    exit 1
  }
[ -f "$TEMPLATE" ] || {
  echo "make-feed: the feed template is missing" >&2
  exit 1
}
case "$FEED_BASE_URL" in
  *'|'* | *'&'*) echo "make-feed: FEED_BASE_URL must not contain | or &" >&2; exit 1 ;;
esac

mkdir -p "$OUT_DIR"

lengths=()
for n in 1 2 3; do
  file="$OUT_DIR/episode-$n.mp3"
  # Stream copy: no re-encoding, so the bytes are the same on every run.
  # The tags are dropped on purpose: the feed carries the titles.
  ffmpeg -hide_banner -loglevel error -y \
    -ss "$(((n - 1) * EPISODE_SECONDS))" -t "$EPISODE_SECONDS" -i "$SOURCE_FILE" \
    -vn -map_metadata -1 -c:a copy "$file.tmp.mp3"
  mv "$file.tmp.mp3" "$file"
  lengths+=("$(wc -c <"$file" | tr -d ' ')")
done

sed \
  -e "s|@FEED_BASE_URL@|$FEED_BASE_URL|g" \
  -e "s|@EP1_LENGTH@|${lengths[0]}|g" \
  -e "s|@EP2_LENGTH@|${lengths[1]}|g" \
  -e "s|@EP3_LENGTH@|${lengths[2]}|g" \
  -e "s|@EP_DURATION@|$EPISODE_DURATION|g" \
  "$TEMPLATE" >"$OUT_DIR/feed.xml.tmp"
mv "$OUT_DIR/feed.xml.tmp" "$OUT_DIR/feed.xml"

# The nginx container reads these as another user.
chmod -R a+rX "$OUT_DIR"

echo "make-feed: wrote feed.xml and 3 episodes (${lengths[0]}, ${lengths[1]}, ${lengths[2]} bytes) for $FEED_BASE_URL"
