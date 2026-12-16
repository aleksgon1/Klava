package ru.lad.ime;

// Only the non-exported bound service implements this interface.
interface IVoiceDecoder {
    void open(String model, boolean raw);
    String feed(in float[] pcm);
    String finish(String lang);
    void reset();
    oneway void cancel();
    void release();
}
