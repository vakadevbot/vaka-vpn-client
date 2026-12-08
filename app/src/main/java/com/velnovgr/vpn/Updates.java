package com.velnovgr.vpn;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.net.Network;

import org.json.JSONObject;

import java.io.*;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

final class Updates {
    static final String API = "https://api.github.com/repositories/1488748906";
    private static final String TAG = "v[0-9]{1,6}\\.[0-9]{1,6}\\.[0-9]{1,6}";

    static String latest(Network net) throws Exception {
        HttpURLConnection c = Panel.open(net, API + "/releases/latest");
        try {
            if (c.getResponseCode() == 404) return null;
            if (c.getResponseCode() != 200) throw new IOException();
            JSONObject r =
                    new JSONObject(
                            new String(
                                    Panel.read(c.getInputStream(), 262144),
                                    StandardCharsets.UTF_8));
            String v = r.getString("tag_name");
            if (!v.matches(TAG)) return null;
            String[] installed = BuildConfig.VERSION_NAME.split("\\."),
                    candidate = v.substring(1).split("\\.");
            for (int i = 0; i < 3; i++) {
                int cmp =
                        Integer.compare(
                                Integer.parseInt(candidate[i]), Integer.parseInt(installed[i]));
                if (cmp != 0) return cmp > 0 ? v : null;
            }
            return null;
        } finally {
            c.disconnect();
        }
    }

    static File download(Context context, Network net, String version) throws Exception {
        if (!version.matches(TAG)) throw new SecurityException();
        URI uri = null;
        HttpURLConnection metadata = Panel.open(net, API + "/releases/tags/" + version);
        try {
            if (metadata.getResponseCode() != 200) throw new IOException();
            JSONObject release =
                    new JSONObject(
                            new String(
                                    Panel.read(metadata.getInputStream(), 262144),
                                    StandardCharsets.UTF_8));
            if (!version.equals(release.getString("tag_name"))) throw new SecurityException();
            org.json.JSONArray assets = release.getJSONArray("assets");
            for (int i = 0; i < assets.length(); i++) {
                JSONObject asset = assets.getJSONObject(i);
                if ("vpn-panel-android.apk".equals(asset.getString("name"))) {
                    uri = URI.create(asset.getString("browser_download_url"));
                    break;
                }
            }
        } finally {
            metadata.disconnect();
        }
        if (uri == null
                || !"https".equals(uri.getScheme())
                || !"github.com".equals(uri.getHost())
                || uri.getRawUserInfo() != null
                || uri.getPort() != -1) throw new SecurityException();
        for (int hop = 0; hop < 4; hop++) {
            HttpURLConnection c = Panel.open(net, uri.toString());
            try {
                int status = c.getResponseCode();
                if (status >= 300 && status < 400) {
                    uri = uri.resolve(c.getHeaderField("Location"));
                    if (!"https".equals(uri.getScheme())
                            || !"release-assets.githubusercontent.com".equals(uri.getHost())
                            || uri.getRawUserInfo() != null
                            || uri.getPort() != -1) throw new SecurityException();
                    continue;
                }
                if (status != 200) throw new IOException();
                File dir = new File(context.getCacheDir(), "updates");
                if (!dir.exists() && !dir.mkdirs()) throw new IOException();
                File apk = new File(dir, "client.apk");
                try (InputStream input = c.getInputStream();
                        FileOutputStream out = new FileOutputStream(apk)) {
                    byte[] buf = new byte[16384];
                    int total = 0, len;
                    while ((len = input.read(buf)) >= 0) {
                        total += len;
                        if (total > 100 * 1024 * 1024) throw new IOException();
                        out.write(buf, 0, len);
                    }
                }
                PackageManager pm = context.getPackageManager();
                PackageInfo installed =
                        pm.getPackageInfo(context.getPackageName(), PackageManager.GET_SIGNATURES);
                PackageInfo next =
                        pm.getPackageArchiveInfo(apk.getPath(), PackageManager.GET_SIGNATURES);
                if (next == null
                        || !installed.packageName.equals(next.packageName)
                        || !version.equals("v" + next.versionName)
                        || next.versionCode <= installed.versionCode
                        || installed.signatures == null
                        || installed.signatures.length == 0
                        || !Arrays.equals(installed.signatures, next.signatures)) {
                    apk.delete();
                    throw new SecurityException("Подпись или версия APK не совпала");
                }
                return apk;
            } finally {
                c.disconnect();
            }
        }
        throw new IOException();
    }
}
