package dev.pocket.agent;

import android.content.Context;
import android.content.SharedPreferences;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Bilingual English + Urdu speech-to-text using Deepgram Nova-3 (/v1/listen).
 * API key is stored strictly in device-private SharedPreferences ("dost-voice"), never hardcoded.
 */
final class DeepgramVoice {
    private static final String TAG = "DeepgramVoice";
    private static final String PREFS = "dost-voice";
    private static final int SAMPLE_RATE = 16000;
    private static final int MAX_RECORD_MS = 12000;
    private static final int SILENCE_STOP_MS = 1700;
    private static final int SPEECH_RMS_THRESHOLD = 450;

    private static final ExecutorService EXEC = Executors.newSingleThreadExecutor();
    private static final Handler UI = new Handler(Looper.getMainLooper());
    private static final AtomicBoolean RECORDING = new AtomicBoolean(false);

    interface Callback {
        void onState(String status);
        void onTranscript(String text);
        void onError(String message);
    }

    static String loadKey(Context ctx) {
        SharedPreferences p = ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        return p.getString("apiKey", "").trim();
    }

    static boolean hasKey(Context ctx) {
        return !loadKey(ctx).isEmpty();
    }

    static boolean isRecording() {
        return RECORDING.get();
    }

    static void stop() {
        RECORDING.set(false);
    }

    static void toggle(Context ctx, Callback cb) {
        if (RECORDING.get()) {
            RECORDING.set(false);
            return;
        }
        final Context app = ctx.getApplicationContext();
        final String apiKey = loadKey(app);
        if (apiKey.isEmpty()) {
            UI.post(() -> cb.onError("Deepgram API key not configured."));
            return;
        }
        RECORDING.set(true);
        UI.post(() -> cb.onState("Listening (EN/UR)… tap mic to finish"));

        EXEC.execute(() -> {
            AudioRecord recorder = null;
            try {
                int minBuf = AudioRecord.getMinBufferSize(
                    SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT
                );
                int bufSize = Math.max(minBuf * 2, 4096);
                recorder = new AudioRecord(
                    MediaRecorder.AudioSource.VOICE_RECOGNITION,
                    SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    bufSize
                );
                if (recorder.getState() != AudioRecord.STATE_INITIALIZED) {
                    recorder.release();
                    recorder = new AudioRecord(
                        MediaRecorder.AudioSource.MIC,
                        SAMPLE_RATE,
                        AudioFormat.CHANNEL_IN_MONO,
                        AudioFormat.ENCODING_PCM_16BIT,
                        bufSize
                    );
                }
                if (recorder.getState() != AudioRecord.STATE_INITIALIZED) {
                    throw new IllegalStateException("Microphone unavailable");
                }

                ByteArrayOutputStream pcm = new ByteArrayOutputStream();
                byte[] chunk = new byte[2048];
                recorder.startRecording();

                long startedAt = System.currentTimeMillis();
                long lastSpeechAt = 0L;
                boolean heardSpeech = false;
                double peakRms = 0;

                while (RECORDING.get()) {
                    int n = recorder.read(chunk, 0, chunk.length);
                    if (n > 0) {
                        pcm.write(chunk, 0, n);
                        double rms = computeRms(chunk, n);
                        if (rms > peakRms) peakRms = rms;
                        long now = System.currentTimeMillis();
                        if (rms >= SPEECH_RMS_THRESHOLD) {
                            heardSpeech = true;
                            lastSpeechAt = now;
                        }
                        if (now - startedAt >= MAX_RECORD_MS) break;
                        if (heardSpeech && now - lastSpeechAt >= SILENCE_STOP_MS && now - startedAt >= 1500) break;
                    } else {
                        break;
                    }
                }

                RECORDING.set(false);
                try { recorder.stop(); } catch (Exception ignored) {}
                recorder.release();
                recorder = null;

                byte[] rawPcm = pcm.toByteArray();
                Log.i(TAG, "Recorded " + rawPcm.length + " bytes, peakRms=" + Math.round(peakRms));
                if (rawPcm.length < 1600 || peakRms < 25) {
                    UI.post(() -> cb.onError("Mic input is silent (check emulator ... -> Microphone -> Virtual microphone)."));
                    return;
                }

                UI.post(() -> cb.onState("Transcribing (Deepgram)…"));
                byte[] wav = wrapWav(rawPcm, SAMPLE_RATE, 1, 16);
                String transcript = transcribe(apiKey, wav);
                if (transcript.isEmpty()) {
                    UI.post(() -> cb.onError("Couldn't hear clearly. Try again."));
                } else {
                    UI.post(() -> cb.onTranscript(transcript));
                }
            } catch (Throwable t) {
                RECORDING.set(false);
                Log.w(TAG, "Deepgram voice error", t);
                final String msg = t.getMessage() != null ? t.getMessage() : "Voice capture failed";
                UI.post(() -> cb.onError(msg));
            } finally {
                RECORDING.set(false);
                if (recorder != null) {
                    try { recorder.stop(); } catch (Exception ignored) {}
                    try { recorder.release(); } catch (Exception ignored) {}
                }
            }
        });
    }

    private static double computeRms(byte[] pcm16le, int len) {
        long sumSq = 0;
        int samples = len / 2;
        if (samples == 0) return 0;
        for (int i = 0; i + 1 < len; i += 2) {
            short s = (short) ((pcm16le[i] & 0xff) | (pcm16le[i + 1] << 8));
            sumSq += (long) s * s;
        }
        return Math.sqrt((double) sumSq / samples);
    }

    private static byte[] wrapWav(byte[] pcm, int sampleRate, int channels, int bitsPerSample) {
        int byteRate = sampleRate * channels * bitsPerSample / 8;
        int blockAlign = channels * bitsPerSample / 8;
        int dataLen = pcm.length;
        int totalLen = 36 + dataLen;
        byte[] out = new byte[44 + dataLen];
        out[0] = 'R'; out[1] = 'I'; out[2] = 'F'; out[3] = 'F';
        putIntLE(out, 4, totalLen);
        out[8] = 'W'; out[9] = 'A'; out[10] = 'V'; out[11] = 'E';
        out[12] = 'f'; out[13] = 'm'; out[14] = 't'; out[15] = ' ';
        putIntLE(out, 16, 16);
        putShortLE(out, 20, 1);
        putShortLE(out, 22, channels);
        putIntLE(out, 24, sampleRate);
        putIntLE(out, 28, byteRate);
        putShortLE(out, 32, blockAlign);
        putShortLE(out, 34, bitsPerSample);
        out[36] = 'd'; out[37] = 'a'; out[38] = 't'; out[39] = 'a';
        putIntLE(out, 40, dataLen);
        System.arraycopy(pcm, 0, out, 44, dataLen);
        return out;
    }

    private static void putIntLE(byte[] b, int off, int v) {
        b[off] = (byte) (v & 0xff);
        b[off + 1] = (byte) ((v >> 8) & 0xff);
        b[off + 2] = (byte) ((v >> 16) & 0xff);
        b[off + 3] = (byte) ((v >> 24) & 0xff);
    }

    private static void putShortLE(byte[] b, int off, int v) {
        b[off] = (byte) (v & 0xff);
        b[off + 1] = (byte) ((v >> 8) & 0xff);
    }

    private static String transcribe(String apiKey, byte[] wav) throws Exception {
        URL url = new URL("https://api.deepgram.com/v1/listen?model=nova-3&detect_language=true&smart_format=true");
        HttpURLConnection conn = (HttpURLConnection) url.openConnection();
        conn.setRequestMethod("POST");
        conn.setConnectTimeout(15000);
        conn.setReadTimeout(20000);
        conn.setDoOutput(true);
        conn.setRequestProperty("Authorization", "Token " + apiKey);
        conn.setRequestProperty("Content-Type", "audio/wav");
        try (OutputStream os = conn.getOutputStream()) {
            os.write(wav);
        }
        int code = conn.getResponseCode();
        InputStream stream = code >= 200 && code < 300 ? conn.getInputStream() : conn.getErrorStream();
        String body = stream == null ? "" : new String(Io.bytes(stream), StandardCharsets.UTF_8);
        conn.disconnect();
        if (code < 200 || code >= 300) {
            throw new IllegalStateException("Deepgram HTTP " + code + ": " + body);
        }
        JSONObject root = new JSONObject(body);
        JSONObject results = root.optJSONObject("results");
        if (results == null) return "";
        JSONArray channels = results.optJSONArray("channels");
        if (channels == null || channels.length() == 0) return "";
        JSONArray alts = channels.getJSONObject(0).optJSONArray("alternatives");
        if (alts == null || alts.length() == 0) return "";
        return alts.getJSONObject(0).optString("transcript", "").trim();
    }
}
