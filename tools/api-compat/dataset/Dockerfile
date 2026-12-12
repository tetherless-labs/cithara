# Pinned generator image for the test dataset (DOCKER-003). Built by generate.sh with an
# empty build context: nothing is copied in; generate.py and spec.yaml are mounted at run time.
#
# Why pinned: the dataset's hashes are only stable with a fixed encoder, so everything that
# touches the bytes is fixed:
#   - the base image by digest (the multi-architecture index, so arm64 and amd64 agree);
#   - the Debian archive by snapshot date: every package, dependencies included, is the
#     version that was current at that moment, so a rebuild months later is the same image;
#   - the packages that matter by exact version, so a changed snapshot date fails loudly
#     instead of moving the encoders.
# Python libraries come from the same snapshot as Debian packages (python3-mutagen,
# python3-yaml, python3-jsonschema) rather than from PyPI: one pinned source with the
# same version on arm64 and amd64.
#
# To move to newer tools: change SNAPSHOT and the versions together, regenerate, compare the
# manifests, and raise the dataset version if any hash changed.

# debian:bookworm-slim, multi-architecture index digest (read 2026-11-25).
FROM debian:bookworm-slim@sha256:e67eeead736ff7bbe258ef088bff683635c561b1fcfefad0806c1df4ab49ce0e

ARG SNAPSHOT=20260301T000000Z

ENV LANG=C.UTF-8 \
    PYTHONDONTWRITEBYTECODE=1 \
    PYTHONUNBUFFERED=1

# ca-certificates is not in the slim image: the snapshot is read over plain HTTP, and apt
# verifies the signed Release files with the keyring that ships in the base image.
RUN set -eux; \
    rm -f /etc/apt/sources.list.d/debian.sources /etc/apt/sources.list; \
    echo "deb [check-valid-until=no] http://snapshot.debian.org/archive/debian/${SNAPSHOT} bookworm main" > /etc/apt/sources.list; \
    echo "deb [check-valid-until=no] http://snapshot.debian.org/archive/debian-security/${SNAPSHOT} bookworm-security main" >> /etc/apt/sources.list; \
    apt-get -o Acquire::Check-Valid-Until=false -o Acquire::Retries=5 update; \
    DEBIAN_FRONTEND=noninteractive apt-get install -y --no-install-recommends \
        ffmpeg=7:5.1.8-0+deb12u1 \
        python3=3.11.2-1+b1 \
        python3-yaml=6.0-3+b2 \
        python3-mutagen=1.46.0-1 \
        python3-jsonschema=4.10.3-1 \
        fonts-dejavu-core=2.37-6; \
    rm -rf /var/lib/apt/lists/*; \
    ffmpeg -hide_banner -encoders 2>/dev/null | grep -E 'libmp3lame|libvorbis|libopus|wmav2| aac |flac' >/dev/null

WORKDIR /dataset
USER nobody
ENTRYPOINT ["python3", "/dataset/generate.py"]
