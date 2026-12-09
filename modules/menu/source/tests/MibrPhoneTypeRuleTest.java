package de.mibr.hmi;

/** beta10.3 (F17): wireless CarPlay counts as connected for the telephone control unit in mode carplay only. */
public final class MibrPhoneTypeRuleTest {
    static void check(boolean b, String m) { if (!b) throw new AssertionError(m); }
    public static void main(String[] a) {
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
