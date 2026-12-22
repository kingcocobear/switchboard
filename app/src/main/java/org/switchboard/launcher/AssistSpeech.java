package org.switchboard.launcher;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ResolveInfo;
import android.os.Bundle;
import android.os.RemoteException;
import android.speech.RecognitionListener;
import android.speech.RecognitionService;
import android.speech.SpeechRecognizer;

/**
 * Android insists that an assistant names a speech service, and Android 10 and 11 then use it for voice typing in
 * every app. Switchboard has none of its own, so this passes each request on to the phone's real one.
 */
public class AssistSpeech extends RecognitionService {
    private SpeechRecognizer real;

    /** The first speech service on the phone that isn't this one, or null. */
    static ComponentName other(Context c) {
        for (ResolveInfo r : c.getPackageManager().queryIntentServices(new Intent(SERVICE_INTERFACE), 0)) {
            if (!r.serviceInfo.packageName.equals(c.getPackageName())) {
                return new ComponentName(r.serviceInfo.packageName, r.serviceInfo.name);
            }
        }
        return null;
    }

    private interface Send {
        void to(Callback c) throws RemoteException;
    }

    private static void tell(Callback c, Send what) {
        try {
            what.to(c);
        } catch (RemoteException | RuntimeException ignored) {
            // the app that asked has gone
        }
    }

    private void done() {
        if (real != null) real.destroy();
        real = null;
    }

    @Override
    protected void onStartListening(Intent i, Callback c) {
        ComponentName to = other(this);
        if (to == null) {
            tell(c, x -> x.error(SpeechRecognizer.ERROR_CLIENT));
            return;
        }
        done();
        real = SpeechRecognizer.createSpeechRecognizer(this, to);
        real.setRecognitionListener(new RecognitionListener() {
            @Override
            public void onReadyForSpeech(Bundle b) {
                tell(c, x -> x.readyForSpeech(b));
            }

            @Override
            public void onBeginningOfSpeech() {
                tell(c, Callback::beginningOfSpeech);
            }

            @Override
            public void onRmsChanged(float db) {
                tell(c, x -> x.rmsChanged(db));
            }

            @Override
            public void onBufferReceived(byte[] b) {
                tell(c, x -> x.bufferReceived(b));
            }

            @Override
            public void onEndOfSpeech() {
                tell(c, Callback::endOfSpeech);
            }

            @Override
            public void onError(int code) {
                tell(c, x -> x.error(code));
                done();
            }

            @Override
            public void onResults(Bundle b) {
                tell(c, x -> x.results(b));
                done();
            }

            @Override
            public void onPartialResults(Bundle b) {
                tell(c, x -> x.partialResults(b));
            }

            @Override
            public void onEvent(int type, Bundle b) {
            }
        });
        real.startListening(i);
    }

    @Override
    protected void onCancel(Callback c) {
        if (real != null) real.cancel();
        done();
    }

    @Override
    protected void onStopListening(Callback c) {
        if (real != null) real.stopListening();
    }

    @Override
    public void onDestroy() {
        done();
        super.onDestroy();
    }
}
