package com.cafeed28.omori;

import android.Manifest;
import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.DocumentsContract;
import android.provider.Settings;
import android.text.InputType;
import android.util.Log;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AlertDialog;
import androidx.preference.Preference;
import androidx.preference.PreferenceFragmentCompat;
import androidx.preference.PreferenceManager;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Paths;

public class SettingsFragment extends PreferenceFragmentCompat {
    public interface OnPreferencesUpdateListener {
        void onPreferencesUpdate(SharedPreferences preferences);
    }

    private OnPreferencesUpdateListener mListener;
    private final SharedPreferences.OnSharedPreferenceChangeListener prefListener = (preferences, key) -> updatePreferences(preferences);

    public static String PREFERENCE_DIRECTORY;
    public static String PREFERENCE_KEY;
    public static String PREFERENCE_ONELOADER;
    public static String PREFERENCE_LOGS;
    public static String PREFERENCE_LOGS_CLEAR;

    private SharedPreferences mPreferences;
    private ActivityResultLauncher<Uri> mOpenDocumentTree;
    private ActivityResultLauncher<String> mRequestPermission;
    private Dialog mOneLoaderDialog;
    private Activity mActivity;

    public void setOnPreferencesUpdateListener(OnPreferencesUpdateListener listener) {
        mListener = listener;
    }

    @Override
    public void onAttach(@NonNull Context context) {
        super.onAttach(context);
        mActivity = getActivity();

        PREFERENCE_DIRECTORY = getString(R.string.preference_directory);
        PREFERENCE_KEY = getString(R.string.preference_key);
        PREFERENCE_ONELOADER = getString(R.string.preference_oneloader);
        PREFERENCE_LOGS = getString(R.string.preference_logs);
        PREFERENCE_LOGS_CLEAR = getString(R.string.preference_logs_clear);

        mPreferences = PreferenceManager.getDefaultSharedPreferences(context);
        SecureKeyStore.migrateLegacyKey(context);
        mPreferences.registerOnSharedPreferenceChangeListener(prefListener);

        mOpenDocumentTree = registerForActivityResult(new ActivityResultContracts.OpenDocumentTree(), uri -> {
            if (uri == null) return;

            try {
                requireContext().getContentResolver().takePersistableUriPermission(
                        uri, Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);

                String documentId = DocumentsContract.getTreeDocumentId(uri);
                String[] parts = documentId.split(":", 2);
                if (parts.length != 2) throw new IOException("Unsupported storage document ID");

                File volumeRoot = "primary".equalsIgnoreCase(parts[0])
                        ? Environment.getExternalStorageDirectory()
                        : new File("/storage", parts[0]);
                File selected = new File(volumeRoot, parts[1]).getCanonicalFile();
                File canonicalRoot = volumeRoot.getCanonicalFile();
                if (!selected.toPath().startsWith(canonicalRoot.toPath())) {
                    throw new IOException("Selected directory is outside the storage volume");
                }
                if (!Files.isRegularFile(selected.toPath().resolve("index.html"))) {
                    Toast.makeText(context, "Selected directory is not a game directory (index.html not found)", Toast.LENGTH_LONG).show();
                    return;
                }

                Debug.i().log(Log.INFO, "selected game directory: %s", selected);
                mPreferences.edit().putString(PREFERENCE_DIRECTORY, selected.getAbsolutePath()).apply();
                updatePreferences(mPreferences);
            } catch (Exception e) {
                Debug.i().log(Log.ERROR, "Failed to use selected game directory: %s", e);
                Toast.makeText(context, "Unable to access selected game directory", Toast.LENGTH_LONG).show();
            }
        });

        mRequestPermission = registerForActivityResult(new ActivityResultContracts.RequestPermission(), granted -> {
            if (!granted) Toast.makeText(mActivity, "Storage permission is required", Toast.LENGTH_LONG).show();
            Toast.makeText(mActivity, "Restart app now", Toast.LENGTH_LONG).show();
            mActivity.finishAndRemoveTask();
        });

        mOneLoaderDialog = new AlertDialog.Builder(context)
                .setTitle("OneLoader is not installed")
                .setMessage("To use OneLoader, you must install it first")
                .setPositiveButton("Install", (d, w) -> startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("https://mods.one/mod/oneloader"))))
                .setNegativeButton("Cancel", (d, w) -> d.cancel())
                .create();
    }

    @Override
    public void onResume() {
        super.onResume();
        updatePreferences(mPreferences);
    }

    @Override
    public void onCreatePreferences(Bundle savedInstanceState, String rootKey) {
        setPreferencesFromResource(R.xml.preferences, rootKey);

        Preference directoryPreference = findPreference(PREFERENCE_DIRECTORY);
        Preference keyPreference = findPreference(PREFERENCE_KEY);
        Preference oneLoaderPreference = findPreference(PREFERENCE_ONELOADER);
        Preference logsPreference = findPreference(PREFERENCE_LOGS);
        Preference logsClearPreference = findPreference(PREFERENCE_LOGS_CLEAR);
        if (directoryPreference == null || keyPreference == null || oneLoaderPreference == null || logsPreference == null || logsClearPreference == null) return;

        directoryPreference.setOnPreferenceClickListener(preference -> {
            if (checkPermissions(mActivity)) mOpenDocumentTree.launch(null);
            else requestPermissions();
            return true;
        });
        keyPreference.setOnPreferenceClickListener(preference -> {
            showKeyDialog();
            return true;
        });
        logsPreference.setOnPreferenceClickListener(preference -> {
            Debug.i().save(mActivity);
            return true;
        });
        logsClearPreference.setOnPreferenceClickListener(preference -> {
            Debug.i().clear(mActivity, true);
            Toast.makeText(mActivity, "Restart app now", Toast.LENGTH_LONG).show();
            mActivity.finishAndRemoveTask();
            return true;
        });
        oneLoaderPreference.setOnPreferenceChangeListener((preference, newValue) -> {
            if ((boolean) newValue && !isOneLoaderInstalled()) {
                mOneLoaderDialog.show();
                return false;
            }
            return true;
        });
        updatePreferences(mPreferences);
    }

    private void showKeyDialog() {
        final Context appContext = requireContext().getApplicationContext();
        EditText input = new EditText(requireContext());
        input.setSingleLine(true);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        input.setImeOptions(EditorInfo.IME_ACTION_DONE);
        input.setHint("32-character runtime key");

        AlertDialog dialog = new AlertDialog.Builder(requireContext())
                .setTitle("Runtime decryption key")
                .setMessage("Enter the key obtained from launching your own OMORI installation. It is encrypted with Android Keystore and is not shown again.")
                .setView(input)
                .setPositiveButton("Save", (d, which) -> {
                    String value = input.getText().toString().trim();
                    if (!value.matches("(?i)[0-9a-f]{32}")) {
                        Toast.makeText(appContext, "Key must be 32 hexadecimal characters", Toast.LENGTH_LONG).show();
                        return;
                    }
                    if (!SecureKeyStore.save(appContext, value)) {
                        Toast.makeText(appContext, "Secure save failed: " + SecureKeyStore.getLastError(), Toast.LENGTH_LONG).show();
                        return;
                    }
                    if (isAdded()) updatePreferences(mPreferences);
                    Toast.makeText(appContext, "Key saved securely on this device", Toast.LENGTH_SHORT).show();
                })
                .setNeutralButton("Clear key", (d, which) -> {
                    SecureKeyStore.clear(appContext);
                    if (isAdded()) updatePreferences(mPreferences);
                })
                .setNegativeButton("Cancel", null)
                .create();
        dialog.show();
    }

    private void updatePreferences(SharedPreferences preferences) {
        if (!isAdded() || getContext() == null) return;
        if (mListener != null) mListener.onPreferencesUpdate(preferences);

        Preference directoryPreference = findPreference(PREFERENCE_DIRECTORY);
        Preference keyPreference = findPreference(PREFERENCE_KEY);
        Preference oneLoaderPreference = findPreference(PREFERENCE_ONELOADER);
        Preference logsPreference = findPreference(PREFERENCE_LOGS);
        Preference logsClearPreference = findPreference(PREFERENCE_LOGS_CLEAR);
        if (directoryPreference == null || keyPreference == null || oneLoaderPreference == null || logsPreference == null || logsClearPreference == null) return;

        directoryPreference.setSummary(String.format("Current: %s", preferences.getString(PREFERENCE_DIRECTORY, "not set")));
        keyPreference.setSummary(SecureKeyStore.hasKey(getContext().getApplicationContext()) ? "Saved securely on this device" : "Not set");
        oneLoaderPreference.setEnabled(canPlay(mActivity, mPreferences));

        boolean filesPermission = checkPermissions(mActivity);
        if (!logsPreference.isEnabled() && filesPermission) {
            Toast.makeText(mActivity, "Restart app now", Toast.LENGTH_LONG).show();
            mActivity.finishAndRemoveTask();
        }
        logsPreference.setEnabled(filesPermission);
        logsClearPreference.setEnabled(filesPermission);
    }

    private void requestPermissions() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Toast.makeText(mActivity, "Allow all files access", Toast.LENGTH_LONG).show();
            startActivity(new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:" + BuildConfig.APPLICATION_ID)));
        } else {
            mRequestPermission.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE);
        }
    }

    private boolean checkPermissions(Context context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) return Environment.isExternalStorageManager();
        return context.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED;
    }

    public boolean canPlay(Context context, SharedPreferences preferences) {
        String directory = preferences.getString(PREFERENCE_DIRECTORY, null);
        return directory != null && !directory.isEmpty()
                && SecureKeyStore.hasKey(context)
                && checkPermissions(context);
    }

    private boolean isOneLoaderInstalled() {
        String directory = mPreferences.getString(PREFERENCE_DIRECTORY, null);
        return directory != null && Files.exists(Paths.get(directory, "modloader", "early_loader.js"));
    }
}
