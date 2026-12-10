package de.mibr.hmi;

/**
 * Parsed /dev/shmem/mibr-np.state (now-playing file format v1): what the phone's media player reports.
 * Pure data and parsing, no stock classes (host-testable). Unknown keys are ignored; v other than 1, an
 * unknown state, a missing seq or a malformed number rejects the whole snapshot (parse returns null).
 * Titles are data only: nothing here logs them.
 */
final class MibrNowPlayingRam {
    static final int MAX_BYTES = 16384;
    static final String COVER_PREFIX = "mibr-np-cover-";

    String src = "";
    long gen, seq;
    String state = "none";   /* playing | paused | stopped | none */
    String title = "", artist = "", album = "", app = "", bundle = "";
    long durMs = -1L, posMs = -1L;
    String art = "", artCrc = "", artTitle = "";
    int artW, artH;

    private MibrNowPlayingRam() {}

    /** Session ended or nothing playing: the cockpit shows its stock data again. */
    boolean isClear() {
        return state.equals("none") || state.equals("stopped");
    }

    /** True when there is a title or an artist worth showing. */
    boolean hasText() {
        return !isClear() && (title.length() > 0 || artist.length() > 0);
    }

    /** Cover file name inside /dev/shmem when the cover belongs to the current title, else null. */
    String coverName() {
        if (isClear() || art.length() == 0 || title.length() == 0 || !title.equals(artTitle)) return null;
        if (!art.startsWith(COVER_PREFIX) || !art.endsWith(".png")) return null;
        if (art.indexOf('/') >= 0 || art.indexOf('\\') >= 0 || art.indexOf("..") >= 0) return null;
        return art;
    }

    static MibrNowPlayingRam parse(String text) {
        if (text == null || text.length() == 0 || text.length() > MAX_BYTES) return null;
        /* complete-write marker: the writer cannot rename on /dev/shmem, it writes the whole buffer in one
         * write with "end=1" as the last line; anything else is a torn or partial read */
        if (!text.endsWith("end=1\n") && !text.endsWith("end=1\r\n")) return null;
        MibrNowPlayingRam r = new MibrNowPlayingRam();
        boolean v1 = false, haveSeq = false, haveState = false;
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
                else if (k.equals("state")) {
                    if (!(v.equals("playing") || v.equals("paused") || v.equals("stopped") || v.equals("none"))) return null;
                    r.state = v;
                    haveState = true;
                } else if (k.equals("title")) r.title = v;
                else if (k.equals("artist")) r.artist = v;
                else if (k.equals("album")) r.album = v;
                else if (k.equals("app")) r.app = v;
                else if (k.equals("bundle")) r.bundle = v;
                else if (k.equals("dur_ms")) r.durMs = v.length() == 0 ? -1L : Long.parseLong(v);
                else if (k.equals("pos_ms")) r.posMs = v.length() == 0 ? -1L : Long.parseLong(v);
                else if (k.equals("art")) r.art = v;
                else if (k.equals("art_crc")) {
                    if (v.length() > 0 && !isHex8(v)) return null;
                    r.artCrc = v;
                } else if (k.equals("art_w")) r.artW = v.length() == 0 ? 0 : Integer.parseInt(v);
                else if (k.equals("art_h")) r.artH = v.length() == 0 ? 0 : Integer.parseInt(v);
                else if (k.equals("art_title")) r.artTitle = v;
            } catch (NumberFormatException bad) {
                return null;
            }
        }
        if (!v1 || !haveSeq || !haveState) return null;
        return r;
    }

    private static boolean isHex8(String s) {
        if (s.length() != 8) return false;
        for (int i = 0; i < 8; i++) {
            char c = s.charAt(i);
            if (!((c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F'))) return false;
        }
        return true;
    }
}
