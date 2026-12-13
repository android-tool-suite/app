package com.androidtoolsuite.app.plugin.runtime;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Environment;
import android.provider.MediaStore;
import android.util.Base64;

import androidx.annotation.RequiresApi;

import com.androidtoolsuite.app.BuildConfig;
import com.androidtoolsuite.app.host.ExportFileNames;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Locale;

/** Writes only newly created, unpublished images. Never accepts a caller-supplied URI or directory. */
final class GalleryExport {
    static void validate(CapabilityCall call, String name, String mime) throws CapabilityFailure {
        if (!Boolean.TRUE.equals(call.scopes.opt("gallery"))) {
            throw new CapabilityFailure("CAPABILITY_UNDECLARED", "Gallery export is outside declared scope", false);
        }
        String lower = name.toLowerCase(Locale.ROOT);
        if (lower.startsWith(".") || !(switch (mime) {
            case "image/png" -> lower.endsWith(".png");
            case "image/jpeg" -> lower.endsWith(".jpg") || lower.endsWith(".jpeg");
            case "image/webp" -> lower.endsWith(".webp");
            default -> false;
        })) throw CapabilityFailure.invalid("Expected a PNG, JPEG or WebP image with matching extension");
    }

    @RequiresApi(29)
    static JSONObject save(Context context, CapabilityCall call, String blobId, String name, String mime,
                           int limit) throws CapabilityFailure {
        StorageService storage = PluginRuntime.get(context).storage();
        ContentResolver resolver = context.getContentResolver();
        JSONObject opened = storage.blobOpenRead(call.pluginId, call.sessionId, blobId);
        if (!opened.optBoolean("found")) throw CapabilityFailure.invalid("Export Blob does not exist");
        String handle = opened.optString("handle");
        Uri pending = null;
        try {
            long size = opened.getLong("size");
            if (size < 1 || size > limit) throw new CapabilityFailure("RESOURCE_LIMIT", "Invalid image size", false);
            ContentValues values = new ContentValues();
            values.put(MediaStore.Images.Media.DISPLAY_NAME, ExportFileNames.forBuild(name, BuildConfig.DEBUG));
            values.put(MediaStore.Images.Media.MIME_TYPE, mime);
            values.put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/Android Tool Suite");
            values.put(MediaStore.Images.Media.IS_PENDING, 1);
            pending = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values);
            if (pending == null) throw new IOException();
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            try (OutputStream out = resolver.openOutputStream(pending, "w")) {
                if (out == null) throw new IOException();
                for (long offset = 0; offset < size;) {
                    checkDeadline(call);
                    JSONObject part = storage.blobRead(call.pluginId, call.sessionId, handle, offset, 128 * 1024);
                    byte[] chunk = Base64.decode(part.getString("bytes"), Base64.DEFAULT);
                    if (chunk.length == 0 || offset + chunk.length > size) throw new IOException();
                    digest.update(chunk);
                    out.write(chunk);
                    offset += chunk.length;
                }
            }
            String hash = StorageService.hex(digest.digest());
            if (!hash.equalsIgnoreCase(opened.getString("sha256"))) throw new IOException();
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            try (InputStream input = resolver.openInputStream(pending)) {
                BitmapFactory.decodeStream(input, null, bounds);
            }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0 || !mime.equals(bounds.outMimeType)) {
                throw CapabilityFailure.invalid("Invalid or mismatched image data");
            }
            JSONObject result = new JSONObject().put("saved", true).put("size", size)
                    .put("sha256", hash).put("destination", "gallery");
            values.clear();
            values.put(MediaStore.Images.Media.IS_PENDING, 0);
            checkDeadline(call);
            if (resolver.update(pending, values, null, null) != 1) throw new IOException();
            pending = null;
            return result;
        } catch (IOException | JSONException | NoSuchAlgorithmException | RuntimeException error) {
            throw new CapabilityFailure("INTERNAL", "无法保存到相册，请检查可用存储空间", true);
        } finally {
            if (pending != null) {
                try { resolver.delete(pending, null, null); } catch (RuntimeException ignored) {}
            }
            try { storage.blobClose(call.pluginId, call.sessionId, handle); } catch (CapabilityFailure ignored) {}
        }
    }

    private static void checkDeadline(CapabilityCall call) throws CapabilityFailure {
        if (Thread.currentThread().isInterrupted() || System.currentTimeMillis() >= call.deadlineEpochMillis) {
            throw new CapabilityFailure("TIMEOUT", "Gallery export timed out", true);
        }
    }
}
