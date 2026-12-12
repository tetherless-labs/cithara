#!/usr/bin/env bash
# Generate the test dataset described by spec.yaml into out/ (DOCKER-003), or verify that
# out/ is what the spec and the pinned generator produce.
# Works with bash 3.2 (macOS) and Linux. Needs Docker; reads nothing from the network at
# run time (the image build reads Docker Hub and the Debian snapshot archive).
set -euo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
SPEC="$HERE/spec.yaml"
OUT="${DATASET_OUT:-$HERE/out}"
PLATFORM="${DATASET_PLATFORM:-}"

usage() {
  cat <<EOF
Usage: generate.sh [generate | verify | image]

  generate   (default) build the generator image if needed, write out/music/ and
             out/manifest.json, validate the manifest against manifest.schema.json
  verify     re-hash out/, regenerate into a temporary folder inside out/ and compare the
             two manifests (bytes, or decoded content for files marked "decoded")
  image      only build the generator image

Environment (all optional):
  DATASET_PLATFORM  docker platform to build and run for, e.g. linux/amd64 (emulated on
                    arm64: slow). Default: the native one.
  DATASET_OUT       output folder. Default: $HERE/out
                    (git-ignored; must be somewhere Docker may bind-mount)

Containers and images created here are all named cithara-test-dataset-gen...
EOF
}

die() {
  echo "error: $*" >&2
  exit 1
}

command -v docker >/dev/null 2>&1 || die "docker not found"

# Dataset version = dataset.version in spec.yaml (the image tag follows it).
VERSION="$(awk '/^dataset:/ {f = 1; next} f && /^[[:space:]]+version:/ {print $2; exit}' "$SPEC")"
case "$VERSION" in
  '' | *[!0-9]*) die "cannot read dataset.version from $SPEC" ;;
esac

TAG="$VERSION"
platform_args=()
if [ -n "$PLATFORM" ]; then
  platform_args=(--platform "$PLATFORM")
  TAG="$VERSION-${PLATFORM#*/}"
fi
IMAGE="cithara-test-dataset-gen:$TAG"

build_image() {
  local ctx
  ctx="$(mktemp -d)"
  # An empty build context: the Dockerfile copies nothing in.
  docker build ${platform_args[@]+"${platform_args[@]}"} -t "$IMAGE" -f "$HERE/Dockerfile" "$ctx"
  rmdir "$ctx"
}

ensure_image() {
  if ! docker image inspect "$IMAGE" >/dev/null 2>&1; then
    build_image
  fi
}

# run_gen <extra docker args...> -- <generate.py args...>
# The spec folder is mounted read-only at /dataset, with no network; files are written as
# the calling user.
run_gen() {
  local dargs=()
  while [ "$#" -gt 0 ] && [ "$1" != "--" ]; do
    dargs+=("$1")
    shift
  done
  shift
  docker run --rm --name "cithara-test-dataset-gen-run-$$" --network none \
    --user "$(id -u):$(id -g)" ${platform_args[@]+"${platform_args[@]}"} \
    -v "$HERE:/dataset:ro" "${dargs[@]}" "$IMAGE" "$@"
}

cmd_generate() {
  ensure_image
  mkdir -p "$OUT"
  run_gen -v "$OUT:/out" -- build --spec /dataset/spec.yaml --out /out
  run_gen -v "$OUT:/out" -- validate --manifest /out/manifest.json --schema /dataset/manifest.schema.json
  du -sh "$OUT/music" | awk '{print "output size: " $1}'
  echo "manifest: $OUT/manifest.json"
}

cmd_verify() {
  [ -f "$OUT/manifest.json" ] || die "no $OUT/manifest.json: run generate.sh first"
  ensure_image
  local tmp
  tmp="$(mktemp -d "$OUT/.verify.XXXXXX")"
  # shellcheck disable=SC2064
  trap "rm -rf -- '$tmp'" EXIT
  echo "1/3 out/ against its own manifest"
  run_gen -v "$OUT:/out:ro" -- validate --manifest /out/manifest.json --schema /dataset/manifest.schema.json
  echo "2/3 regenerating into $tmp"
  run_gen -v "$tmp:/out" -- build --spec /dataset/spec.yaml --out /out
  echo "3/3 comparing manifests"
  run_gen -v "$OUT:/ref:ro" -v "$tmp:/new:ro" -- compare /ref/manifest.json /new/manifest.json --report
  echo "verify: OK"
}

case "${1:-generate}" in
  generate) cmd_generate ;;
  verify) cmd_verify ;;
  image) build_image ;;
  -h | --help | help) usage ;;
  *)
    usage >&2
    exit 2
    ;;
esac
