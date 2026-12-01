#!/bin/sh
# GEM action: Wireless on. Independent entry point (see wcp-common.sh).
WCP_NAME=on
WCP_LOGMODE=mutating
case $0 in */*) _wd=${0%/*} ;; *) _wd=. ;; esac
. "$_wd/wcp-common.sh" || exit 1
wcp_open_log
# Wireless on: main display, cluster map (alt111, config/wireless.conf) and the HMI jar list.
wcp_need_rt
echo "Wireless on: $RT on"
wcp_on_apply
wcp_done $?
