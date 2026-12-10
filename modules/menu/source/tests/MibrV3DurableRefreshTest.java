package de.mibr.hmi;

import java.util.Vector;

/** beta10.3 (F12/F13): all durable switch readbacks (49 rows) are answered, none is dropped by the 32-call wire queue. */
public final class MibrV3DurableRefreshTest {
    static void check(boolean b, String m) { if (!b) throw new AssertionError(m); }

    static final class Fake extends MibrV3Client {
        final Vector held = new Vector();
        int maxHeld;
        Fake() { super(28743, "/unread/host/fixture"); }
        static String capsAll(String rid) {
            int n = MibrDurableSwitch.ALL.length;
            String[] names = new String[7 + n], values = new String[7 + n];
            String[] b = {"snapshot", "durable_set", "test_override", "presentation_refresh", "reconnect", "session_control", "phase"};
            String[] v = {"1", "1", "0", "0", "0", "0", "NATIVE_PROFILE_GUARDED"};
            for (int i = 0; i < 7; i++) { names[i] = b[i]; values[i] = v[i]; }
            for (int i = 0; i < n; i++) { names[7 + i] = MibrDurableSwitch.ALL[i].capability; values[7 + i] = "1"; }
            return MibrV3BindingTest.reply(rid, names, values);
        }
        public synchronized boolean send(String rid, String verb, String[] names, String[] values, Listener cb) {
            String response;
            if ("HELLO".equals(verb)) response = MibrV3BindingTest.reply(rid, new String[]{"version", "schema", "registry_keys", "phase"},
                new String[]{"MIBR/3", "2", "48", "NATIVE_PROFILE_GUARDED"});
            else if ("CAPABILITIES".equals(verb)) response = capsAll(rid);
            else if ("SNAPSHOT".equals(verb)) response = MibrV3BindingTest.snapshot(rid, "30", "20");
            else if (verb.endsWith("_GET") && !"ENGINE_GET".equals(verb) && !"VIEW_GET".equals(verb) && !"SCALE_GET".equals(verb)
                     && !"MENU_LANGUAGE_GET".equals(verb)) {
                held.addElement(new Object[]{rid, verb, cb});
                if (held.size() > maxHeld) maxHeld = held.size();
                return true;
            } else {
                cb.onReply(null, "UNSUPPORTED_IN_TEST");
                return true;
            }
            cb.onReply(MibrV3Protocol.parse(response, rid), null);
            return true;
        }
        boolean releaseOne() {
            if (held.size() == 0) return false;
            Object[] h = (Object[]) held.elementAt(0);
            held.removeElementAt(0);
            String verb = (String) h[1];
            MibrDurableSwitch sw = null;
            for (int i = 0; i < MibrDurableSwitch.ALL.length; i++)
                if ((MibrDurableSwitch.ALL[i].verb + "_GET").equals(verb)) sw = MibrDurableSwitch.ALL[i];
            check(sw != null, "known verb " + verb);
            String rid = (String) h[0];
            String response = MibrV3BindingTest.reply(rid, new String[]{"value", "revision", "writer", "stored", "scope", "apply"},
                new String[]{sw.defaultValue(), "0", "ENABLED", "DEFAULT", "MIBR_ONLY", "IMMEDIATE"});
            ((Listener) h[2]).onReply(MibrV3Protocol.parse(response, rid), null);
            return true;
        }
    }

    public static void main(String[] args) {
        MibrV3BindingTest.OVERRIDE.clear();
        Fake fake = new Fake();
        MibrPopupEditorModel model = new MibrPopupEditorModel();
        model.setAvailable(true);
        MibrV3Session s = new MibrV3Session(fake, model, new MibrV3Session.Dispatcher() {
            public void post(Runnable action) { action.run(); }
        }, new Runnable() { public void run() { } });
        s.open();
        int rounds = 0;
        while (fake.releaseOne()) rounds++;
        check(rounds >= MibrDurableSwitch.ALL.length, "every durable switch was asked: " + rounds + " of " + MibrDurableSwitch.ALL.length);
        for (int i = 0; i < MibrDurableSwitch.ALL.length; i++) {
            MibrDurableSwitch sw = MibrDurableSwitch.ALL[i];
            check(sw.message() == null, "row " + sw.verb + " shows '" + sw.message() + "'");
            check(sw.revision() != null, "row " + sw.verb + " has a readback");
        }
        System.out.println("MibrV3DurableRefreshTest OK switches=" + MibrDurableSwitch.ALL.length + " maxQueued=" + fake.maxHeld);
    }
}
