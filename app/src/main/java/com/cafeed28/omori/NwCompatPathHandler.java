package com.cafeed28.omori;

import android.content.res.AssetManager;
import android.util.Log;
import android.webkit.MimeTypeMap;
import android.webkit.WebResourceResponse;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.io.ByteArrayInputStream;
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

        Map<String, String> headers = new HashMap<>(2);
        headers.put("Pragma", "no-cache");
        headers.put("Cache-Control", "no-cache");
        return new WebResourceResponse(getMimeType(path), null, input);
    }
}
