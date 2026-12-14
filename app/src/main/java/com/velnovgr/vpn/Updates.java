package com.velnovgr.vpn;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.*;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

final class Updates {
    static final String API = "https://api.github.com/repositories/1488748906";
    private static final String TAG = "v[0-9]{1,6}\\.[0-9]{1,6}\\.[0-9]{1,6}";

    private static final String WEB = "https://github.com/vakadevbot/vaka-vpn-client/releases/";
    private static final String APK = "vpn-panel-android.apk";

    record Release(String tag, URI asset) {}

    interface Connection {
        HttpURLConnection open(String url) throws IOException;
    }

    static HttpURLConnection open(String url) throws IOException {
        // Use the same Android default network as a browser, including an active VPN.
        HttpURLConnection c = Panel.open(null, url);
        c.setRequestProperty("User-Agent", "VakaVPN-Android/" + BuildConfig.VERSION_NAME);
        return c;
    }

    static Release latest(Connection http) throws IOException {
        return check(http).update();
    }

    record Check(String tag, Release update) {}

    static Check check(Connection http) throws IOException {
        try {
            HttpURLConnection c = http.open(API + "/releases/latest");
            try {
                c.setRequestProperty("Accept", "application/vnd.github+json");
                int status = c.getResponseCode();
                if (status != 200) throw new IOException("GitHub API: HTTP " + status);
                JSONObject r =
                        new JSONObject(
                                new String(
                                        Panel.read(c.getInputStream(), 262144),
                                        StandardCharsets.UTF_8));
                String tag = r.getString("tag_name");
                if (!newer(tag)) return new Check(tag, null);
                org.json.JSONArray assets = r.getJSONArray("assets");
                for (int i = 0; i < assets.length(); i++) {
                    JSONObject asset = assets.getJSONObject(i);
                    if (APK.equals(asset.getString("name"))) {
                        URI uri = URI.create(asset.getString("browser_download_url"));
                        if (!trusted(uri, "github.com"))
                            throw new SecurityException("Некорректный адрес APK");
                        return new Check(tag, new Release(tag, uri));
                    }
                }
                throw new FileNotFoundException("В релизе отсутствует APK");
            } finally {
                c.disconnect();
            }
        } catch (FileNotFoundException missingAsset) {
            throw missingAsset;
        } catch (IOException | JSONException apiFailure) {
            // The public releases page also works when the anonymous API quota is exhausted.
            HttpURLConnection c = http.open(WEB + "latest");
            try {
                c.setRequestMethod("HEAD");
                int status = c.getResponseCode();
                String location = c.getHeaderField("Location");
                if (status < 300 || status >= 400 || location == null)
                    throw new IOException("Страница релизов GitHub: HTTP " + status, apiFailure);
                URI target = URI.create(WEB).resolve(location);
                String prefix = WEB + "tag/";
                if (!target.toString().startsWith(prefix))
                    throw new IOException("Неизвестный адрес релиза GitHub");
                String tag = target.toString().substring(prefix.length());
                return new Check(tag, newer(tag)
                        ? new Release(tag, URI.create(WEB + "download/" + tag + "/" + APK))
                        : null);
            } finally {
                c.disconnect();
            }
        }
    }

    static Release fromPanel(String tag) {
        try {
            return tag != null && newer(tag)
                    ? new Release(tag, URI.create(WEB + "download/" + tag + "/" + APK))
                    : null;
        } catch (IOException ignored) {
            return null;
        }
    }

    private static boolean newer(String tag) throws IOException {
        if (!tag.matches(TAG)) throw new IOException("Неизвестный формат версии на GitHub");
        return compare(tag, BuildConfig.VERSION_NAME) > 0;
    }

    static String latestTag(String... tags) {
        String best = null;
        for (String tag : tags)
            if (tag != null && tag.matches(TAG)
                    && (best == null || compare(tag, best.substring(1)) > 0))
                best = tag;
        return best;
    }

    private static int compare(String tag, String version) {
        String[] installed = version.split("\\."),
                candidate = tag.substring(1).split("\\.");
        for (int i = 0; i < 3; i++) {
            int cmp =
                    Integer.compare(Integer.parseInt(candidate[i]), Integer.parseInt(installed[i]));
            if (cmp != 0) return cmp;
        }
        return 0;
    }

    private static boolean trusted(URI uri, String host) {
        return "https".equals(uri.getScheme())
                && host.equals(uri.getHost())
                && uri.getPort() == -1
                && uri.getRawUserInfo() == null;
    }

    static String error(Exception e) {
        if (e instanceof FileNotFoundException) return "В релизе отсутствует APK";
        if (e instanceof java.net.UnknownHostException)
            return "Не удалось найти сервер GitHub (DNS)";
        if (e instanceof java.net.SocketTimeoutException) return "GitHub не ответил вовремя";
        if (e instanceof javax.net.ssl.SSLException)
            return "Не удалось установить защищённое соединение с GitHub";
        if (e instanceof java.net.SocketException)
            return "Не удалось подключиться к GitHub через текущую сеть";
        if (e instanceof IOException && e.getMessage() != null && e.getMessage().contains("HTTP "))
            return e.getMessage();
        return "Не удалось проверить ответ GitHub";
    }

    static File download(Context context, Release release, java.util.function.IntConsumer progress)
            throws Exception {
        return download(context, release, progress, Updates::open);
    }

    static File download(
            Context context,
            Release release,
            java.util.function.IntConsumer progress,
            Connection http)
            throws Exception {
        String version = release.tag();
        URI uri = release.asset();
        if (!version.matches(TAG) || !trusted(uri, "github.com")) throw new SecurityException();
        File dir = new File(context.getFilesDir(), "updates");
        if (!dir.isDirectory() && !dir.mkdirs())
            throw new IOException("Не удалось открыть хранилище обновлений");
        File apk = new File(dir, version + ".apk");
        if (apk.isFile()) {
            try {
                verify(context, apk, version);
                progress.accept(100);
                ClientJournal.add(
                        context,
                        "Обновление · " + version + " · используем проверенный APK с устройства");
                return apk;
            } catch (SecurityException invalid) {
                ClientJournal.add(
                        context, "Обновление · кеш APK отклонён · " + invalid.getMessage());
                if (!apk.delete()) throw new IOException("Недоступен кеш APK");
            }
        }
        prune(dir, apk);
        File part = new File(dir, "download.part.apk");
        try {
            for (int hop = 0; hop < 4; hop++) {
                HttpURLConnection c = http.open(uri.toString());
                try {
                    c.setReadTimeout(45000);
                    int status = c.getResponseCode();
                    if (status >= 300 && status < 400) {
                        String location = c.getHeaderField("Location");
                        if (location == null) throw new IOException("Нет ссылки на APK");
                        uri = uri.resolve(location);
                        if (!trusted(uri, "release-assets.githubusercontent.com"))
                            throw new SecurityException();
                        continue;
                    }
                    if (status != 200) throw new IOException("Загрузка APK: HTTP " + status);

                    try (InputStream input = c.getInputStream();
                            FileOutputStream out = new FileOutputStream(part)) {
                        byte[] buf = new byte[16384];
                        int total = 0, len;
                        while ((len = input.read(buf)) >= 0) {
                            total += len;
                            if (total > 192 * 1024 * 1024)
                                throw new IOException("APK превышает лимит размера");
                            out.write(buf, 0, len);
                            long size = c.getContentLengthLong();
                            if (size > 0) progress.accept((int) Math.min(100, total * 100L / size));
                        }
                    }
                    verify(context, part, version);
                    java.nio.file.Files.move(
                            part.toPath(),
                            apk.toPath(),
                            java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                    return apk;
                } finally {
                    c.disconnect();
                }
            }
            throw new IOException("Слишком много перенаправлений при загрузке APK");
        } finally {
            part.delete();
        }
    }

    static void verify(Context context, File apk, String version) throws Exception {
        PackageManager pm = context.getPackageManager();
        PackageInfo installed =
                pm.getPackageInfo(context.getPackageName(), PackageManager.GET_SIGNATURES);
        PackageInfo next = pm.getPackageArchiveInfo(apk.getPath(), PackageManager.GET_SIGNATURES);
        if (next == null) throw new SecurityException("Android не распознал загруженный APK");
        if (!installed.packageName.equals(next.packageName))
            throw new SecurityException("Имя пакета APK не совпало");
        if (!version.equals("v" + next.versionName))
            throw new SecurityException(
                    "Ожидалась " + version + ", в APK указана " + next.versionName);
        if (next.versionCode <= installed.versionCode)
            throw new SecurityException(
                    "Код версии APK "
                            + next.versionCode
                            + " не новее установленного "
                            + installed.versionCode);
        if (installed.signatures == null
                || installed.signatures.length == 0
                || !Arrays.equals(installed.signatures, next.signatures))
            throw new SecurityException("Подпись APK не совпала с установленным приложением");
    }

    private static void prune(File dir, File keep) {
        File[] files = dir.listFiles();
        if (files != null) for (File file : files) if (!file.equals(keep)) file.delete();
    }

    static void installed(Context context) {
        prune(new File(context.getFilesDir(), "updates"), null);
    }
}
