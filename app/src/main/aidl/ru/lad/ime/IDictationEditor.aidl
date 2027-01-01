package ru.lad.ime;

import android.os.ResultReceiver;

// The Binder thread only dispatches work, so cancellation never queues behind inference.
oneway interface IDictationEditor {
    void warmup(IBinder session, in ResultReceiver reply);
    void generate(IBinder session, String prompt, int maxTokens, in ResultReceiver reply);
    void interrupt(IBinder session);
    void cancel(IBinder session);
}
