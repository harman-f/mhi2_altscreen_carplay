package de.mibr.hmi;

import java.io.File;
import java.io.FileOutputStream;

/**
 * Size-bounded log file: appends text; when the file would exceed maxBytes it is rotated to
 * path + ".1" (an older .1 is deleted), so at most about 2 * maxBytes are on the card.
 * The file is opened and closed per write so a pulled SD card loses at most one block. Never throws.
 */
final class MibrSmJournalSink {
    private final String path;
    private final long maxBytes;
    private long size = -1;

    MibrSmJournalSink(String path, long maxBytes) {
        this.path = path;
        this.maxBytes = maxBytes;
    }

    /** Returns false if the write failed (nothing is retried, the data is dropped). */
    boolean append(String text) {
        FileOutputStream out = null;
        try {
            byte[] b = text.getBytes();
            if (b.length == 0) return true;
            File f = new File(path);
            if (size < 0) size = f.exists() ? f.length() : 0L;
            if (size > 0 && size + b.length > maxBytes) {
                File old = new File(path + ".1");
                if (old.exists()) old.delete();
                if (!f.renameTo(old)) f.delete();
                size = 0L;
            }
            out = new FileOutputStream(path, true);
            out.write(b);
            out.flush();
            size += b.length;
            return true;
        } catch (Throwable t) {
            size = -1; /* re-measure next time */
            return false;
        } finally {
            if (out != null) { try { out.close(); } catch (Throwable ignored) { } }
        }
    }
}
