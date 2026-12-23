#!/bin/sh
# Builds build/einktap.apk inside Docker, so nothing is installed on the host.
#
# The container is linux/amd64 because the Makefile fetches Google's Linux
# aapt2, which is x86_64 only; Docker Desktop emulates it on Apple silicon.
# The toolchain (.tools/) and debug.keystore land in the repo like a normal
# build, so later runs skip the downloads and keep the same signing key.
#
# Usage: ./docker-compile.sh [make targets...]   (default: all)
set -eu

IMAGE=einktap-build
REPO=$(cd "$(dirname "$0")" && pwd)

docker build --platform linux/amd64 -t "$IMAGE" - <<'EOF'
FROM eclipse-temurin:17-jdk
RUN apt-get update \
 && apt-get install -y --no-install-recommends make curl git \
 && rm -rf /var/lib/apt/lists/*
EOF

# Run as the host user so build output is not owned by root. The repo is
# mounted from another owner's point of view, so git needs safe.directory to
# read the commit hash and count that the Makefile uses for the version.
docker run --rm --platform linux/amd64 \
    --user "$(id -u):$(id -g)" \
    -e HOME=/tmp \
    -e GIT_CONFIG_COUNT=1 \
    -e GIT_CONFIG_KEY_0=safe.directory \
    -e GIT_CONFIG_VALUE_0='*' \
    -v "$REPO":/src -w /src \
    "$IMAGE" make "$@"
