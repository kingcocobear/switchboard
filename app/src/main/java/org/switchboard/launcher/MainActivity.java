package org.switchboard.launcher;

import android.Manifest;
import android.app.Activity;
import android.app.DownloadManager;
import android.app.NotificationManager;
import android.content.ClipData;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.AlarmClock;
import android.provider.CalendarContract;
import android.provider.OpenableColumns;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.provider.Settings;
import android.speech.RecognizerIntent;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.util.Base64;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/** The whole native side: a WebView for the interface, plus the few things a web page can't do. */
public class MainActivity extends Activity {
    static final String PAGE = "file:///android_asset/index.html";
    private static final String GOOGLE_DRIVE = "com.google.android.apps.docs";
    private static final int SPEECH = 1;
    private static final int PICK_FILE = 2;
    private static final int SAVE_TEXT = 3;
    private static final int PAGE_FILES = 4;
    private static final int NOTIFY = 5;
    private static final int NOTIFY_EVENTS = 6;
    private static final int VOICE_TYPING = 7;

    private final ExecutorService pool = Executors.newFixedThreadPool(4);
    /** Questions to models wait here, so a slow model can't hold up news, icons or files. */
    private final ExecutorService asking = Executors.newCachedThreadPool();
    private final Map<String, HttpURLConnection> live = new ConcurrentHashMap<>();
    private final Bridge bridge = new Bridge();
    private WebView web;
    private SharedPreferences keys;
    private boolean pageReady;
    private boolean openAsk;
    private boolean openNews;
    private TextToSpeech voice;
    private boolean voiceReady;
    private String uploadTo; // home drive address for the file being picked; empty means Google Drive
    private String textToSave;
    private ValueCallback<Uri[]> pageFiles; // the page is waiting for fonts or pictures
    private int wakeAt; // minutes after midnight, while Android asks about notifications

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        keys = getSharedPreferences("keys", MODE_PRIVATE);
        openAsk = isAssist(getIntent());
        openNews = Alerts.NEWS.equals(getIntent().getAction());
        // only test builds can be inspected from a computer
        WebView.setWebContentsDebuggingEnabled((getApplicationInfo().flags & ApplicationInfo.FLAG_DEBUGGABLE) != 0);
        web = new WebView(this);
        web.setBackgroundColor(0xFF5A1A2B);
        web.getSettings().setJavaScriptEnabled(true);
        web.getSettings().setDomStorageEnabled(true);
        // The bridge must only ever be reachable from our own page.
        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                return !PAGE.equals(r.getUrl().toString());
            }
        });
        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onShowFileChooser(WebView v, ValueCallback<Uri[]> done, FileChooserParams p) {
                if (pageFiles != null) pageFiles.onReceiveValue(null);
                pageFiles = done;
                String[] kinds = p.getAcceptTypes();
                boolean pictures = kinds.length > 0 && kinds[0].startsWith("image/");
                try {
                    startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT)
                            .addCategory(Intent.CATEGORY_OPENABLE).setType(pictures ? "image/*" : "*/*")
                            .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, p.getMode() == FileChooserParams.MODE_OPEN_MULTIPLE),
                            PAGE_FILES);
                } catch (Exception e) {
                    pageFiles = null;
                    js("onProblem('This phone has no file picker')");
                    return false;
                }
                return true;
            }
        });
        web.addJavascriptInterface(bridge, "Native");
        setContentView(web);
        web.loadUrl(PAGE);
    }

    private static boolean isAssist(Intent i) {
        return i != null && (Intent.ACTION_ASSIST.equals(i.getAction()) || AssistSessions.SHOW.equals(i.getAction()));
    }

    @Override
    protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        setIntent(i);
        if (isAssist(i)) {
            if (pageReady) showAssist(); else openAsk = true;
        } else if (Alerts.NEWS.equals(i.getAction())) {
            if (pageReady) js("openNews()"); else openNews = true;
        } else if (pageReady) {
            js("goHome()");
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (RingService.ringing) start(new Intent(this, WakeActivity.class));
        if (pageReady) loadApps(); // picks up apps installed or removed meanwhile
    }

    @Override
    public void onBackPressed() {
        js("goBack()"); // a home screen never closes
    }

    @Override
    protected void onDestroy() {
        if (voice != null) voice.shutdown();
        for (HttpURLConnection c : live.values()) asking.execute(c::disconnect);
        asking.shutdown();
        pool.shutdownNow();
        web.destroy();
        super.onDestroy();
    }

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request == PAGE_FILES) { // must always be answered, even with nothing, or the page can't ask again
            if (pageFiles != null) pageFiles.onReceiveValue(result == RESULT_OK ? picked(data) : null);
            pageFiles = null;
            return;
        }
        if (result != RESULT_OK || data == null) return;
        if (request == PICK_FILE && data.getData() != null) sendFile(data.getData());
        if (request == SAVE_TEXT && data.getData() != null) writeText(data.getData());
        if (request != SPEECH) return;
        ArrayList<String> said = data.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS);
        if (said != null && !said.isEmpty()) js("onSpeech(" + JSONObject.quote(said.get(0)) + ")");
    }

    private static Uri[] picked(Intent data) {
        if (data == null) return null;
        ClipData many = data.getClipData();
        if (many == null) return data.getData() == null ? null : new Uri[]{data.getData()};
        Uri[] out = new Uri[many.getItemCount()];
        for (int i = 0; i < out.length; i++) out[i] = many.getItemAt(i).getUri();
        return out;
    }

    // ---- Wake-up call: see WakeUp, RingService and WakeActivity ----

    private boolean canNotify() {
        return getSystemService(NotificationManager.class).areNotificationsEnabled();
    }

    private void startWake() {
        if (!canNotify()) {
            js("onWake(false,'Not set. Allow notifications for Switchboard in Settings, so the alarm can show its buttons.')");
            return;
        }
        if (!WakeUp.allowed(this)) {
            js("onWake(false,'Not set. Allow alarms for Switchboard in Settings.')");
            return;
        }
        WakeUp.set(this, wakeAt / 60, wakeAt % 60);
        boolean full = Build.VERSION.SDK_INT < 34
                || getSystemService(NotificationManager.class).canUseFullScreenIntent();
        js(full ? "onWake(true,'Set. It rings every day at that time.')"
                : "onWake(true,'Set. To see your character on the lock screen, allow full screen notifications for Switchboard in Settings.')");
    }

    @Override
    public void onRequestPermissionsResult(int request, String[] names, int[] results) {
        super.onRequestPermissionsResult(request, names, results);
        if (request == NOTIFY) startWake();
        if (request == VOICE_TYPING) {
            boolean ok = results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED;
            if (ok) bridge.openAssistSettings();
            else js("onProblem('Without the microphone, voice typing in other apps would stop working, so nothing was changed.')");
        }
        if (request == NOTIFY_EVENTS) js("onAlerts(" + canNotify() + ")");
    }

    /** Opens the chat, with the screen the user was looking at if Android shared it. */
    private void showAssist() {
        JSONObject screen = AssistSessions.take();
        js(screen == null ? "openAsk()" : "onScreen(" + screen + ")");
    }

    // ---- Reading answers out loud, with the phone's own voice ----

    private void sayNow(String text, float speed) {
        voice.setSpeechRate(speed);
        voice.stop();
        int most = Math.min(TextToSpeech.getMaxSpeechInputLength() - 1, 3500), n = 0;
        for (int from = 0; from < text.length(); n++) {
            int to = Math.min(text.length(), from + most);
            int space = to < text.length() ? text.lastIndexOf(' ', to) : to;
            if (space > from) to = space;
            boolean last = to >= text.length();
            if (voice.speak(text.substring(from, to), n == 0 ? TextToSpeech.QUEUE_FLUSH : TextToSpeech.QUEUE_ADD, null,
                    last ? "last" : "part") != TextToSpeech.SUCCESS) {
                js("onSpoken('This phone could not read that out loud')");
                return;
            }
            from = to;
        }
    }

    private void js(String code) {
        runOnUiThread(() -> {
            if (!isDestroyed()) web.evaluateJavascript(code, null);
        });
    }

    private void start(Intent i) {
        startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
    }

    private List<ResolveInfo> launchable() {
        return getPackageManager().queryIntentActivities(
                new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0);
    }

    private void loadApps() {
        pool.execute(() -> {
            try {
                PackageManager pm = getPackageManager();
                List<ResolveInfo> found = launchable();
                found.sort((a, b) -> a.loadLabel(pm).toString().compareToIgnoreCase(b.loadLabel(pm).toString()));
                JSONArray out = new JSONArray();
                for (ResolveInfo r : found) {
                    String p = r.activityInfo.packageName;
                    if (p.equals(getPackageName())) continue;
                    out.put(new JSONObject().put("p", p).put("label", r.loadLabel(pm).toString())
                            .put("icon", png(r.loadIcon(pm))));
                }
                js("onApps(" + out + ")");
            } catch (Exception e) {
                js("onProblem('The app list could not be loaded')");
            }
        });
    }

    private static String png(Drawable d) {
        Bitmap b = Bitmap.createBitmap(144, 144, Bitmap.Config.ARGB_8888);
        d.setBounds(0, 0, 144, 144);
        d.draw(new Canvas(b));
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        b.compress(Bitmap.CompressFormat.PNG, 100, o);
        return Base64.encodeToString(o.toByteArray(), Base64.NO_WRAP);
    }

    // ---- Files: Google Drive goes through its own app, a home drive over the home network ----

    private void sendFile(Uri file) {
        String to = uploadTo;
        uploadTo = null;
        if (to == null) {
            js("onProblem('Android closed Switchboard while you were picking. Try again.')");
        } else if (to.isEmpty()) {
            String type = getContentResolver().getType(file);
            Intent i = new Intent(Intent.ACTION_SEND).setPackage(GOOGLE_DRIVE)
                    .setType(type == null ? "application/octet-stream" : type)
                    .putExtra(Intent.EXTRA_STREAM, file)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            i.setClipData(ClipData.newRawUri(null, file));
            try {
                start(i);
            } catch (Exception e) {
                js("onProblem('Google Drive is not installed on this phone')");
            }
        } else {
            pool.execute(() -> {
                try {
                    String name = "file";
                    long size = -1;
                    try (Cursor c = getContentResolver().query(file, null, null, null, null)) {
                        if (c != null && c.moveToFirst()) {
                            int n = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                            int s = c.getColumnIndex(OpenableColumns.SIZE);
                            if (n >= 0 && !c.isNull(n)) name = c.getString(n);
                            if (s >= 0 && !c.isNull(s)) size = c.getLong(s);
                        }
                    }
                    if (size < 0) {
                        js("onProblem('That app would not say how big the file is. Save it to the phone first.')");
                        return;
                    }
                    name = name.replaceAll("[\\\\/:\\p{Cntrl}]", "_").replaceFirst("^\\.+", "_");
                    try (InputStream in = getContentResolver().openInputStream(file)) {
                        put(to + Uri.encode(name), in, size);
                    }
                } catch (Exception e) {
                    js("onProblem('That file could not be sent to your home drive')");
                }
            });
        }
    }

    private void writeText(Uri file) {
        String text = textToSave;
        textToSave = null;
        if (text == null) {
            js("onProblem('Android closed Switchboard while you were picking. Try again.')");
            return;
        }
        pool.execute(() -> {
            try (OutputStream o = getContentResolver().openOutputStream(file, "wt")) {
                o.write(text.getBytes(StandardCharsets.UTF_8));
                js("onDrive('Chats saved')");
            } catch (Exception e) {
                js("onProblem('The chats could not be saved there')");
            }
        });
    }

    private void put(String to, InputStream in, long size) throws Exception {
        URL url = new URL(to);
        if (!"https".equals(url.getProtocol()) && !isPrivate(url.getHost())) {
            js("onProblem('That address is not encrypted, so nothing was sent')");
            return;
        }
        HttpURLConnection c = (HttpURLConnection) url.openConnection();
        try {
            c.setInstanceFollowRedirects(false);
            c.setConnectTimeout(15000);
            c.setReadTimeout(60000);
            c.setRequestMethod("PUT");
            c.setDoOutput(true);
            c.setFixedLengthStreamingMode(size);
            c.setRequestProperty("Content-Type", "application/octet-stream");
            c.setRequestProperty("Authorization", "Bearer " + readKey("drive"));
            try (OutputStream o = c.getOutputStream()) {
                byte[] buf = new byte[65536];
                for (int n; (n = in.read(buf)) > 0; ) o.write(buf, 0, n);
            }
            int status = c.getResponseCode();
            js(status == 201 ? "onDrive('Saved to your home drive')"
                    : "onProblem('Your home drive refused that, error " + status + "')");
        } finally {
            c.disconnect();
        }
    }

    // ---- API keys: encrypted with a key that never leaves the phone's keystore ----

    private static SecretKey master() throws Exception {
        KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
        ks.load(null);
        SecretKey k = (SecretKey) ks.getKey("switchboard", null);
        if (k != null) return k;
        KeyGenerator g = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        g.init(new KeyGenParameterSpec.Builder("switchboard",
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build());
        return g.generateKey();
    }

    private String readKey(String id) throws Exception {
        String s = keys.getString(id, null);
        if (s == null) return "";
        String[] part = s.split(":");
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.DECRYPT_MODE, master(), new GCMParameterSpec(128, Base64.decode(part[0], Base64.NO_WRAP)));
        return new String(c.doFinal(Base64.decode(part[1], Base64.NO_WRAP)), StandardCharsets.UTF_8);
    }

    /** Plain http is fine at home, but a key must not cross the internet that way. */
    private static boolean isPrivate(String h) {
        return h.equals("localhost") || h.endsWith(".local")
                || h.matches("(127|10)(\\.\\d{1,3}){3}|192\\.168(\\.\\d{1,3}){2}|172\\.(1[6-9]|2\\d|3[01])(\\.\\d{1,3}){2}"
                + "|100\\.(6[4-9]|[7-9]\\d|1[01]\\d|12[0-7])(\\.\\d{1,3}){2}");
    }

    private static String readAll(InputStream in) throws IOException {
        if (in == null) return "";
        try (InputStream i = in) {
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            for (int n; (n = i.read(buf)) > 0; ) o.write(buf, 0, n);
            return new String(o.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    private static String readUpTo(InputStream in, int most) throws IOException {
        try (InputStream i = in) {
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            for (int n; (n = i.read(buf)) > 0; ) {
                o.write(buf, 0, n);
                if (o.size() > most) throw new IOException("too big");
            }
            return new String(o.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    private void feedReply(String id, boolean ok, String text) {
        js("onFeed(" + JSONObject.quote(id) + "," + ok + "," + JSONObject.quote(text) + ")");
    }

    private void reply(String id, int status, String text) {
        js("onReply(" + JSONObject.quote(id) + "," + status + "," + JSONObject.quote(text) + ")");
    }

    /** Everything the page can call. These run off the main thread. */
    private class Bridge {
        @JavascriptInterface
        public void ready() {
            for (String id : live.keySet()) cancel(id);   // left over from before the page reloaded
            runOnUiThread(() -> {
                pageReady = true;
                if (openAsk) showAssist();
                else if (openNews) js("openNews()");
                openAsk = openNews = false;
                loadApps();
            });
        }

        @JavascriptInterface
        public void launch(String pkg) {
            Intent i = getPackageManager().getLaunchIntentForPackage(pkg);
            if (i == null) {
                js("onProblem('That app is no longer installed')");
                return;
            }
            start(i);
        }

        @JavascriptInterface
        public void listen() {
            runOnUiThread(() -> {
                try {
                    startActivityForResult(new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                                    RecognizerIntent.LANGUAGE_MODEL_FREE_FORM), SPEECH);
                } catch (Exception e) {
                    js("onProblem('This phone has no speech service installed')");
                }
            });
        }

        @JavascriptInterface
        public void speak(String text, float speed) {
            runOnUiThread(() -> {
                if (voice != null && voiceReady) {
                    sayNow(text, speed);
                    return;
                }
                if (voice != null) voice.shutdown();
                voice = new TextToSpeech(MainActivity.this, status -> runOnUiThread(() -> {
                    voiceReady = status == TextToSpeech.SUCCESS;
                    if (!voiceReady) {
                        js("onSpoken('This phone has no voice installed for reading out loud')");
                        return;
                    }
                    voice.setOnUtteranceProgressListener(new UtteranceProgressListener() {
                        @Override
                        public void onStart(String id) {
                        }

                        @Override
                        public void onDone(String id) {
                            if ("last".equals(id)) js("onSpoken('')");
                        }

                        @Override
                        public void onError(String id) {
                            js("onSpoken('This phone could not read that out loud')");
                        }
                    });
                    sayNow(text, speed);
                }));
            });
        }

        @JavascriptInterface
        public void hush() {
            runOnUiThread(() -> {
                if (voice != null) voice.stop();
            });
        }

        /** Android lists the assistant choice in different places, so try the closest one first. */
        @JavascriptInterface
        public void assistSettings() {
            if (Build.VERSION.SDK_INT <= 30 && AssistSpeech.other(MainActivity.this) != null
                    && checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                runOnUiThread(() -> requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, VOICE_TYPING));
                return;
            }
            openAssistSettings();
        }

        private void openAssistSettings() {
            for (String a : new String[]{Settings.ACTION_VOICE_INPUT_SETTINGS,
                    Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS, Settings.ACTION_SETTINGS}) {
                try {
                    start(new Intent(a));
                    return;
                } catch (Exception ignored) {
                    // this phone doesn't have that page
                }
            }
        }

        @JavascriptInterface
        public boolean isAssistant() {
            String s = Settings.Secure.getString(getContentResolver(), "assistant");
            return s != null && s.startsWith(getPackageName() + "/");
        }

        @JavascriptInterface
        public void phoneSettings() {
            start(new Intent(Settings.ACTION_SETTINGS));
        }

        @JavascriptInterface
        public boolean micFirst() {
            return Build.VERSION.SDK_INT <= 30 && AssistSpeech.other(MainActivity.this) != null;
        }

        /** Asks Android to allow notifications if needed. The answer comes back in onAlerts. */
        @JavascriptInterface
        public void allowAlerts() {
            runOnUiThread(() -> {
                if (Build.VERSION.SDK_INT >= 33 && !canNotify()) {
                    requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, NOTIFY_EVENTS);
                } else {
                    js("onAlerts(" + canNotify() + ")");
                }
            });
        }

        @JavascriptInterface
        public void planAlerts(String json) {
            Alerts.plan(MainActivity.this, json);
        }

        @JavascriptInterface
        public void setWake(int hour, int minute) {
            if (hour < 0 || hour > 23 || minute < 0 || minute > 59) return;
            runOnUiThread(() -> {
                wakeAt = hour * 60 + minute;
                if (Build.VERSION.SDK_INT >= 33 && !canNotify()) {
                    requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, NOTIFY);
                } else {
                    startWake();
                }
            });
        }

        @JavascriptInterface
        public void clearWake() {
            WakeUp.clear(MainActivity.this);
        }

        @JavascriptInterface
        public boolean hasKey(String id) {
            return keys.contains(id);
        }

        @JavascriptInterface
        public boolean saveKey(String id, String key) {
            try {
                Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
                c.init(Cipher.ENCRYPT_MODE, master());
                byte[] sealed = c.doFinal(key.getBytes(StandardCharsets.UTF_8));
                return keys.edit().putString(id, Base64.encodeToString(c.getIV(), Base64.NO_WRAP) + ":"
                        + Base64.encodeToString(sealed, Base64.NO_WRAP)).commit();
            } catch (Exception e) {
                return false;
            }
        }

        @JavascriptInterface
        public void dropKey(String id) {
            keys.edit().remove(id).apply();
        }

        /** Lets the user pick a file, then sends it. An empty address means Google Drive. */
        @JavascriptInterface
        public void driveAdd(String to) {
            runOnUiThread(() -> {
                uploadTo = to;
                try {
                    startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT)
                            .addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), PICK_FILE);
                } catch (Exception e) {
                    js("onProblem('This phone has no file picker')");
                }
            });
        }

        /** Saves text. For Google Drive, Android's own save screen opens and the user chooses Drive there. */
        @JavascriptInterface
        public void driveText(String to, String name, String text) {
            if (!to.isEmpty()) {
                pool.execute(() -> {
                    byte[] b = text.getBytes(StandardCharsets.UTF_8);
                    try {
                        put(to, new ByteArrayInputStream(b), b.length);
                    } catch (Exception e) {
                        js("onProblem('Your home drive could not be reached')");
                    }
                });
                return;
            }
            runOnUiThread(() -> {
                textToSave = text;
                try {
                    startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT)
                            .addCategory(Intent.CATEGORY_OPENABLE).setType("text/plain")
                            .putExtra(Intent.EXTRA_TITLE, name), SAVE_TEXT);
                } catch (Exception e) {
                    js("onProblem('This phone has no file picker')");
                }
            });
        }

        /** Downloads from the home drive to the phone's Downloads folder. */
        @JavascriptInterface
        public void driveGet(String from, String name) {
            try {
                Uri u = Uri.parse(from);
                if (!"https".equals(u.getScheme()) && !isPrivate(u.getHost())) {
                    js("onProblem('That address is not encrypted, so nothing was sent')");
                    return;
                }
                getSystemService(DownloadManager.class).enqueue(new DownloadManager.Request(u)
                        .addRequestHeader("Authorization", "Bearer " + readKey("drive"))
                        .setTitle(name)
                        .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                        .setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, name));
                js("onProblem('Downloading. Open it from your notifications.')");
            } catch (Exception e) {
                js("onProblem('That file could not be downloaded')");
            }
        }

        /** Stops waiting for a model and closes the connection. */
        @JavascriptInterface
        public void cancel(String id) {
            HttpURLConnection c = live.remove(id);
            if (c != null) asking.execute(c::disconnect);
        }

        /** An empty body means GET. */
        @JavascriptInterface
        public void request(String id, String target, String body) {
            asking.execute(() -> {
                HttpURLConnection c = null;
                boolean connected = false;
                try {
                    JSONObject t = new JSONObject(target);
                    URL url = new URL(t.getString("url"));
                    String key = t.optString("key");
                    if (key.isEmpty()) key = readKey(t.getString("id"));
                    if (!key.isEmpty() && !"https".equals(url.getProtocol()) && !isPrivate(url.getHost())) {
                        reply(id, 0, "That address isn't encrypted, so your API key wasn't sent. Use https.");
                        return;
                    }
                    c = (HttpURLConnection) url.openConnection();
                    live.put(id, c);
                    c.setInstanceFollowRedirects(false);
                    c.setConnectTimeout(15000);
                    c.setReadTimeout(t.optInt("wait", 300) * 1000); // home servers can be slow to load a model
                    if (t.getString("api").equals("anthropic")) {
                        c.setRequestProperty("anthropic-version", "2023-06-01");
                        if (!key.isEmpty()) c.setRequestProperty("x-api-key", key);
                    } else if (!key.isEmpty()) {
                        c.setRequestProperty("Authorization", "Bearer " + key);
                    }
                    if (!body.isEmpty()) {
                        c.setDoOutput(true);
                        c.setRequestProperty("Content-Type", "application/json");
                    }
                    c.connect();
                    connected = true;
                    if (!body.isEmpty()) {
                        try (OutputStream o = c.getOutputStream()) {
                            o.write(body.getBytes(StandardCharsets.UTF_8));
                        }
                    }
                    int status = c.getResponseCode();
                    reply(id, status, readAll(status < 400 ? c.getInputStream() : c.getErrorStream()));
                } catch (SocketTimeoutException e) {
                    reply(id, connected ? 408 : 0, "Couldn't reach that model. Check the address and that the server is on.");
                } catch (IOException e) {
                    reply(id, 0, "Couldn't reach that model. Check the address and that the server is on.");
                } catch (Exception e) {
                    reply(id, 0, "That model's settings or saved key couldn't be read. Open it under Models and save it again.");
                } finally {
                    if (c != null) {
                        live.remove(id, c);
                        c.disconnect();
                    }
                }
            });
        }

        /** Reads a public news feed or calendar. No key or account is ever sent with it. */
        @JavascriptInterface
        public void feed(String id, String address) {
            pool.execute(() -> {
                try {
                    URL url = new URL(address);
                    boolean home = isPrivate(url.getHost());
                    for (int hop = 0; hop < 6; hop++) {
                        if (!url.getProtocol().matches("https?")) throw new IOException("not a web address");
                        if (!home && isPrivate(url.getHost())) throw new IOException("a website pointed into the home network");
                        HttpURLConnection c = (HttpURLConnection) url.openConnection();
                        try {
                            c.setInstanceFollowRedirects(false);
                            c.setConnectTimeout(15000);
                            c.setReadTimeout(20000);
                            c.setRequestProperty("User-Agent", "Mozilla/5.0 (Android) Switchboard");
                            int status = c.getResponseCode();
                            String next = c.getHeaderField("Location");
                            if (status >= 300 && status < 400 && next != null) {
                                url = new URL(url, next);
                                continue;
                            }
                            if (status != 200) {
                                feedReply(id, false, "that site answered with error " + status + ".");
                                return;
                            }
                            feedReply(id, true, readUpTo(c.getInputStream(), 4_000_000));
                            return;
                        } finally {
                            c.disconnect();
                        }
                    }
                    feedReply(id, false, "that link goes in circles.");
                } catch (Exception e) {
                    feedReply(id, false, "that site couldn't be reached.");
                }
            });
        }

        @JavascriptInterface
        public void openLink(String address) {
            Uri u = Uri.parse(address);
            if (!"https".equals(u.getScheme()) && !"http".equals(u.getScheme())) return;
            try {
                start(new Intent(Intent.ACTION_VIEW, u));
            } catch (Exception e) {
                js("onProblem('This phone has no web browser')");
            }
        }

        /** Runs one action the user has just approved. Each opens the phone's own app, which has the last word. */
        @JavascriptInterface
        public String act(String json) {
            try {
                JSONObject a = new JSONObject(json);
                switch (a.getString("type")) {
                    case "sms": {
                        String to = a.optString("to").replaceAll("[^0-9+]", "");
                        start(new Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:" + Uri.encode(to)))
                                .putExtra("sms_body", a.optString("body")));
                        break;
                    }
                    case "dial":
                        start(new Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", a.getString("number"), null)));
                        break;
                    case "alarm":
                        start(new Intent(AlarmClock.ACTION_SET_ALARM)
                                .putExtra(AlarmClock.EXTRA_HOUR, a.getInt("hour"))
                                .putExtra(AlarmClock.EXTRA_MINUTES, a.optInt("minute"))
                                .putExtra(AlarmClock.EXTRA_MESSAGE, a.optString("label")));
                        break;
                    case "timer":
                        start(new Intent(AlarmClock.ACTION_SET_TIMER)
                                .putExtra(AlarmClock.EXTRA_LENGTH, a.getInt("seconds")));
                        break;
                    case "event": {
                        String when = a.getString("start");
                        boolean allDay = when.length() == 10;
                        long at = allDay ? LocalDate.parse(when).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
                                : LocalDateTime.parse(when).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
                        start(new Intent(Intent.ACTION_INSERT).setData(CalendarContract.Events.CONTENT_URI)
                                .putExtra(CalendarContract.Events.TITLE, a.getString("title"))
                                .putExtra(CalendarContract.Events.EVENT_LOCATION, a.optString("where"))
                                .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, at)
                                .putExtra(CalendarContract.EXTRA_EVENT_ALL_DAY, allDay));
                        break;
                    }
                    case "maps":
                        start(new Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=" + Uri.encode(a.getString("query")))));
                        break;
                    case "search":
                        start(new Intent(Intent.ACTION_VIEW,
                                Uri.parse("https://duckduckgo.com/?q=" + Uri.encode(a.getString("query")))));
                        break;
                    case "open_app": {
                        PackageManager pm = getPackageManager();
                        for (ResolveInfo r : launchable()) {
                            if (r.loadLabel(pm).toString().equalsIgnoreCase(a.getString("name").trim())) {
                                launch(r.activityInfo.packageName);
                                return "ok";
                            }
                        }
                        return "No app with that name is installed";
                    }
                    default:
                        return "This app doesn't know that action";
                }
                return "ok";
            } catch (Exception e) {
                return "No app on this phone could do that";
            }
        }
    }
}
