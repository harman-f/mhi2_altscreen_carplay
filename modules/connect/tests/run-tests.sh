#!/bin/sh
# Host-Tests Connect-Modul. Aufruf aus beliebigem Verzeichnis im Repo. Ergebnisse: tests/results-*.txt
# Voraussetzung: docker, Image mibr-hosttest:latest (mksh, mawk, python3, sha256sum).
D=$(cd "$(dirname "$0")/.." && pwd)
PKG=${CONNECT_PKG:-$(cd "$D/../../java-gate-patch/packages/mibr-v2f1" && pwd)}   # CONNECT_PKG: folder with the three v2f.1 JARs + v2f1-gate.ksh
export MSYS_NO_PATHCONV=1
docker run --rm -v "$D:/m:ro" -v "$PKG:/pay:ro" mibr-hosttest:latest python3 -I /m/tests/validate_registry.py /m/menu.registry.json > "$D/tests/results-registry.txt" 2>&1; echo "registry rc=$?"
docker run --rm -v "$D:/m:ro" -v "$PKG:/pay:ro" mibr-hosttest:latest bash /m/tests/connect-mock-in-container.sh > "$D/tests/results-ksh-mock.txt" 2>&1; echo "mock rc=$?"
for f in results-registry results-ksh-mock; do tail -n 1 "$D/tests/$f.txt"; done
