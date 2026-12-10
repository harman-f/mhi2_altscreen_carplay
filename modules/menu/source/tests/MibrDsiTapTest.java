package de.mibr.hmi;

/** Host part of the DSI datapool tap: the pure helpers (the reflection part needs the OEM jar and is proven on the car). */
public final class MibrDsiTapTest {
    private static void check(boolean c, String name) { if (!c) throw new AssertionError(name); }

    public static void main(String[] args) {
        check(MibrDsiTap.asInt(new Short((short) 45), -9) == 45, "short is a number");
        check(MibrDsiTap.asInt(new Integer(7), -9) == 7, "integer");
        check(MibrDsiTap.asInt(null, -9) == -9 && MibrDsiTap.asInt("x", -9) == -9, "not a number: default");
        check(MibrDsiTap.asBool(Boolean.TRUE) && !MibrDsiTap.asBool(Boolean.FALSE) && !MibrDsiTap.asBool(null), "bool");
        check(MibrDsiTap.validity(new Object[] { Boolean.TRUE, new Integer(1) }) == 1, "validity is the last argument");
        check(MibrDsiTap.validity(new Object[0]) == -1 && MibrDsiTap.validity(null) == -1, "no arguments: -1");
        check("listener".equals(MibrDsiTap.path(true, 3L, 5L)), "listener wins");
        check("datapool".equals(MibrDsiTap.path(true, 0L, 2L)), "datapool path");
        check("none".equals(MibrDsiTap.path(true, 0L, 0L)), "attached but silent");
        check("detached".equals(MibrDsiTap.path(false, 0L, 0L)), "not attached");
        System.out.println("MibrDsiTapTest OK");
    }
}
