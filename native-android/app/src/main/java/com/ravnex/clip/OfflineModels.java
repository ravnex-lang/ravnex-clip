package com.ravnex.clip;

import android.content.Context;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;

final class OfflineModels {
    static File file(Context context, String name, AtomicBoolean cancelled) throws IOException {
        String expected = digestFromPackage(context, name);
        File directory = new File(context.getNoBackupFilesDir(), "models-v1");
        if (!directory.isDirectory() && !directory.mkdirs()) throw new IOException("Model klasörü açılamadı.");
        File model = new File(directory, name);
        if (model.isFile() && model.length() > 0) {
            try (FileInputStream cached = new FileInputStream(model)) {
                if (expected.equals(hash(cached, null, cancelled))) return model;
            }
        }
        try (var descriptor = context.getAssets().openFd(name)) {
            if (descriptor.getLength() > directory.getUsableSpace()) {
                throw new IOException("AI modelini hazırlamak için boş alan yetersiz.");
            }
        }
        File temporary = File.createTempFile(name + "-", ".part", directory);
        try {
            String actual;
            try (InputStream input = context.getAssets().open(name);
                 FileOutputStream output = new FileOutputStream(temporary)) {
                actual = hash(input, output, cancelled);
            }
            if (!expected.equals(actual)) throw new IOException("AI model dosyasının bütünlüğü doğrulanamadı.");
            if (cancelled.get()) throw new CancellationException();
            if (!temporary.renameTo(model)) throw new IOException("AI model dosyası kaydedilemedi.");
        } finally {
            temporary.delete();
        }
        return model;
    }

    private static String digestFromPackage(Context context, String name) throws IOException {
        try (var input = context.getAssets().open("model-checksums.txt");
             var manifest = new BufferedReader(new InputStreamReader(input, StandardCharsets.UTF_8))) {
            for (String line; (line = manifest.readLine()) != null;) {
                String[] fields = line.split("  ", 2);
                if (fields.length == 2 && fields[1].equals(name) && fields[0].matches("[0-9a-f]{64}")) {
                    return fields[0];
                }
            }
        } catch (java.io.FileNotFoundException error) {
            throw new IOException("Bu APK, doğrulanmış çevrimdışı AI modellerini içermiyor.", error);
        }
        throw new IOException("APK içindeki AI modelinin doğrulama kaydı eksik.");
    }

    private static String hash(InputStream input, FileOutputStream output, AtomicBoolean cancelled) throws IOException {
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException(error);
        }
        byte[] buffer = new byte[65536];
        int count;
        while ((count = input.read(buffer)) != -1) {
            if (cancelled.get()) throw new CancellationException();
            digest.update(buffer, 0, count);
            if (output != null) output.write(buffer, 0, count);
        }
        StringBuilder hex = new StringBuilder(64);
        for (byte value : digest.digest()) {
            hex.append(Character.forDigit((value & 255) >>> 4, 16));
            hex.append(Character.forDigit(value & 15, 16));
        }
        return hex.toString();
    }
}
