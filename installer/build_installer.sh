#!/bin/sh
# Build bin/ISO226Loudness-Setup-v<N>.exe with NSIS (apt install nsis). Run apo/build_setup.sh first.
set -e
cd "$(dirname "$0")"
makensis -V2 -DVERSION="${1:-14}" iso226.nsi
