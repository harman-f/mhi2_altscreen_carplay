#!/bin/sh
# GEM action: Stage A2 on. Independent entry point (see wcp-common.sh).
WCP_NAME=stage-a2-on
WCP_LOGMODE=mutating
case $0 in */*) _wd=${0%/*} ;; *) _wd=. ;; esac
. "$_wd/wcp-common.sh" || exit 1
wcp_open_log
# Stage A2: stage A plus the instrument cluster (VC) feed through the existing MIBR pipeline.
wcp_need_rt
echo "Stage A2 on (main display + VC): $RT stage-a2 on"
wcp_run "$SHB" "$RT" stage-a2 on
wcp_done $?
