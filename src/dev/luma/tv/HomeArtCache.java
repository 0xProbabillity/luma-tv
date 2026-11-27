package dev.luma.tv;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.util.AtomicFile;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/** Disposable Home artwork, keyed to the installed app and the current UI language. */
final class HomeArtCache {
    private static final int SCHEMA = 1;
    private static final int MAX_APPS = 9;
    private static final int MAX_IMAGE_BYTES = 256 * 1024;
    private final AtomicFile file;

    HomeArtCache(Context context) {
        file = new AtomicFile(new File(context.getCacheDir(), "home-app-art.bin"));
    }

    List<MainActivity.App> read(PackageManager pm) {
        try (DataInputStream input = new DataInputStream(new java.io.BufferedInputStream(file.openRead(), 65536))) {
            if (input.readInt() != SCHEMA || !input.readUTF().equals(Locale.getDefault().toLanguageTag())) {
                return Collections.emptyList();
            }
            int count = input.readInt();
            if (count < 0 || count > MAX_APPS) return Collections.emptyList();
            List<MainActivity.App> result = new ArrayList<>(count);
            for (int i = 0; i < count; i++) {
                MainActivity.App app = new MainActivity.App();
                app.pkg = input.readUTF();
                app.label = input.readUTF();
                app.description = input.readUTF();
                app.tag = input.readUTF();
                app.color = input.readInt();
                app.updatedAt = input.readLong();
                byte[] icon = readImage(input);
                byte[] banner = readImage(input);
                if (icon.length == 0) continue;
                try {
                    PackageInfo installed = pm.getPackageInfo(app.pkg, 0);
                    if (installed.lastUpdateTime != app.updatedAt || !installed.applicationInfo.enabled) continue;
                    app.icon = BitmapFactory.decodeByteArray(icon, 0, icon.length);
                    if (banner.length > 0) app.banner = BitmapFactory.decodeByteArray(banner, 0, banner.length);
                    if (app.icon != null) result.add(app);
                } catch (PackageManager.NameNotFoundException ignored) { /* Uninstalled since the last launch. */ }
            }
            return result;
        } catch (IOException ignored) {
            return Collections.emptyList();
        }
    }

    void write(List<MainActivity.App> apps) {
        FileOutputStream stream = null;
        try {
            stream = file.startWrite();
            DataOutputStream output = new DataOutputStream(new java.io.BufferedOutputStream(stream, 65536));
            output.writeInt(SCHEMA);
            output.writeUTF(Locale.getDefault().toLanguageTag());
            output.writeInt(apps.size());
            for (MainActivity.App app : apps) {
                output.writeUTF(app.pkg);
                output.writeUTF(app.label);
                output.writeUTF(app.description);
                output.writeUTF(app.tag);
                output.writeInt(app.color);
                output.writeLong(app.updatedAt);
                writeImage(output, app.icon);
                writeImage(output, app.banner);
            }
            output.flush();
            file.finishWrite(stream);
        } catch (IOException ignored) {
            if (stream != null) file.failWrite(stream);
        }
    }

    private static byte[] readImage(DataInputStream input) throws IOException {
        int size = input.readInt();
        if (size < 0 || size > MAX_IMAGE_BYTES) throw new IOException("Invalid cached image size");
        byte[] bytes = new byte[size];
        input.readFully(bytes);
        return bytes;
    }

    private static void writeImage(DataOutputStream output, Bitmap image) throws IOException {
        if (image == null) {
            output.writeInt(0);
            return;
        }
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        if (!image.compress(Bitmap.CompressFormat.PNG, 100, bytes) || bytes.size() > MAX_IMAGE_BYTES) {
            throw new IOException("Unable to cache artwork");
        }
        output.writeInt(bytes.size());
        bytes.writeTo(output);
    }
}
