package com.cafeed28.omori;

import android.util.Log;
import android.webkit.JavascriptInterface;
import android.webkit.WebView;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

public class NwCompat {
    public static final String INTERFACE = "nwcompat";

    private final WebView mView;
    private final String mDataDirectory;
    private final String mGameDirectory;
    private final String mKey;

    private final Base64.Decoder mDecoder = Base64.getDecoder();
    private final Base64.Encoder mEncoder = Base64.getEncoder();

    public NwCompat(WebView view, String dataDirectory, String gameDirectory, String key) {
        mView = view;
        mDataDirectory = dataDirectory;
        mGameDirectory = gameDirectory;
        mKey = key;
    }

    @JavascriptInterface
    public void asyncCall(int id, String methodName, String args) {
        // Do not expose arbitrary public Java methods through reflection.
        if (!"fsReadFileAsync".equals(methodName)) {
            jsResolve(id, false, "Unsupported native method");
            return;
        }

        new Thread(() -> {
            try {
                JSONObject params = new JSONObject(args);
                String result = (String) getClass().getMethod(methodName, JSONObject.class).invoke(this, params);
                jsResolve(id, true, result);
            } catch (InvocationTargetException e) {
                jsResolve(id, false, String.valueOf(e.getCause()));
            } catch (Exception e) {
                jsResolve(id, false, e.toString());
            }
        }).start();
    }

    private void jsResolve(int id, boolean success, String result) {
        String value = result == null ? "null" : JSONObject.quote(result);
        String code = String.format("nwcompat.async.callback(%d, %b, %s)", id, success, value);
        Debug.i().log(Log.DEBUG, code);
        mView.post(() -> mView.evaluateJavascript(code, null));
    }

    /**
     * Android filesystems are case-sensitive, but OMORI's original Windows
     * runtime may request paths with different letter casing (e.g. Languages
     * vs languages). Resolve each existing path segment case-insensitively.
     */
    private File resolveCaseInsensitive(File candidate) {
        Path absolute = candidate.toPath().toAbsolutePath().normalize();
        Path root = absolute.getRoot();
        File current = root == null ? new File("/") : root.toFile();
        for (Path segment : absolute) {
            String name = segment.toString();
            File next = new File(current, name);
            if (!next.exists()) {
                File[] children = current.listFiles();
                if (children != null) {
                    for (File child : children) {
                        if (child.getName().equalsIgnoreCase(name)) {
                            next = child;
                            break;
                        }
                    }
                }
            }
            current = next;
        }
        return current;
    }

    /**
     * Resolve a path only inside the selected game folder or this app's private files.
     * Canonical paths also prevent traversal through ../ and existing symbolic links.
     */
    private Path safePath(String rawPath) throws IOException {
        if (rawPath == null || rawPath.isEmpty()) throw new IOException("Empty path");

        File candidate = new File(rawPath);
        if (!candidate.isAbsolute()) candidate = new File(mGameDirectory, rawPath);
        Path resolved = resolveCaseInsensitive(candidate).getCanonicalFile().toPath();

        Path gameRoot = new File(mGameDirectory).getCanonicalFile().toPath();
        Path dataRoot = new File(mDataDirectory).getCanonicalFile().toPath();
        if (!resolved.startsWith(gameRoot) && !resolved.startsWith(dataRoot)) {
            throw new SecurityException("Path is outside permitted game/app directories");
        }
        return resolved;
    }

    @JavascriptInterface
    public String getNativeInfo() {
        var webViewPackage = WebView.getCurrentWebViewPackage();
        try {
            JSONObject result = new JSONObject();
            result.put("dataDirectory", mDataDirectory);
            result.put("gameDirectory", mGameDirectory);
            result.put("key", mKey);
            result.put("webViewPackage", webViewPackage != null ? webViewPackage.packageName : "unknown");
            result.put("webViewVersion", webViewPackage != null ? webViewPackage.versionName : "unknown");
            result.put("hostVersion", BuildConfig.VERSION_NAME);
            return result.toString();
        } catch (JSONException e) {
            Debug.i().log(Log.ERROR, e.toString());
            return "{}";
        }
    }

    @JavascriptInterface
    public int fsStat(String path) {
        try {
            File file = safePath(path).toFile();
            if (file.isFile()) return 1;
            if (file.isDirectory()) return 2;
        } catch (Exception e) {
            Debug.i().log(Log.WARN, "Blocked/failed stat path: %s", e.toString());
        }
        return -1;
    }

    @JavascriptInterface
    public String fsReadDir(String path) {
        try {
            File[] files = safePath(path).toFile().listFiles();
            if (files == null) return "";
            List<String> names = new ArrayList<>();
            for (File file : files) names.add(file.getName());
            return String.join(":", names);
        } catch (Exception e) {
            Debug.i().log(Log.WARN, "Blocked/failed directory read: %s", e.toString());
            return "";
        }
    }

    @JavascriptInterface
    public void fsMkDir(String path) {
        try {
            safePath(path).toFile().mkdirs();
        } catch (Exception e) {
            Debug.i().log(Log.ERROR, "Blocked/failed mkdir: %s", e.toString());
        }
    }

    public String fsReadFileAsync(JSONObject args) throws JSONException {
        return fsReadFile(args.getString("path"));
    }

    @JavascriptInterface
    public String fsReadFile(String path) {
        try {
            return mEncoder.encodeToString(Files.readAllBytes(safePath(path)));
        } catch (IOException e) {
            if (!(e instanceof NoSuchFileException)) Debug.i().log(Log.ERROR, e.toString());
            return null;
        } catch (SecurityException e) {
            Debug.i().log(Log.WARN, e.toString());
            return null;
        }
    }

    @JavascriptInterface
    public void fsWriteFile(String path, byte[] data) {
        try {
            Files.write(safePath(path), data);
        } catch (Exception e) {
            Debug.i().log(Log.ERROR, "Blocked/failed file write: %s", e.toString());
        }
    }

    @JavascriptInterface
    public void fsUnlink(String path) {
        try {
            Files.deleteIfExists(safePath(path));
        } catch (Exception e) {
            Debug.i().log(Log.ERROR, "Blocked/failed file delete: %s", e.toString());
        }
    }

    @JavascriptInterface
    public void fsRename(String path, String newPath) {
        try {
            Files.move(safePath(path), safePath(newPath));
        } catch (Exception e) {
            Debug.i().log(Log.ERROR, "Blocked/failed file move: %s", e.toString());
        }
    }
}
