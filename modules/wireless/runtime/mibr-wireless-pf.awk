# mibr-wireless-pf.awk - packet-filter transform for the optional native wireless module.
#
# Inserts the wireless CarPlay allowances for the unit's own hotspot interface ($wlan_if) into one stock pf profile
# (pf.conf, pf.ecm0.conf, pf.mlan0.conf, pf.ppp0.conf), immediately before the stock rule
#     block in quick on $wlan_if from any to ($wlan_if)
# which would otherwise stop the phone on the access point from reaching the receiver. Every inserted line sits
# between a begin and an end marker, so the same program can take the block out again.
#
# Usage: awk -v mode=add    -f mibr-wireless-pf.awk stock-profile   > patched
#        awk -v mode=remove -f mibr-wireless-pf.awk patched-profile > stock
#
# add:    exactly ONE line may be the stock block rule and no marker may exist yet. Anything else (no match, several
#         matches, markers already present) ends with exit 1 and the caller writes nothing.
# remove: exactly ONE well-formed begin..end block must exist; it is dropped, every other line is copied unchanged.
# Optional -v uplink=1 additionally handles the LTE uplink block: add inserts, between its own begin and end markers,
#     anchor "mibr_uplink"
# immediately before the FIRST line whose fields are "anchor dns_data" (exit 1 when there is none, or the markers exist
# already); remove drops that block as well (exactly one well-formed block). The rules of that anchor are loaded by the
# caller (pfctl -a mibr_uplink -f). Without uplink=1 the program behaves exactly as described above.
# Optional -v wlan=1 handles a third block the same way (option wlansim): between its own begin and end markers
#     anchor "mibr_wlan"
# directly after the uplink block, before the same first "anchor dns_data" line (exit 1 without one, markers present on
# add, not exactly one block on remove). The rules of that anchor (route-to mlan0) are loaded by the caller
# (pfctl -a mibr_wlan -f). Without wlan=1 nothing of this exists and the output is byte-identical.
# With -v wl=0 the uap0 block is left out (add) / not required (remove): used when only the LTE block is wanted (wireless
# module off). Unset, the wireless block is handled as always.
# Nothing else is touched. A line ending with CR (CRLF profile) gets the same ending on every inserted line.
BEGIN {
    if (mode != "add" && mode != "remove") { print "mode must be add or remove" > "/dev/stderr"; exit 2 }
    anchor = "block in quick on $wlan_if from any to ($wlan_if)"
    mbegin = "# MIBR-WIRELESS-PF-BEGIN (uap0 allowances for wireless CarPlay)"
    mend = "# MIBR-WIRELESS-PF-END"
    nrules = 5
    rule[1] = "pass in quick on $wlan_if inet proto udp from any to 224.0.0.251 port 5353 allow-opts queue(control_out, control_ack)"
    rule[2] = "pass in quick on $wlan_if inet6 proto udp from any to FF02::FB port 5353 allow-opts queue(control_out, control_ack)"
    rule[3] = "pass in quick on $wlan_if proto tcp from any to ($wlan_if) port { 5000:5001, 5010, 6000:6001, 6032, 6200 } keep state allow-opts queue(control_out, control_ack)"
    rule[4] = "pass in quick on $wlan_if proto tcp from any to ($wlan_if) port { 6030:6031, 6100, 7000:7001, 7100 } keep state allow-opts queue(video_out, video_ack)"
    rule[5] = "pass in quick on $wlan_if proto udp from any to ($wlan_if) port { 5001, 5020, 5353, 6000:6003, 6010:6011, 6020:6021, 7010:7011, 7070:7071 } keep state allow-opts queue(audio_out, audio_ack)"
    hits = 0; marks = 0; inblock = 0; blocks = 0; bad = 0
    ubegin = "# MIBR-WIRELESS-UPLINK-BEGIN (LTE uplink anchor for the mibr_uplink rules)"
    uend = "# MIBR-WIRELESS-UPLINK-END"
    uline = "anchor \"mibr_uplink\""
    up = (uplink == 1)
    wbegin = "# MIBR-WIRELESS-WLANSIM-BEGIN (WLAN alongside SIM anchor for the mibr_wlan rules)"
    wend = "# MIBR-WIRELESS-WLANSIM-END"
    wline = "anchor \"mibr_wlan\""
    wn = (wlan == 1)
    whits = 0; wmarks = 0; win = 0; wblocks = 0; wbad = 0
    wlon = (wl != "0")
    uhits = 0; umarks = 0; uin = 0; ublocks = 0; ubad = 0
}
{
    line = $0
    cr = ""
    body = line
    if (substr(body, length(body)) == "\r") { cr = "\r"; body = substr(body, 1, length(body) - 1) }
    sub(/[ \t]+$/, "", body)
    if (up || wn) {
        if (up && body == ubegin) {
            umarks++
            if (mode == "remove") {
                if (uin || win || inblock) ubad = 1
                uin = 1; ublocks++
                next
            }
        }
        if (wn && body == wbegin) {
            wmarks++
            if (mode == "remove") {
                if (uin || win || inblock) wbad = 1
                win = 1; wblocks++
                next
            }
        }
        if (uin) {
            if (body == uend) { uin = 0; umarks++ }
            next
        }
        if (win) {
            if (body == wend) { win = 0; wmarks++ }
            next
        }
        if (up && body == uend) umarks++
        if (wn && body == wend) wmarks++
        if (mode == "add" && uhits == 0 && whits == 0) {
            nf = split(body, uf, /[ \t]+/)
            if (uf[1] == "") { for (k = 1; k < nf; k++) uf[k] = uf[k + 1]; nf-- }
            if (nf >= 2 && uf[1] == "anchor" && uf[2] == "dns_data") {
                if (up) {
                    uhits++
                    print ubegin cr
                    print uline cr
                    print uend cr
                }
                if (wn) {
                    whits++
                    print wbegin cr
                    print wline cr
                    print wend cr
                }
            }
        }
    }
    if (body == mbegin) {
        marks++
        if (mode == "remove") {
            if (inblock) bad = 1
            inblock = 1; blocks++
            next
        }
    }
    if (inblock) {
        if (body == mend) { inblock = 0; marks++ }
        next
    }
    if (body == mend) marks++
    if (wlon && mode == "add" && body == anchor) {
        hits++
        print mbegin cr
        for (i = 1; i <= nrules; i++) print rule[i] cr
        print mend cr
    }
    print line
}
END {
    if (mode == "add") {
        if ((wlon && hits != 1) || marks != 0) exit 1
        if (up && (uhits != 1 || umarks != 0)) exit 1
        if (wn && (whits != 1 || wmarks != 0)) exit 1
    } else {
        if (wlon && (blocks != 1 || marks != 2 || inblock || bad)) exit 1
        if (up && (ublocks != 1 || umarks != 2 || uin || ubad)) exit 1
        if (wn && (wblocks != 1 || wmarks != 2 || win || wbad)) exit 1
    }
}
