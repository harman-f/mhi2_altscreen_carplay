# iap2-vehicle.awk - mm-ipod iap2.cfg vehicle transform.
#
# Announces the PASCD vehicle speed sentence and the VehicleStatus component (range, outside
# temperature, range warning) in the CarPlay Identify of the head unit's iAP2 configuration:
#   (a) [location] types=GPGGA,GPRMC  becomes  types=GPGGA,GPRMC,PASCD
#   (b) the eight commented stock lines of the vehicle block (";[vehicle]" ... ";statustypes=...")
#       become the active section [vehicle] with infoid=1235, statusid=1236 (to avoid a collision
#       with the Location id 1234), engine=gas and statustypes=range,outsidetemp,rangewarn.
# The engine type defaults to gas; modules/broker/runtime/mibr-control/mibr-engine.ksh can change
# it later. Every other line is kept byte-for-byte and the line count is unchanged. No OEM bytes
# are shipped: the installer applies this transform only to verified stock bytes and checks the
# result hash; a restore uses the stock backup, as for the other variants.
#
# Usage: awk -f iap2-vehicle.awk stock-iap2.cfg > patched
# Exit codes: 3 = the [location] types line or the eight-line vehicle block not found exactly once,
#             4 = input already has an active [vehicle] section or an active types line with
#                 PASCD (already patched or foreign; never patch twice).
# Pure awk (no gawk extensions): runs on gawk 3.1.5 and POSIX awk. The input is buffered, so
# nothing is printed on a failure.
BEGIN {
    blk[1] = ";[vehicle]"
    blk[2] = ";enable=yes"
    blk[3] = ";infoid=1234"
    blk[4] = ";infoname=Vehicle Information"
    blk[5] = ";infoengine=gasoline,electric,diesel,cng"
    blk[6] = ";statusid=1234"
    blk[7] = ";statusname=Vehicle Status"
    blk[8] = ";statustypes=range,outsidetemp,insidetemp,rangewarn"
    rep[1] = "[vehicle]"
    rep[2] = "enable=yes"
    rep[3] = "infoid=1235"
    rep[4] = "infoname=Vehicle Information"
    rep[5] = "engine=gas"
    rep[6] = "statusid=1236"
    rep[7] = "statusname=Vehicle Status"
    rep[8] = "statustypes=range,outsidetemp,rangewarn"
    nl = 0; sect = ""; ntypes = 0; foreign = 0
}
{
    line[++nl] = $0
    if ($0 ~ /^\[[^]]*\]/) {
        sect = $0
        sub(/\].*$/, "]", sect)
        if (sect == "[vehicle]") foreign = 1
    }
    if ($0 ~ /^types=.*PASCD/) foreign = 1
    if (sect == "[location]" && $0 == "types=GPGGA,GPRMC") { ntypes++; tline = nl }
}
END {
    if (foreign) exit 4
    nblk = 0
    for (i = 1; i + 7 <= nl; i++) {
        ok = 1
        for (k = 1; k <= 8; k++) if (line[i + k - 1] != blk[k]) { ok = 0; break }
        if (ok) { nblk++; bstart = i }
    }
    if (ntypes != 1 || nblk != 1) exit 3
    for (i = 1; i <= nl; i++) {
        if (i == tline) print line[i] ",PASCD"
        else if (i >= bstart && i < bstart + 8) print rep[i - bstart + 1]
        else print line[i]
    }
}
