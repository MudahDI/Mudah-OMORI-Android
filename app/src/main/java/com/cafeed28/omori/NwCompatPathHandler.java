package com.cafeed28.omori;

import android.content.res.AssetManager;
import android.util.Log;
import android.webkit.MimeTypeMap;
import android.webkit.WebResourceResponse;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public class NwCompatPathHandler {
    private final String TAG = this.getClass().getSimpleName();
    private final AssetManager mAssets;
    private final String mDirectory;

    private static final List<String> mOneLoaderBlockList = Arrays.asList(
            "js/libs/pixi.js",
            "js/libs/pixi-tilemap.js",
            "js/libs/pixi-picture.js"
    );

    public NwCompatPathHandler(AssetManager assets, String directory) {
        mAssets = assets;
        mDirectory = directory;
    }

    private static String getMimeType(@NonNull String path) {
        int lastIndex = path.lastIndexOf(".");
        String extension = lastIndex == -1 ? "" : path.substring(lastIndex + 1).toLowerCase();
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension);
    }

    private File resolveInsideGameDirectory(String path) throws IOException {
        File root = new File(mDirectory).getCanonicalFile();
        File candidate = new File(root, path).getCanonicalFile();
        if (!candidate.toPath().startsWith(root.toPath())) {
            throw new SecurityException("Resource path is outside the game directory");
        }
        return candidate;
    }

    @Nullable
    private InputStream handleGame(String path) {
        try {
            return Files.newInputStream(resolveInsideGameDirectory(path).toPath());
        } catch (IOException | SecurityException e) {
            if (!(e instanceof java.nio.file.NoSuchFileException)) {
                Debug.i().log(Log.WARN, "%s: rejected game resource '%s': %s", TAG, path, e.toString());
            }
        }
        return null;
    }

    @Nullable
    private InputStream handleAsset(String path) {
        InputStream input = null;
        if (BuildConfig.DEBUG) {
            try {
                input = Files.newInputStream(resolveInsideGameDirectory("assets/" + path).toPath());
            } catch (IOException | SecurityException e) {
                if (!(e instanceof java.nio.file.NoSuchFileException)) {
                    Debug.i().log(Log.WARN, "%s: rejected debug asset '%s': %s", TAG, path, e.toString());
                }
            }
        }
        if (input == null) {
            try {
                input = mAssets.open(path);
            } catch (IOException e) {
                if (!(e instanceof FileNotFoundException)) Debug.i().log(Log.ERROR, e.toString());
            }
        }
        return input;
    }

    /**
     * OneLoader injects mod plugins in patchplugins.js. Atlas Loader currently
     * crashes this Android WebView build because its $atlasData global is absent.
     * Remove only that plugin entry before RPG Maker initializes the plugin list.
     */
    private InputStream disableIncompatibleAtlasLoader(InputStream source) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int count;
        while ((count = source.read(buffer)) != -1) output.write(buffer, 0, count);
        source.close();

        String script = output.toString(StandardCharsets.UTF_8.name());
        String filter = "\\n;/* Android compatibility: disable Atlas Loader only */\\n" +
                "if (typeof $plugins !== 'undefined' && Array.isArray($plugins)) {\\n" +
                "  var __atlasBefore = $plugins.length;\\n" +
                "  $plugins = $plugins.filter(function (plugin) {\\n" +
                "    return !/(^|[^a-z])atlas[ _-]*loader([^a-z]|$)/i.test(String(plugin && plugin.name || ''));\\n" +
                "  });\\n" +
                "  if (window._logLine && __atlasBefore !== $plugins.length) window._logLine('[Android] Disabled incompatible Atlas Loader plugin');\\n" +
                "}\\n";
        script += filter;
        return new ByteArrayInputStream(script.getBytes(StandardCharsets.UTF_8));
    }

    public WebResourceResponse handle(String path, boolean oneLoader) {
        if (path == null || path.isEmpty() || path.startsWith("/") || path.indexOf('\0') >= 0) return null;

        boolean block = false;
        if (oneLoader) {
            block = mOneLoaderBlockList.contains(path);
            path = path.replace("index.html", "index-oneloader.html");
        }

        InputStream input;
        if (block) {
            input = new ByteArrayInputStream(new byte[0]);
        } else {
            input = handleAsset(path);
            if (input == null) input = handleGame(path);
            if (input == null) {
                Debug.i().log(Log.INFO, "%s: file not found: '%s' ('%s')", TAG, path, mDirectory);
                return null;
            }
        }

        if (oneLoader && "modloader/patchplugins.js".equals(path)) {
            try {
                input = disableIncompatibleAtlasLoader(input);
                Debug.i().log(Log.INFO, "%s: applied Atlas Loader compatibility filter", TAG);
            } catch (IOException e) {
                Debug.i().log(Log.ERROR, "%s: failed to patch OneLoader plugin list: %s", TAG, e.toString());
            }
        }

        Map<String, String> headers = new HashMap<>(2);
        headers.put("Pragma", "no-cache");
        headers.put("Cache-Control", "no-cache");
        return new WebResourceResponse(getMimeType(path), null, input);
    }
}
