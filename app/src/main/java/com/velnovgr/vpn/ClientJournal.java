package com.velnovgr.vpn;

import android.content.Context;
import android.util.AtomicFile;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayDeque;

final class ClientJournal {
    private static AtomicFile file(Context c) {
        return new AtomicFile(new File(c.getNoBackupFilesDir(), "vpn-events.log"));
    }

    static synchronized String text(Context c) {
        try {
            return new String(file(c).readFully(), StandardCharsets.UTF_8);
        } catch (IOException ignored) {
            return "";
        }
    }

    // Callers supply event labels only. No raw exceptions, API payloads or tunnel profiles.
    static synchronized void add(Context c, String label) {
        ArrayDeque<String> lines = new ArrayDeque<>();
        for (String line : text(c).split("\n")) if (!line.isEmpty()) lines.add(line);
        while (lines.size() >= 512) lines.removeFirst();
        lines.add(Instant.now() + "  " + label);
        AtomicFile file = file(c);
        FileOutputStream stream = null;
        try {
            stream = file.startWrite();
            stream.write((String.join("\n", lines) + "\n").getBytes(StandardCharsets.UTF_8));
            file.finishWrite(stream);
        } catch (IOException ignored) {
            if (stream != null) file.failWrite(stream);
        }
    }
}
