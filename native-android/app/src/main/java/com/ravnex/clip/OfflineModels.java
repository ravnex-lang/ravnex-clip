package com.ravnex.clip;

import android.content.Context;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;

final class OfflineModels {
    static File file(Context context, String name) throws IOException {
        File directory = new File(context.getNoBackupFilesDir(), "models-v1");
        if (!directory.isDirectory() && !directory.mkdirs()) throw new IOException("Model klasörü açılamadı.");
        File file = new File(directory, name);
        if (file.isFile() && file.length() > 0) return file;
        File temporary = new File(directory, name + ".part");
        try {
            try (InputStream input = context.getAssets().open(name);
                 FileOutputStream output = new FileOutputStream(temporary)) {
                byte[] buffer = new byte[65536];
                int count;
                while ((count = input.read(buffer)) != -1) output.write(buffer, 0, count);
            }
            if (!temporary.renameTo(file)) throw new IOException("Model kaydedilemedi.");
        } finally {
            temporary.delete();
        }
        return file;
    }
}
