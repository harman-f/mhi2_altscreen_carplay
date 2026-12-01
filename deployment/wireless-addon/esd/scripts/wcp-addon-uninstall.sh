#!/bin/sh
# GEM action: Add-on uninstall. Independent entry point (see wcp-common.sh).
WCP_NAME=addon-uninstall
WCP_LOGMODE=mutating
case $0 in */*) _wd=${0%/*} ;; *) _wd=. ;; esac
. "$_wd/wcp-common.sh" || exit 1
wcp_open_log
# Removes the add-on completely: stops the runtime, restores connectivity.json from the SD backup,
# removes the add-on files, /mnt/ota/libbtwcp.so and the runtime flags.
wcp_need_installer
echo "Add-on UNINSTALL (needs the SD that holds the backups)"
wcp_installer --uninstall
wcp_done $?
