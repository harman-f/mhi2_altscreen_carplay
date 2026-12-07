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
}
{
    line = $0
    cr = ""
    body = line
    if (substr(body, length(body)) == "\r") { cr = "\r"; body = substr(body, 1, length(body) - 1) }
    sub(/[ \t]+$/, "", body)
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
    if (mode == "add" && body == anchor) {
        hits++
        print mbegin cr
        for (i = 1; i <= nrules; i++) print rule[i] cr
        print mend cr
    }
    print line
}
END {
    if (mode == "add") {
        if (hits != 1 || marks != 0) exit 1
    } else {
        if (blocks != 1 || marks != 2 || inblock || bad) exit 1
    }
}
