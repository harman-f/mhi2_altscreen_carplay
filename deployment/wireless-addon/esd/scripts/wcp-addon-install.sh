#!/bin/sh
# GEM action: Add-on install. Independent entry point (see wcp-common.sh).
WCP_NAME=addon-install
WCP_LOGMODE=mutating
case $0 in */*) _wd=${0%/*} ;; *) _wd=. ;; esac
. "$_wd/wcp-common.sh" || exit 1
wcp_open_log
# Installs the add-on (files, /mnt/ota/libbtwcp.so, connectivity.json wrapper entry). The add-on stays OFF.
# The installer re-checks everything first and writes nothing when any check fails.
wcp_need_installer
echo "Add-on INSTALL (changes connectivity.json; backup goes to the SD)"
wcp_installer --apply
wcp_done $?
