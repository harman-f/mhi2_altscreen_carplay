/*
 * SPDX-License-Identifier: GPL-3.0-only
 *
 * Bluetooth wake decisions for the native wireless daemon (pure logic, no OEM classes).
 *
 * Derived from the behaviour of LuKa's CarPlayBtProfileGuard (mib2q-carplay-rgi, pinned commit bfc8da9,
 * GPL-3.0, Copyright (c) 2026 LuKa (@LuKa_dev)): a known CarPlay phone whose DSIBluetooth TrustedDevice shows an
 * active service type (ACL/HFP/A2DP) while no RFCOMM link exists is the cue for an outbound iAP2 attempt; the power
 * state decides MMI standby and the wake after it. Reimplemented for the MIBR menu JAR (CaneTLOTW/M.I.B._Research#194,
 * beta10-hybrid), without LuKa's profile blocking, discoverable beacon and new-phone probe.
 * Written as Java 1.2 source (no generics, no for-each, no StringBuilder).
 */
package de.mibr.hmi;

import java.util.HashSet;
import java.util.Set;

public final class MibrBtWakeLogic {
    /** The daemon ignores a wake that follows the previous one more closely than this (LuKa: BT_WAKE_THROTTLE_MS). */
    static final long WAKE_THROTTLE_MS = 15000L;
    static final long POWER_WAKE_THROTTLE_MS = 2000L;

    /** Result bits of onPowerState / onClampSignal. */
    static final int STANDBY_CHANGED = 1, STANDBY_NOW = 2, WAKE = 4;

    private final int powerOn, powerOnTel, btOn;
    private final Set activeKnown = new HashSet();
    private long lastWakeMs;
    private long lastPowerWakeMs;
    private int lastBtState = -1, lastPowerState = -1, lastClamp = -1;
    private boolean standby;
    private long wakeSeq;

    /** The three OEM constants (DSIPowerManagement.POWERSTATE_ON / POWERSTATE_ON_TEL, DSIBluetooth.BTSTATE_ON). */
    MibrBtWakeLogic(int powerStateOn, int powerStateOnTel, int btStateOn) {
        powerOn = powerStateOn;
        powerOnTel = powerStateOnTel;
        btOn = btStateOn;
    }

    synchronized boolean standby() { return standby; }

    /**
     * Devices of one ATTR_TRUSTEDDEVICES snapshot. Returns the canonical MAC to write into the wake file, or null.
     * A phone is signalled once per "became active" edge; while the preconditions (wireless on, daemon ready, no
     * standby) or the throttle block it, it stays eligible and the next call tries again.
     */
    synchronized String evaluate(String[] addr, int[] active, Set known, Set rfcommActive, boolean wirelessOn,
                                 boolean daemonReady, long now) {
        Set seen = new HashSet();
        String wake = null;
        for (int i = 0; addr != null && active != null && i < addr.length && i < active.length; i++) {
            String mac = canonicalMac(addr[i]);
            if (mac == null || active[i] == 0 || known == null || !known.contains(mac)) continue;
            if (rfcommActive != null && rfcommActive.contains(mac)) { seen.add(mac); continue; }
            if (activeKnown.contains(mac)) { seen.add(mac); continue; }
            if (!wirelessOn || standby || !daemonReady) continue;
            if (wake == null && throttleOpen(now)) {
                wake = mac;
                lastWakeMs = now;
                seen.add(mac);
            }
        }
        activeKnown.clear();
        activeKnown.addAll(seen);
        return wake;
    }

    private boolean throttleOpen(long now) {
        return lastWakeMs == 0L || now < lastWakeMs || now - lastWakeMs >= WAKE_THROTTLE_MS;
    }

    /** True when a "wake=bt" event is due (BT switched off -> on while wireless is enabled). */
    synchronized boolean onBtState(int state, boolean wirelessOn, long now) {
        boolean fire = false;
        if (state != btOn) activeKnown.clear();
        if (lastBtState != -1 && lastBtState != btOn && state == btOn) fire = powerWakeOpen(wirelessOn, now);
        lastBtState = state;
        return fire;
    }

    private boolean powerWakeOpen(boolean wirelessOn, long now) {
        if (!wirelessOn) return false;
        if (lastPowerWakeMs != 0L && now >= lastPowerWakeMs && now - lastPowerWakeMs < POWER_WAKE_THROTTLE_MS) return false;
        lastPowerWakeMs = now;
        lastWakeMs = 0L; /* a power/BT wake restarts the per-phone throttle */
        return true;
    }

    /** ATTR_POWERMANAGEMENTSTATE: only the power state decides standby (clamp S off alone is not standby). */
    synchronized int onPowerState(int state, boolean wirelessOn, long now) {
        int out = 0;
        int prev = lastPowerState;
        lastPowerState = state;
        boolean on = state == powerOn || state == powerOnTel;
        if (prev != -1 && !(prev == powerOn || prev == powerOnTel) && on && powerWakeOpen(wirelessOn, now)) out |= WAKE;
        boolean nextStandby = !on;
        if (nextStandby != standby) {
            standby = nextStandby;
            out |= STANDBY_CHANGED;
        }
        if (standby) out |= STANDBY_NOW;
        return out;
    }

    /** ATTR_CLAMPSIGNAL: clamp S 0 -> 1 is an ignition wake that can precede POWERSTATE_ON, so it leaves standby early. */
    synchronized int onClampSignal(boolean clampS, boolean wirelessOn, long now) {
        int out = 0;
        int next = clampS ? 1 : 0;
        int prev = lastClamp;
        lastClamp = next;
        if (prev == 0 && next == 1) {
            if (powerWakeOpen(wirelessOn, now)) out |= WAKE;
            if (standby) {
                standby = false;
                out |= STANDBY_CHANGED;
            }
        }
        if (standby) out |= STANDBY_NOW;
        return out;
    }

    /** "AA:BB:CC:DD:EE:FF <ms> <seq>\n": the first token is what the daemon's BtWakeWatcher parses. */
    synchronized String wakeLine(String mac, long now) {
        wakeSeq++;
        return mac + " " + now + " " + wakeSeq + "\n";
    }

    /* ---- pure helpers ---- */

    /** "aa:bb:cc:dd:ee:ff" or "AA-BB-..." to upper-case colon form, else null. */
    static String canonicalMac(String raw) {
        if (raw == null) return null;
        String s = raw.trim();
        if (s.length() != 17) return null;
        StringBuffer out = new StringBuffer(17);
        for (int i = 0; i < 17; i++) {
            char c = s.charAt(i);
            if (i % 3 == 2) {
                if (c != ':' && c != '-') return null;
                out.append(':');
            } else {
                if (Character.digit(c, 16) < 0) return null;
                out.append(Character.toUpperCase(c));
            }
        }
        return out.toString();
    }

    /** SDK-order key "bt:06:05:04:03:02:01" (SI/btstack) to the DSIBluetooth form "01:02:03:04:05:06", else null. */
    static String sdkKeyToMac(String key) {
        if (key == null) return null;
        String k = key.trim();
        if (k.length() != 20 || !k.regionMatches(true, 0, "bt:", 0, 3)) return null;
        String m = canonicalMac(k.substring(3));
        if (m == null) return null;
        StringBuffer out = new StringBuffer(17);
        for (int i = 5; i >= 0; i--) {
            out.append(m.substring(i * 3, i * 3 + 2));
            if (i > 0) out.append(':');
        }
        return out.toString();
    }

    /** policy.conf of the native receiver: last_used= and known= are the CarPlay phones, denied= removes one. */
    static Set knownMacs(String policyText) {
        Set known = new HashSet();
        Set denied = new HashSet();
        int at = 0;
        int len = policyText == null ? 0 : policyText.length();
        while (at < len) {
            int nl = policyText.indexOf('\n', at);
            String line = (nl >= 0 ? policyText.substring(at, nl) : policyText.substring(at)).trim();
            at = nl >= 0 ? nl + 1 : len;
            String mac;
            if (line.startsWith("last_used=")) { mac = sdkKeyToMac(line.substring(10)); if (mac != null) known.add(mac); }
            else if (line.startsWith("known=")) { mac = sdkKeyToMac(line.substring(6)); if (mac != null) known.add(mac); }
            else if (line.startsWith("denied=")) { mac = sdkKeyToMac(line.substring(7)); if (mac != null) denied.add(mac); }
        }
        known.removeAll(denied);
        return known;
    }

    /** The daemon's /tmp/carplay_rfcomm_active (canonical MAC, first line): the phone whose bootstrap link is up. */
    static Set firstLineMac(String text) {
        Set out = new HashSet();
        if (text == null) return out;
        int nl = text.indexOf('\n');
        String mac = canonicalMac(nl >= 0 ? text.substring(0, nl) : text);
        if (mac != null) out.add(mac);
        return out;
    }
}
