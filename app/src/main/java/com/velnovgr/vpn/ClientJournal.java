package com.velnovgr.vpn;

import android.content.Context;
import android.util.AtomicFile;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.format.FormatStyle;
import java.util.ArrayDeque;
import java.util.Locale;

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

    static String localTime(String value, ZoneId zone, DateTimeFormatter format) {
        try {
            return format.format(Instant.parse(value).atZone(zone));
        } catch (DateTimeParseException invalid) {
            return value;
        }
    }

    static DateTimeFormatter displayClock(Context context, boolean detail) {
        Locale locale = context.getResources().getConfiguration().getLocales().get(0);
        String pattern =
                android.text.format.DateFormat.getBestDateTimePattern(
                        locale,
                        android.text.format.DateFormat.is24HourFormat(context) ? "Hms" : "hms");
        return new java.time.format.DateTimeFormatterBuilder()
                .appendLocalized(FormatStyle.SHORT, null)
                .appendLiteral(" · ")
                .appendPattern(pattern)
                .appendPattern(detail ? " O" : "")
                .toFormatter(locale);
    }

    static String export(Context context) {
        StringBuilder result = new StringBuilder();
        ZoneId zone = ZoneId.systemDefault();
        for (String line : text(context).split("\n")) {
            int split = line.indexOf("  ");
            if (!line.isEmpty())
                result.append(
                                split < 0
                                        ? line
                                        : localTime(
                                                        line.substring(0, split),
                                                        zone,
                                                        DateTimeFormatter.ISO_OFFSET_DATE_TIME)
                                                + line.substring(split))
                        .append('\n');
        }
        return result.toString();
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
