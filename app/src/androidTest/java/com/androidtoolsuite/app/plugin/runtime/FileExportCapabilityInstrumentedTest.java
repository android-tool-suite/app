package com.androidtoolsuite.app.plugin.runtime;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import android.app.Activity;
import android.content.Context;
import android.graphics.Bitmap;
import android.provider.MediaStore;

import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;

import com.androidtoolsuite.runtime.contract.RuntimePluginManifest;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.util.List;
import java.io.ByteArrayOutputStream;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

@RunWith(AndroidJUnit4.class)
public final class FileExportCapabilityInstrumentedTest {
    @Test
    @androidx.test.filters.SdkSuppress(minSdkVersion = 29)
    public void galleryRequiresExplicitScopeAndPublishesOnlyVerifiedImages() throws Exception {
        Context context = ApplicationProvider.getApplicationContext();
        CapabilityRouter router = new CapabilityRouter();
        RecordingActions actions = new RecordingActions(router);
        var registrations = HostCapabilityProviders.registerActivityCapabilities(context, actions, router);
        var storage = PluginRuntime.get(context).storage();
        var resolver = context.getContentResolver();
        var images = MediaStore.Images.Media.EXTERNAL_CONTENT_URI;
        String id = "gallery-" + UUID.randomUUID();
        String[] args = {id + "%"};
        String selection = MediaStore.Images.Media.DISPLAY_NAME + " LIKE ?";
        JSONObject payload = new JSONObject().put("destination", "gallery").put("blobId", id)
                .put("fileName", id + ".png").put("mimeType", "image/png");
        var plain = RuntimePluginManifest.parse(manifest());
        var gallery = RuntimePluginManifest.parse(manifest().replace("\"mimeTypes\":", "\"gallery\":true,\"mimeTypes\":"));
        try {
            var denied = org.junit.Assert.assertThrows(ExecutionException.class, () ->
                    router.invoke(plain, "test.file_export", id, "file.export.save", payload, true, 10000)
                            .get(10, TimeUnit.SECONDS));
            assertEquals("CAPABILITY_UNDECLARED", ((CapabilityFailure) denied.getCause()).code);
            storage.importBlob("test.file_export", id, id, new byte[]{1,2,3});
            org.junit.Assert.assertThrows(ExecutionException.class, () ->
                    router.invoke(gallery, "test.file_export", id, "file.export.save", payload, true, 10000)
                            .get(10, TimeUnit.SECONDS));
            try (var cursor = resolver.query(images, null, selection, args, null)) {
                assertEquals(0, cursor.getCount());
            }
            ByteArrayOutputStream png = new ByteArrayOutputStream();
            Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, png);
            storage.importBlob("test.file_export", id, id, png.toByteArray());
            JSONObject saved = router.invoke(gallery, "test.file_export", id, "file.export.save",
                    payload, true, 10000).get(10, TimeUnit.SECONDS);
            assertEquals("gallery", saved.getString("destination"));
            assertEquals(png.size(), saved.getLong("size"));
            org.junit.Assert.assertNull(actions.blobId);
            try (var cursor = resolver.query(images, new String[]{"relative_path", "is_pending", "_size"},
                    selection, args, null)) {
                assertEquals(1, cursor.getCount());
                assertTrue(cursor.moveToFirst());
                assertEquals("Pictures/Android Tool Suite/", cursor.getString(0));
                assertEquals(0, cursor.getInt(1));
                assertEquals(png.size(), cursor.getLong(2));
            }
        } finally {
            resolver.delete(images, selection, args);
            storage.closeSession(id);
            storage.blobDelete("test.file_export", id);
            for (var registration : registrations) registration.close();
            router.close();
        }
    }

    @Test
    public void exportRequiresGestureAndDeclaredMimeScope() throws Exception {
        Context context = ApplicationProvider.getApplicationContext();
        CapabilityRouter router = new CapabilityRouter();
        RecordingActions actions = new RecordingActions(router);
        List<AutoCloseable> registrations = HostCapabilityProviders.registerActivityCapabilities(
                context,
                actions,
                router
        );
        RuntimePluginManifest manifest = RuntimePluginManifest.parse(manifest());
        JSONObject payload = new JSONObject()
                .put("blobId", "generated-image")
                .put("fileName", "Phigros-B30.png")
                .put("mimeType", "image/png");
        try {
            ExecutionException noGesture = org.junit.Assert.assertThrows(
                    ExecutionException.class,
                    () -> router.invoke(
                            manifest, "test.file_export", "export-session", "file.export.save",
                            payload, false, 10_000
                    ).get(1, TimeUnit.SECONDS)
            );
            assertEquals("CONSENT_REQUIRED", ((CapabilityFailure) noGesture.getCause()).code);

            JSONObject saved = router.invoke(
                    manifest, "test.file_export", "export-session", "file.export.save",
                    payload, true, 10_000
            ).get(1, TimeUnit.SECONDS);
            assertTrue(saved.getBoolean("saved"));
            assertEquals("generated-image", actions.blobId);

            JSONObject wrongMime = new JSONObject(payload.toString()).put("mimeType", "text/plain");
            ExecutionException undeclared = org.junit.Assert.assertThrows(
                    ExecutionException.class,
                    () -> router.invoke(
                            manifest, "test.file_export", "export-session", "file.export.save",
                            wrongMime, true, 10_000
                    ).get(1, TimeUnit.SECONDS)
            );
            assertEquals("CAPABILITY_UNDECLARED", ((CapabilityFailure) undeclared.getCause()).code);
        } finally {
            for (int index = registrations.size() - 1; index >= 0; index--) registrations.get(index).close();
            router.close();
        }
    }

    private static String manifest() {
        return "{"
                + "\"format\":\"ats-plugin\",\"formatVersion\":3,"
                + "\"plugin\":{\"id\":\"test.file_export\",\"title\":\"Export\","
                + "\"description\":\"Export test\",\"version\":\"1.0.0\","
                + "\"versionCode\":1,\"minHostVersionCode\":1,\"publisher\":\"test\",\"kind\":\"tool\"},"
                + "\"platforms\":[\"android\"],"
                + "\"runtime\":{\"ui\":[{\"id\":\"main\",\"type\":\"declarative\","
                + "\"entry\":\"ui/main.json\"}],\"background\":[],\"providers\":[]},"
                + "\"requires\":{\"plugins\":[],\"capabilities\":[{"
                + "\"id\":\"file.export\",\"version\":\"^1.0.0\",\"optional\":false,"
                + "\"scopes\":{\"mimeTypes\":[\"image/png\"],\"maxBytes\":1048576}}]},"
                + "\"provides\":{\"capabilities\":[]},"
                + "\"contributes\":{\"tools\":[{\"id\":\"main\",\"uiEntry\":\"main\"}],"
                + "\"homeWidgets\":[]},\"datasets\":[],\"tasks\":[]}"
                ;
    }

    private static final class RecordingActions implements HostActions {
        private final CapabilityRouter router;
        String blobId;

        RecordingActions(CapabilityRouter router) {
            this.router = router;
        }

        @Override public Activity activity() { return null; }
        @Override public void closeTool() { }
        @Override public void showMessage(String message) { }
        @Override public CapabilityRouter capabilityRouter() { return router; }
        @Override public void closeRuntimeSession(String sessionId) { }
        @Override public CompletableFuture<JSONObject> pickFile(
                String pluginId, String sessionId, JSONArray mimeTypes, int maxBytes
        ) {
            return CompletableFuture.failedFuture(new AssertionError("pickFile should not be called"));
        }
        @Override public CompletableFuture<JSONObject> saveFile(
                String pluginId,
                String sessionId,
                String blobId,
                String fileName,
                String mimeType,
                int maxBytes
        ) {
            this.blobId = blobId;
            try {
                return CompletableFuture.completedFuture(new JSONObject()
                        .put("saved", true)
                        .put("size", 42)
                        .put("sha256", "a".repeat(64)));
            } catch (Exception error) {
                return CompletableFuture.failedFuture(error);
            }
        }
        @Override public void requestNotificationPermission() { }
    }
}
