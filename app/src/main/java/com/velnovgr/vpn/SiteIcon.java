package com.velnovgr.vpn;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;

import java.io.InputStream;
import java.net.URI;

import javax.net.ssl.HttpsURLConnection;

final class SiteIcon {
    static Bitmap load(Context context, String address) {
        HttpsURLConnection request = null;
        try {
            URI uri = URI.create(address);
            if (!"https".equalsIgnoreCase(uri.getScheme())
                    || uri.getRawUserInfo() != null
                    || uri.getHost() == null) return null;
            try (InputStream asset =
                    context.getAssets().open("service-icons/" + uri.getHost() + ".png")) {
                return BitmapFactory.decodeStream(asset);
            } catch (java.io.IOException missing) {
                /* Custom service. */
            }
            request = (HttpsURLConnection) uri.resolve("/favicon.ico").toURL().openConnection();
            request.setInstanceFollowRedirects(false);
            request.setConnectTimeout(3500);
            request.setReadTimeout(3500);
            if (request.getResponseCode() != 200) return null;
            try (InputStream stream = request.getInputStream()) {
                byte[] bytes = Panel.read(stream, 131072);
                BitmapFactory.Options size = new BitmapFactory.Options();
                size.inJustDecodeBounds = true;
                BitmapFactory.decodeByteArray(bytes, 0, bytes.length, size);
                if (size.outWidth > 0
                        && size.outHeight > 0
                        && size.outWidth <= 512
                        && size.outHeight <= 512)
                    return BitmapFactory.decodeByteArray(bytes, 0, bytes.length);
                // ICO files can embed a PNG frame.
                if (bytes.length > 22
                        && bytes[0] == 0
                        && bytes[1] == 0
                        && bytes[2] == 1
                        && bytes[3] == 0) {
                    var data =
                            java.nio.ByteBuffer.wrap(bytes).order(java.nio.ByteOrder.LITTLE_ENDIAN);
                    int n = Short.toUnsignedInt(data.getShort(4));
                    for (int i = 0; i < n && 6 + (i + 1) * 16 <= bytes.length; i++) {
                        int pos = 6 + 16 * i,
                                len = data.getInt(pos + 8),
                                off = data.getInt(pos + 12);
                        if (len < 24
                                || off < 0
                                || off > bytes.length - len
                                || bytes[off] != (byte) 0x89) continue;
                        BitmapFactory.decodeByteArray(bytes, off, len, size);
                        if (size.outWidth > 0
                                && size.outWidth <= 512
                                && size.outHeight > 0
                                && size.outHeight <= 512)
                            return BitmapFactory.decodeByteArray(bytes, off, len);
                    }
                }
            }
        } catch (Exception ignored) {
            /* Leave the site's initial visible. */
        } finally {
            if (request != null) request.disconnect();
        }
        return null;
    }
}
