package de.mibr.hmi;

/** beta10.3 (F17): wireless CarPlay counts as connected for the telephone control unit in mode carplay only. */
public final class MibrPhoneTypeRuleTest {
    static void check(boolean b, String m) { if (!b) throw new AssertionError(m); }
    public static void main(String[] a) {
        // F18 hard rule: stock sim mode never restores the SIM to voice (HFP stays the telephone), in vehicle and carplay mode alike
        String[] modes = {null, "", "stock", "bogus", "KEEP"};
        for (int i = 0; i < modes.length; i++) {
            check(!MibrPhoneTypeRule.simFallbackFor(modes[i], true), "vehicle mode must not restore the SIM: " + modes[i]);
            check(!MibrPhoneTypeRule.simFallbackFor(modes[i], false), "carplay mode must not restore the SIM: " + modes[i]);
        }
        check(MibrPhoneTypeRule.simFallbackFor("keep", true) && MibrPhoneTypeRule.simFallbackFor("keep", false), "explicit keep restores");
        // F18 hard rule: in vehicle mode the telephone unit never sees CarPlay, with or without a wireless session
        check(MibrPhoneTypeRule.decide(2, true, true, true) == 0 && MibrPhoneTypeRule.decide(2, true, false, true) == 0, "vehicle: hidden");
        check(MibrPhoneTypeRule.decide(0, true, true, true) == 0, "vehicle: wireless session does not become CarPlay");

        // stock, hide, wireless, tel -> answer
        check(MibrPhoneTypeRule.decide(2, true, false, true) == 0, "vehicle mode hides CarPlay from the unit");
        check(MibrPhoneTypeRule.decide(2, true, true, true) == 0, "vehicle mode hides it also with a wireless session");
        check(MibrPhoneTypeRule.decide(2, true, false, false) == 2, "other callers still see CarPlay");
        check(MibrPhoneTypeRule.decide(2, false, false, true) == 2, "mode carplay: stock CarPlay unchanged");
        check(MibrPhoneTypeRule.decide(0, false, true, true) == 2, "mode carplay: wireless session counts as CarPlay for the unit");
        check(MibrPhoneTypeRule.decide(0, false, true, false) == 0, "other callers keep the stock answer");
        check(MibrPhoneTypeRule.decide(0, false, false, true) == 0, "no session: stock answer");
        check(MibrPhoneTypeRule.decide(0, true, true, true) == 0, "vehicle mode never reports CarPlay");
        check(MibrPhoneTypeRule.decide(1, false, true, true) == 2 || MibrPhoneTypeRule.decide(1, false, true, true) == 1, "other types");
        System.out.println("MibrPhoneTypeRuleTest OK");
    }
}
