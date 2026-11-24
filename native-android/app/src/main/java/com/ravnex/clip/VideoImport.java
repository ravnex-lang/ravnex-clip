package com.ravnex.clip;

import android.content.Context;
import android.net.Uri;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.URL;
import java.net.UnknownHostException;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.LongConsumer;

final class VideoImport {
    static final long MAX_BYTES = 6L * 1024 * 1024 * 1024;
    private static final long MIN_FREE = 400L * 1024 * 1024;

    static File download(Context context, String link, AtomicBoolean cancel, LongConsumer progress) throws Exception {
        URL url = new URL(link.trim());
        for (int redirects = 0; redirects <= 4; redirects++) {
            check(url);
            HttpURLConnection connection = (HttpURLConnection)url.openConnection();
            connection.setConnectTimeout(12_000);
            connection.setReadTimeout(15_000);
            connection.setInstanceFollowRedirects(false);
            try {
                int status = connection.getResponseCode();
                if (status == 301 || status == 302 || status == 303 || status == 307 || status == 308) {
                    String location = connection.getHeaderField("Location");
                    if (location == null) throw new IOException("Video yönlendirmesi eksik.");
                    url = new URL(url, location);
                    continue;
                }
                if (status != 200) throw new IOException("Video indirilemedi (HTTP " + status + ").");
                String type = connection.getContentType();
                if (type != null && !type.startsWith("video/mp4") && !type.startsWith("application/octet-stream")) {
                    throw new IOException("Doğrudan bir HTTPS MP4 dosyası bağlantısı kullanın.");
                }
                try (InputStream input = connection.getInputStream()) {
                    return copy(context, input, connection.getContentLengthLong(), cancel, progress);
                }
            } finally {
                connection.disconnect();
            }
        }
        throw new IOException("Video bağlantısı çok fazla yönlendiriliyor.");
    }

    static File cache(Context context, Uri uri, AtomicBoolean cancel, LongConsumer progress) throws Exception {
        try (InputStream input = context.getContentResolver().openInputStream(uri)) {
            if (input == null) throw new IOException("Galeri dosyası açılamadı.");
            return copy(context, input, -1, cancel, progress);
        }
    }

    private static File copy(Context context, InputStream input, long length, AtomicBoolean cancel,
            LongConsumer progress) throws Exception {
        File folder = new File(context.getFilesDir(), "imports");
        if (!folder.isDirectory() && !folder.mkdirs()) throw new IOException("İçe aktarma alanı açılamadı.");
        long limit = Math.min(MAX_BYTES, folder.getUsableSpace() - MIN_FREE);
        if (limit <= 0 || length > limit) throw new IOException("İçe aktarma için boş alan yetersiz veya dosya çok büyük.");
        File destination = new File(folder, UUID.randomUUID() + ".mp4");
        boolean complete = false;
        try {
            try (FileOutputStream output = new FileOutputStream(destination)) {
                byte[] buffer = new byte[131072];
                long total = 0, notice = 0;
                for (int n; (n = input.read(buffer)) != -1;) {
                    if (cancel.get()) throw new CancellationException();
                    total += n;
                    if (total > limit) throw new IOException("İçe aktarma boyut sınırına ulaştı.");
                    output.write(buffer, 0, n);
                    if (total - notice >= 1024 * 1024) {
                        progress.accept(total);
                        notice = total;
                    }
                }
                if (length > 0 && total != length) throw new IOException("Video aktarımı yarıda kesildi.");
            }
            complete = true;
            return destination;
        } finally {
            if (!complete) destination.delete();
        }
    }

    private static void check(URL url) throws Exception {
        if (!url.getProtocol().equals("https") || url.getUserInfo() != null || url.getHost().isEmpty()
                || (url.getPort() != -1 && url.getPort() != 443)) {
            throw new IOException("Genel erişime açık, doğrudan HTTPS MP4 bağlantısı gerekli.");
        }
        InetAddress[] addresses;
        try {
            addresses = InetAddress.getAllByName(url.getHost());
        } catch (UnknownHostException error) {
            throw new IOException("Video sunucusunun adresi çözümlenemedi. Bağlantıyı ve interneti kontrol edin.", error);
        }
        for (InetAddress address : addresses) {
            if (address.isAnyLocalAddress() || address.isLoopbackAddress() || address.isLinkLocalAddress()
                    || address.isSiteLocalAddress() || address.isMulticastAddress()
                    || (address.getAddress().length == 16 && (address.getAddress()[0] & 0xfe) == 0xfc)) {
                throw new IOException("Yerel ağ bağlantıları içe aktarılamaz.");
            }
        }
    }
}
