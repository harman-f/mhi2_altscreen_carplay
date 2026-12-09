/*
 * SPDX-License-Identifier: GPL-3.0-only
 *
 * Localhost TCP push server (127.0.0.1:19811) for the native wireless daemon (its settings-client thread).
 *
 * Derived from LuKa's CarPlaySettingsServer (mib2q-carplay-rgi, pinned commit bfc8da9, GPL-3.0,
 * Copyright (c) 2026 LuKa (@LuKa_dev)); adapted for the MIBR menu JAR (CaneTLOTW/M.I.B._Research#194, beta10-hybrid):
 * same wire protocol, logging through System.err, Java 1.2 source level.
 *
 * publish() only stores the newest snapshot and wakes the writer thread, so HMI threads never block on the socket.
 * A new client first receives the latest snapshot and replaces a stale connection. Wire format (UTF-8 lines, a
 * block ends with "---\n"): snapshot keys, "forget_peer=<bt:..>" and "wake=<reason>" lines (see MibrDaemonSettings).
 */
package de.mibr.hmi;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.LinkedList;

final class MibrDaemonSettingsServer {
    static final String HOST = "127.0.0.1";
    static final int PORT = 19811;

    private final int port;
    private final Object lock = new Object();
    private volatile boolean running = false;
    private int lifecycleGeneration = 0;
    private Thread acceptThread;
    private Thread writerThread;
    private ServerSocket serverSocket;
    private Socket clientSocket;
    private OutputStream clientOut;
    private byte[] latestPayload;
    private int snapshotSeq = 0;
    private int sentSeq = 0;
    private int connects = 0;
    private final LinkedList pendingEvents = new LinkedList();

    MibrDaemonSettingsServer(int port) { this.port = port; }

    int boundPort() {
        synchronized (lock) { return serverSocket != null ? serverSocket.getLocalPort() : -1; }
    }

    /** True while a daemon is connected (the daemon's settings-client is up). */
    boolean clientConnected() {
        synchronized (lock) { return clientOut != null; }
    }

    int connectCount() {
        synchronized (lock) { return connects; }
    }

    void start() {
        synchronized (lock) {
            if (running) return;
            final int lifecycle = ++lifecycleGeneration;
            running = true;
            acceptThread = new Thread(new Runnable() {
                public void run() { acceptLoop(lifecycle); }
            }, "mibr-settings-srv");
            acceptThread.setDaemon(true);
            acceptThread.start();
        }
    }

    void stop() {
        Thread a, w;
        synchronized (lock) {
            running = false;
            ++lifecycleGeneration;
            closeClientLocked();
            if (serverSocket != null) {
                try { serverSocket.close(); } catch (IOException ignored) { }
                serverSocket = null;
            }
            lock.notifyAll();
            a = acceptThread; acceptThread = null;
            w = writerThread; writerThread = null;
        }
        joinOther(a);
        joinOther(w);
    }

    /** Store the newest UTF-8 snapshot and wake the writer (non-blocking). */
    void publish(String snapshot) {
        if (snapshot == null) return;
        byte[] bytes;
        try { bytes = snapshot.getBytes("UTF-8"); } catch (Throwable t) { return; }
        synchronized (lock) {
            latestPayload = bytes;
            snapshotSeq++;
            lock.notifyAll();
        }
    }

    /** Queue a one-shot event block (e.g. "wake=power\n---\n") in FIFO order. */
    void sendEvent(String eventPayload) {
        if (eventPayload == null || eventPayload.length() == 0) return;
        byte[] bytes;
        try { bytes = eventPayload.getBytes("UTF-8"); } catch (Throwable t) { return; }
        synchronized (lock) {
            if (pendingEvents.size() >= 64) pendingEvents.removeFirst();
            pendingEvents.addLast(bytes);
            lock.notifyAll();
        }
    }

    private boolean isCurrentRun(int lifecycle) { return running && lifecycleGeneration == lifecycle; }

    private void acceptLoop(final int lifecycle) {
        ServerSocket ss = null;
        try {
            ss = new ServerSocket();
            ss.setReuseAddress(true);
            ss.bind(new InetSocketAddress(InetAddress.getByName(HOST), port));
        } catch (IOException e) {
            if (ss != null) try { ss.close(); } catch (IOException ignored) { }
            note("bind " + HOST + ":" + port + " failed: " + e.getMessage());
            synchronized (lock) { if (lifecycleGeneration == lifecycle) running = false; }
            return;
        }
        synchronized (lock) {
            if (!isCurrentRun(lifecycle)) {
                try { ss.close(); } catch (IOException ignored) { }
                return;
            }
            serverSocket = ss;
            writerThread = new Thread(new Runnable() {
                public void run() { writerLoop(lifecycle); }
            }, "mibr-settings-writer");
            writerThread.setDaemon(true);
            writerThread.start();
        }
        note("listening on " + HOST + ":" + ss.getLocalPort());
        while (isCurrentRun(lifecycle)) {
            Socket s = null;
            try {
                s = ss.accept();
                s.setTcpNoDelay(true);
                s.setKeepAlive(true);
                OutputStream o = s.getOutputStream();
                synchronized (lock) {
                    if (!isCurrentRun(lifecycle) || serverSocket != ss) {
                        s.close();
                        continue;
                    }
                    closeClientLocked();
                    clientSocket = s;
                    clientOut = o;
                    connects++;
                    sentSeq = 0; /* force the newest snapshot to the new client */
                    lock.notifyAll();
                }
                note("settings client connected");
            } catch (IOException e) {
                if (s != null) try { s.close(); } catch (IOException ignored) { }
                if (isCurrentRun(lifecycle)) {
                    note("accept error: " + e.getMessage());
                    sleep(200);
                }
            }
        }
    }

    private void writerLoop(int lifecycle) {
        while (true) {
            OutputStream out;
            byte[] payload;
            int seq;
            synchronized (lock) {
                while (isCurrentRun(lifecycle)
                        && (clientOut == null
                            || (pendingEvents.isEmpty() && (latestPayload == null || sentSeq == snapshotSeq)))) {
                    try { lock.wait(); } catch (InterruptedException ignored) { }
                }
                if (!isCurrentRun(lifecycle)) return;
                out = clientOut;
                if (!pendingEvents.isEmpty()) {
                    payload = (byte[]) pendingEvents.removeFirst();
                    seq = -1;
                } else {
                    payload = latestPayload;
                    seq = snapshotSeq;
                }
            }
            try {
                out.write(payload);
                out.flush();
                if (seq >= 0) {
                    synchronized (lock) { if (clientOut == out && snapshotSeq == seq) sentSeq = seq; }
                }
            } catch (IOException e) {
                note("write failed: " + e.getMessage());
                synchronized (lock) {
                    if (seq < 0 && pendingEvents.size() < 64) pendingEvents.addFirst(payload);
                    if (clientOut == out) closeClientLocked();
                }
            }
        }
    }

    private void closeClientLocked() {
        if (clientOut != null) {
            try { clientOut.close(); } catch (IOException ignored) { }
            clientOut = null;
        }
        if (clientSocket != null) {
            try { clientSocket.close(); } catch (IOException ignored) { }
            clientSocket = null;
        }
    }

    private static void joinOther(Thread t) {
        if (t != null && t != Thread.currentThread()) {
            try { t.join(1000); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        }
    }

    private static void sleep(long ms) {
        try { Thread.sleep(ms); } catch (InterruptedException ignored) { }
    }

    private static void note(String text) {
        try { System.err.println("MibrDaemonSettings: " + text); } catch (Throwable ignored) { }
    }
}
