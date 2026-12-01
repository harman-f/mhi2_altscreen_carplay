#!/bin/sh
# GEM action: Stage A on. Independent entry point (see wcp-common.sh).
WCP_NAME=stage-a-on
WCP_LOGMODE=mutating
case $0 in */*) _wd=${0%/*} ;; *) _wd=. ;; esac
. "$_wd/wcp-common.sh" || exit 1
wcp_open_log
# Stage A: main display. The runtime script owns every flag and process; this action only asks for it.
wcp_need_rt
echo "Stage A on (main display): $RT stage-a on"
wcp_run "$SHB" "$RT" stage-a on
wcp_done $?
