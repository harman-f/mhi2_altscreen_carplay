# framework-si.awk - framework.json transform for the optional native wireless module.
#
# Replaces the stock smartphone_integrator exec value with the module's wrapper script. The wrapper falls through to
# the stock program unless the module is switched on and every hash matches (see mibr-wireless-si.ksh). The stock file is never shipped, only this transform.
#
# Usage: awk -f framework-si.awk stock-framework.json > patched
#
# Exactly ONE line may carry the stock value, and it must sit in an exec entry; anything else (no match,
# several matches, a value that is not in an exec entry) ends with exit 1 and the installer writes nothing.
# Nothing else is touched: every other line is copied unchanged.
BEGIN {
    stock = "\"./bin/apps/smartphone_integrator\""
    wrapper = "\"/mnt/app/root/mibr/addons/wireless/bin/mibr-wireless-si.ksh\""
    hits = 0; bad = 0
}
{
    line = $0
    p = index(line, stock)
    if (p > 0) {
        pre = substr(line, 1, p - 1)
        post = substr(line, p + length(stock))
        if (index(post, stock) > 0) bad = 1
        if (index(pre, "exec") == 0) bad = 1
        hits++
        line = pre wrapper post
    }
    print line
}
END {
    if (hits != 1 || bad) exit 1
}
