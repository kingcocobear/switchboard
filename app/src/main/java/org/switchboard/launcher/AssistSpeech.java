package org.switchboard.launcher;

import android.content.Intent;
import android.os.RemoteException;
import android.speech.RecognitionService;
import android.speech.SpeechRecognizer;

/** Android insists that an assistant names a speech service. Switchboard has none of its own and uses the phone's. */
public class AssistSpeech extends RecognitionService {
    @Override
    protected void onStartListening(Intent i, Callback c) {
        try {
            c.error(SpeechRecognizer.ERROR_CLIENT);
        } catch (RemoteException ignored) {
            // the caller has gone
        }
    }

    @Override
    protected void onCancel(Callback c) {
    }

    @Override
    protected void onStopListening(Callback c) {
    }
}
