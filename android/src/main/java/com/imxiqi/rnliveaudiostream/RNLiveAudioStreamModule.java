package com.imxiqi.rnliveaudiostream;

import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder.AudioSource;
import android.util.Base64;
import android.util.Log;

import com.facebook.react.bridge.Promise;
import com.facebook.react.bridge.ReactApplicationContext;
import com.facebook.react.bridge.ReactContextBaseJavaModule;
import com.facebook.react.bridge.ReactMethod;
import com.facebook.react.bridge.ReadableMap;
import com.facebook.react.modules.core.DeviceEventManagerModule;

import java.lang.Math;

public class RNLiveAudioStreamModule extends ReactContextBaseJavaModule {

    private final ReactApplicationContext reactContext;
    private DeviceEventManagerModule.RCTDeviceEventEmitter eventEmitter;

    private int sampleRateInHz;
    private int channelConfig;
    private int audioFormat;
    private int audioSource;

    private AudioRecord recorder;
    private int bufferSize;
    private volatile boolean isRecording;
    private Thread recordingThread;

    public RNLiveAudioStreamModule(ReactApplicationContext reactContext) {
        super(reactContext);
        this.reactContext = reactContext;
    }

    @Override
    public String getName() {
        return "RNLiveAudioStream";
    }

    @ReactMethod
    public void init(ReadableMap options) {
        try {
            releaseRecorder();
        } catch (Exception e) {
            reactContext.getJSModule(DeviceEventManagerModule.RCTDeviceEventEmitter.class).emit("error", e.getMessage());
            return;
        }
        sampleRateInHz = 44100;
        if (options.hasKey("sampleRate")) {
            sampleRateInHz = options.getInt("sampleRate");
        }

        channelConfig = AudioFormat.CHANNEL_IN_MONO;
        if (options.hasKey("channels")) {
            if (options.getInt("channels") == 2) {
                channelConfig = AudioFormat.CHANNEL_IN_STEREO;
            }
        }

        audioFormat = AudioFormat.ENCODING_PCM_16BIT;
        if (options.hasKey("bitsPerSample")) {
            if (options.getInt("bitsPerSample") == 8) {
                audioFormat = AudioFormat.ENCODING_PCM_8BIT;
            }
        }

        audioSource = AudioSource.VOICE_RECOGNITION;
        if (options.hasKey("audioSource")) {
            audioSource = options.getInt("audioSource");
        }

        isRecording = false;
        eventEmitter = reactContext.getJSModule(DeviceEventManagerModule.RCTDeviceEventEmitter.class);

        int minBufferSize = AudioRecord.getMinBufferSize(sampleRateInHz, channelConfig, audioFormat);
        if (minBufferSize == AudioRecord.ERROR || minBufferSize == AudioRecord.ERROR_BAD_VALUE) {
            Log.e("RNLiveAudioStream", "init: unsupported audio config on this device");
            eventEmitter.emit("error", "Unsupported audio config on this device");
            return;
        }

        bufferSize = minBufferSize;
        if (options.hasKey("bufferSize")) {
            bufferSize = Math.max(bufferSize, options.getInt("bufferSize"));
        }

        // Release any previous recorder before creating a new one
        if (recorder != null) {
            try {
                recorder.release();
            } catch (Exception e) {
                Log.w("RNLiveAudioStream", "init: release of previous recorder failed", e);
            }
            recorder = null;
        }

        int recordingBufferSize = bufferSize * 3;
        recorder = new AudioRecord(audioSource, sampleRateInHz, channelConfig, audioFormat, recordingBufferSize);

        if (recorder.getState() != AudioRecord.STATE_INITIALIZED) {
            Log.e("RNLiveAudioStream", "init: AudioRecord failed to initialize");
            recorder.release();
            recorder = null;
            eventEmitter.emit("error", "AudioRecord failed to initialize");
        }
    }

    @ReactMethod
    public void start() {
        if (recorder == null || recorder.getState() != AudioRecord.STATE_INITIALIZED) {
            Log.e("RNLiveAudioStream", "start: recorder not initialized, aborting");
            if (eventEmitter != null) {
                eventEmitter.emit("error", "AudioRecord not initialized");
            }
            return;
        }

        if (isRecording) return;

        isRecording = true;
        recorder.startRecording();

        final AudioRecord activeRecorder = recorder;
        recordingThread = new Thread(new Runnable() {
            public void run() {
                try {
                    int bytesRead;
                    String base64Data;
                    byte[] buffer = new byte[bufferSize];

                    while (isRecording && recorder == activeRecorder) {
                        bytesRead = activeRecorder.read(buffer, 0, buffer.length);
                        if (bytesRead < 0 && isRecording) throw new IllegalStateException("Microphone read failed: " + bytesRead);

                        if (bytesRead > 0 && isRecording) {
                            base64Data = Base64.encodeToString(buffer, 0, bytesRead, Base64.NO_WRAP);
                            eventEmitter.emit("data", base64Data);
                        }
                    }

                } catch (Exception e) {
                    if (isRecording) eventEmitter.emit("error", e.getMessage());
                }
            }
        });

        recordingThread.start();
    }

    @ReactMethod
    public void stop(Promise promise) {
        try {
            releaseRecorder();
            promise.resolve(null);
        } catch (Exception e) {
            promise.reject("capture_stop_failed", e);
        }
    }

    private void releaseRecorder() throws InterruptedException {
        isRecording = false;
        final AudioRecord previous = recorder;
        if (previous != null && previous.getRecordingState() == AudioRecord.RECORDSTATE_RECORDING) {
            previous.stop(); // Unblock the worker's blocking read before joining it.
        }
        if (recordingThread != null) {
            recordingThread.join(2000);
            if (recordingThread.isAlive()) throw new IllegalStateException("Microphone capture did not stop");
            recordingThread = null;
        }
        if (previous != null) {
            previous.release();
            recorder = null;
        }
    }
}
