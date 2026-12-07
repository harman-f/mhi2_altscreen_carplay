package de.mibr.hmi;

/**
 * Parsed /dev/shmem/mibr-call.state (call-state file format v1): the phone's calls and network as the iAP2
 * writer saw them. Pure data and parsing, no stock classes (host-testable). Unknown keys are ignored,
 * v other than 1 or any malformed known field rejects the whole snapshot (parse returns null).
 * Numbers and names are data only: nothing here logs them.
 */
final class MibrCallRam {
    static final int MAX_CALLS = 7;
    static final int UNKNOWN = -1;

    String src = "";
    long gen, seq, ack = -1L;
    String operator = "";
    int signal = UNKNOWN;   /* 0..5, UNKNOWN when the field is empty */
    int reg;                /* DSI REGISTRATIONSTATE 0..6 */
    boolean airplane;
    int count;
    String[] id = new String[0], number = new String[0], name = new String[0];
    int[] status = new int[0], dir = new int[0];

    private MibrCallRam() {}

    /** True when the writer reported anything about the network (else the state is not worth injecting). */
    boolean hasNetwork() {
        return operator.length() > 0 || signal != UNKNOWN || reg != 0 || airplane;
    }

    static MibrCallRam parse(String text) {
        if (text == null || text.length() == 0 || text.length() > 8192) return null;
        /* complete-write marker: the writer cannot rename on /dev/shmem, it writes the whole buffer in one
         * write with "end=1" as the last line; anything else is a torn or partial read */
        if (!text.endsWith("end=1\n") && !text.endsWith("end=1\r\n")) return null;
        MibrCallRam r = new MibrCallRam();
        boolean v1 = false, haveSeq = false, haveCalls = false;
        String[] id = new String[MAX_CALLS], number = new String[MAX_CALLS], name = new String[MAX_CALLS];
        int[] status = new int[MAX_CALLS], dir = new int[MAX_CALLS];
        boolean[] haveStatus = new boolean[MAX_CALLS];
        for (int i = 0; i < MAX_CALLS; i++) dir[i] = 2; /* unknown unless the writer says */
        int count = 0;
        int pos = 0, n = text.length();
        while (pos < n) {
            int e = text.indexOf('\n', pos);
            if (e < 0) e = n;
            String line = text.substring(pos, e);
            pos = e + 1;
            if (line.length() > 0 && line.charAt(line.length() - 1) == '\r') line = line.substring(0, line.length() - 1);
            int eq = line.indexOf('=');
            if (eq <= 0) continue;
            String k = line.substring(0, eq), v = line.substring(eq + 1);
            try {
                if (k.equals("v")) {
                    if (!v.equals("1")) return null;
                    v1 = true;
                } else if (k.equals("src")) r.src = v;
                else if (k.equals("gen")) r.gen = Long.parseLong(v);
                else if (k.equals("seq")) { r.seq = Long.parseLong(v); haveSeq = true; }
                else if (k.equals("ack")) r.ack = Long.parseLong(v);
                else if (k.equals("operator")) r.operator = v;
                else if (k.equals("signal")) {
                    if (v.length() == 0) r.signal = UNKNOWN;
                    else { r.signal = Integer.parseInt(v); if (r.signal < 0 || r.signal > 5) return null; }
                } else if (k.equals("reg")) {
                    r.reg = v.length() == 0 ? 0 : Integer.parseInt(v);
                    if (r.reg < 0 || r.reg > 6) return null;
                } else if (k.equals("airplane")) {
                    if (v.equals("1")) r.airplane = true;
                    else if (v.equals("0") || v.length() == 0) r.airplane = false;
                    else return null;
                } else if (k.equals("calls")) {
                    count = Integer.parseInt(v);
                    if (count < 0 || count > MAX_CALLS) return null;
                    haveCalls = true;
                } else if (k.startsWith("c.")) {
                    int dot = k.indexOf('.', 2);
                    if (dot < 0) continue;
                    int i = Integer.parseInt(k.substring(2, dot));
                    if (i < 0 || i >= MAX_CALLS) continue; /* beyond the format: ignore */
                    String f = k.substring(dot + 1);
                    if (f.equals("id")) id[i] = v;
                    else if (f.equals("status")) {
                        status[i] = Integer.parseInt(v);
                        if (status[i] < 0 || status[i] > 3) return null;
                        haveStatus[i] = true;
                    } else if (f.equals("dir")) {
                        dir[i] = Integer.parseInt(v);
                        if (dir[i] < 0 || dir[i] > 2) return null;
                    } else if (f.equals("number")) number[i] = v;
                    else if (f.equals("name")) name[i] = v;
                }
            } catch (NumberFormatException bad) {
                return null;
            }
        }
        if (!v1 || !haveSeq || !haveCalls) return null;
        r.count = count;
        r.id = new String[count]; r.number = new String[count]; r.name = new String[count];
        r.status = new int[count]; r.dir = new int[count];
        for (int i = 0; i < count; i++) {
            if (id[i] == null || id[i].length() == 0 || !haveStatus[i]) return null;
            for (int j = 0; j < i; j++) if (r.id[j].equals(id[i])) return null;
            r.id[i] = id[i];
            r.status[i] = status[i];
            r.dir[i] = dir[i];
            r.number[i] = number[i] == null ? "" : number[i];
            r.name[i] = name[i] == null ? "" : name[i];
        }
        return r;
    }
}
