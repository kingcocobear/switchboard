package org.switchboard.launcher;

import android.app.assist.AssistStructure;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.service.voice.VoiceInteractionSession;
import android.service.voice.VoiceInteractionSessionService;
import android.text.InputType;
import android.util.Base64;
import android.view.View;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;

/**
 * Holding the home button: Android hands over a picture of the screen and its words, if the user allows that.
 * They are kept in memory for the chat screen to show. Nothing is sent until the user asks a question.
 */
public class AssistSessions extends VoiceInteractionSessionService {
    static final String SHOW = "org.switchboard.launcher.SCREEN";
    private static final int MOST_TEXT = 6000;
    private static JSONObject latest;

    /** The screen as captured, once. */
    static synchronized JSONObject take() {
        JSONObject s = latest;
        latest = null;
        return s;
    }

    private static synchronized void keep(JSONObject s) {
        latest = s;
    }

    @Override
    public VoiceInteractionSession onNewSession(Bundle args) {
        return new Session(this);
    }

    private static class Session extends VoiceInteractionSession {
        private final Handler main = new Handler(Looper.getMainLooper());
        private final StringBuilder words = new StringBuilder();
        private Bitmap picture;
        private String from = "";
        private boolean gotWords, gotPicture, open;

        Session(Context c) {
            super(c);
        }

        @Override
        public void onPrepareShow(Bundle args, int flags) {
            super.onPrepareShow(args, flags);
            setUiEnabled(false); // the chat screen is the only window
        }

        @Override
        public void onShow(Bundle args, int flags) {
            super.onShow(args, flags);
            words.setLength(0);
            picture = null;
            from = "";
            open = true;
            gotWords = (flags & SHOW_WITH_ASSIST) == 0;
            gotPicture = (flags & SHOW_WITH_SCREENSHOT) == 0;
            main.removeCallbacksAndMessages(null);
            main.postDelayed(this::openChat, gotWords && gotPicture ? 0 : 2000); // some apps never answer
        }

        @Override
        public void onHandleAssist(AssistState s) {
            AssistStructure a = s.getAssistStructure();
            if (a != null) {
                ComponentName c = a.getActivityComponent();
                if (from.isEmpty() && c != null) from = c.getPackageName();
                for (int i = 0; i < a.getWindowNodeCount(); i++) read(a.getWindowNodeAt(i).getRootViewNode(), 0);
            }
            if (s.getIndex() >= s.getCount() - 1) gotWords = true;
            if (gotWords && gotPicture) openChat();
        }

        @Override
        public void onHandleScreenshot(Bitmap b) {
            picture = b;
            gotPicture = true;
            if (gotWords) openChat();
        }

        private void read(AssistStructure.ViewNode n, int depth) {
            if (n == null || depth > 200 || words.length() > MOST_TEXT
                    || n.getVisibility() != View.VISIBLE || n.isAssistBlocked()) return;
            int type = n.getInputType(), kind = type & InputType.TYPE_MASK_CLASS, how = type & InputType.TYPE_MASK_VARIATION;
            boolean secret = kind == InputType.TYPE_CLASS_TEXT && (how == InputType.TYPE_TEXT_VARIATION_PASSWORD
                    || how == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD
                    || how == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD)
                    || kind == InputType.TYPE_CLASS_NUMBER && how == InputType.TYPE_NUMBER_VARIATION_PASSWORD;
            CharSequence t = n.getText() != null && n.getText().length() > 0 ? n.getText() : n.getContentDescription();
            if (!secret && t != null) {
                String line = t.toString().trim();
                if (!line.isEmpty()) words.append(line).append('\n');
            }
            for (int i = 0; i < n.getChildCount(); i++) read(n.getChildAt(i), depth + 1);
        }

        private void openChat() {
            if (!open) return;
            open = false;
            main.removeCallbacksAndMessages(null);
            Context c = getContext();
            String app = from, text = words.substring(0, Math.min(words.length(), MOST_TEXT));
            Bitmap b = app.equals(c.getPackageName()) ? null : picture;
            picture = null;
            new Thread(() -> {
                JSONObject s = null;
                if (!app.equals(c.getPackageName()) && (b != null || !text.isEmpty())) {
                    try {
                        s = new JSONObject().put("text", text).put("pkg", app).put("app", label(c, app))
                                .put("img", b == null ? "" : jpeg(b));
                    } catch (JSONException | RuntimeException e) {
                        s = null;
                    }
                }
                keep(s);
                main.post(() -> {
                    startAssistantActivity(new Intent(c, MainActivity.class).setAction(SHOW));
                    hide();
                });
            }).start();
        }

        private static String label(Context c, String pkg) {
            try {
                PackageManager pm = c.getPackageManager();
                return pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString();
            } catch (PackageManager.NameNotFoundException e) {
                return "";
            }
        }

        private static String jpeg(Bitmap b) {
            float f = Math.min(1f, 1400f / Math.max(b.getWidth(), b.getHeight()));
            Bitmap soft = b.getConfig() == Bitmap.Config.HARDWARE ? b.copy(Bitmap.Config.ARGB_8888, false) : b;
            Bitmap small = Bitmap.createScaledBitmap(soft, Math.round(b.getWidth() * f), Math.round(b.getHeight() * f), true);
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            small.compress(Bitmap.CompressFormat.JPEG, 72, o);
            return Base64.encodeToString(o.toByteArray(), Base64.NO_WRAP);
        }
    }
}
