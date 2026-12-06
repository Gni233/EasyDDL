package app.easyddl.android;

import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.provider.OpenableColumns;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;

import org.json.JSONArray;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.URI;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;

final class CourseDraftAttachments {
    static final String HOST = "easyddl-attachments.invalid";

    record File(Uri address, String name) {}

    private CourseDraftAttachments() {}

    static List<Uri> selected(ClipData clip, Uri single) {
        var selected = new LinkedHashSet<Uri>();
        if (clip != null) {
            for (int i = 0; i < clip.getItemCount(); i++) {
                var address = clip.getItemAt(i).getUri();
                if (document(address)) selected.add(address);
            }
        } else if (document(single)) selected.add(single);
        return List.copyOf(selected);
    }

    private static boolean document(Uri address) {
        return address != null && ContentResolver.SCHEME_CONTENT.equals(address.getScheme()) && address.getAuthority() != null;
    }

    static boolean open(Context context, File file) {
        if (!document(file.address())) return false;
        var intent = new Intent(Intent.ACTION_VIEW, file.address()).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            context.startActivity(intent);
            return true;
        } catch (ActivityNotFoundException | IllegalArgumentException | SecurityException unavailable) {
            return false;
        }
    }

    static List<File> describe(ContentResolver resolver, List<Uri> selected) {
        var files = new ArrayList<File>();
        for (var address : selected) {
            String name = null;
            try (var cursor = resolver.query(address, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
                if (cursor != null && cursor.moveToFirst() && cursor.getColumnCount() > 0) name = cursor.getString(0);
            } catch (RuntimeException unavailable) {
                // Some document providers only implement opening a stream.
            }
            if (name == null || name.isBlank()) name = "附件 " + (files.size() + 1);
            files.add(new File(address, name));
        }
        return List.copyOf(files);
    }

    /** Only the embedded course document receives a response for this in-memory batch. */
    static final class Transfer {
        private final ContentResolver resolver;
        private final String origin;
        private final Map<String, File> routes;
        private final String manifest;
        private volatile boolean revoked;

        Transfer(ContentResolver resolver, String document, List<File> files) {
            this.resolver = resolver;
            var address = URI.create(document);
            origin = address.getScheme() + "://" + address.getRawAuthority();
            String prefix = "https://" + HOST + "/" + UUID.randomUUID() + "/";
            var routes = new LinkedHashMap<String, File>();
            var manifest = new JSONArray();
            for (var file : files) {
                String route = prefix + routes.size();
                routes.put(route, file);
                manifest.put(new JSONArray(List.of(route, file.name())));
            }
            this.routes = Map.copyOf(routes);
            this.manifest = manifest.toString();
        }

        String manifest() { return manifest; }

        Map<String, File> references() { return routes; }

        void revoke() { revoked = true; }

        WebResourceResponse respond(WebResourceRequest request) {
            var file = routes.get(request.getUrl().toString());
            if (revoked || file == null || request.isForMainFrame() || !"GET".equals(request.getMethod())) return unavailable();
            for (var header : request.getRequestHeaders().entrySet()) {
                if ("Origin".equalsIgnoreCase(header.getKey()) && !origin.equals(header.getValue())) return unavailable();
            }
            try {
                String type = resolver.getType(file.address());
                if (type == null) type = "application/octet-stream";
                var stream = resolver.openInputStream(file.address());
                if (stream == null) return unavailable();
                if (revoked) {
                    stream.close();
                    return unavailable();
                }
                return new WebResourceResponse(type, null, 200, "OK",
                        Map.of("Access-Control-Allow-Origin", origin, "Cache-Control", "no-store"), stream);
            } catch (IOException | RuntimeException unavailable) {
                return unavailable();
            }
        }
    }

    static WebResourceResponse unavailable() {
        return new WebResourceResponse("text/plain", "UTF-8", 404, "Not Found",
                Map.of("Cache-Control", "no-store"), new ByteArrayInputStream(new byte[0]));
    }
}
