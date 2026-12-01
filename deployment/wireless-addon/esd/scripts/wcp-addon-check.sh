#!/bin/sh
# GEM action: Add-on check. Independent entry point (see wcp-common.sh).
WCP_NAME=addon-check
WCP_LOGMODE=readonly
case $0 in */*) _wd=${0%/*} ;; *) _wd=. ;; esac
. "$_wd/wcp-common.sh" || exit 1
wcp_open_log
# Read-only plan of the add-on installer: verifies the add-on files and the external manifest and
# reports what would change. Writes nothing on the unit.
wcp_need_installer
wcp_installer --check
wcp_done $?
