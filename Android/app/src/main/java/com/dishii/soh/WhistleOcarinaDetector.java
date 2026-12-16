package com.dishii.soh;

import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;

/**
 * Captures microphone audio and detects whistle pitch in real time,
 * mapping it to Ocarina of Time's 5 ocarina notes (A, C-Down, C-Right, C-Left, C-Up).
 */
public class WhistleOcarinaDetector {
    public enum Note {
        NONE,
        A,       // Low whistle
        C_DOWN,  // Mid-low whistle
        C_RIGHT, // Mid whistle
        C_LEFT,  // Mid-high whistle
        C_UP     // High whistle
    }

    public interface NoteListener {
        void onNoteChanged(Note previousNote, Note newNote);
    }

    private static final int SAMPLE_RATE = 44100;
    private static final int BUFFER_SIZE = 2048;
    private static final double MIN_RMS = 600.0;
    private static final double YIN_THRESHOLD = 0.15;
    private static final int MIN_FREQ_HZ = 500;
    private static final int MAX_FREQ_HZ = 2500;
    private static final int REQUIRED_CONSECUTIVE_FRAMES = 2;

    private final NoteListener listener;
    private volatile boolean running = false;
    private Thread workerThread;

    public WhistleOcarinaDetector(NoteListener listener) {
        this.listener = listener;
    }

    public synchronized void start() {
        if (running) {
            return;
        }
        running = true;
        workerThread = new Thread(this::runLoop, "WhistleOcarinaThread");
        workerThread.start();
    }

    public synchronized void stop() {
        running = false;
        if (workerThread != null) {
            workerThread.interrupt();
            workerThread = null;
        }
    }

    private void runLoop() {
        int minBuf = AudioRecord.getMinBufferSize(
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT);
        int recordBufSize = Math.max(minBuf, BUFFER_SIZE * 2);

        AudioRecord recorder;
        try {
            recorder = new AudioRecord(
                    MediaRecorder.AudioSource.MIC,
                    SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    recordBufSize);
        } catch (SecurityException | IllegalArgumentException e) {
            running = false;
            return;
        }

        if (recorder.getState() != AudioRecord.STATE_INITIALIZED) {
            recorder.release();
            running = false;
            return;
        }

        short[] buffer = new short[BUFFER_SIZE];
        Note activeNote = Note.NONE;
        Note candidateNote = Note.NONE;
        int candidateCount = 0;

        try {
            recorder.startRecording();
            while (running && !Thread.currentThread().isInterrupted()) {
                int read = recorder.read(buffer, 0, BUFFER_SIZE);
                if (read <= 0) {
                    continue;
                }

                Note detected = Note.NONE;
                if (computeRms(buffer, read) >= MIN_RMS) {
                    double freq = detectPitchYin(buffer, read);
                    if (freq >= MIN_FREQ_HZ && freq <= MAX_FREQ_HZ) {
                        detected = mapFrequencyToNote(freq);
                    }
                }

                if (detected == candidateNote) {
                    candidateCount++;
                } else {
                    candidateNote = detected;
                    candidateCount = 1;
                }

                if (candidateCount >= REQUIRED_CONSECUTIVE_FRAMES && candidateNote != activeNote) {
                    Note prev = activeNote;
                    activeNote = candidateNote;
                    listener.onNoteChanged(prev, activeNote);
                }
            }
        } finally {
            if (activeNote != Note.NONE) {
                listener.onNoteChanged(activeNote, Note.NONE);
            }
            try {
                recorder.stop();
            } catch (IllegalStateException ignored) {
            }
            recorder.release();
        }
    }

    private static double computeRms(short[] buffer, int length) {
        double sum = 0.0;
        for (int i = 0; i < length; i++) {
            double s = buffer[i];
            sum += s * s;
        }
        return Math.sqrt(sum / length);
    }

    /**
     * Lightweight YIN pitch detector tuned for human whistling (500 Hz - 2500 Hz).
     */
    private static double detectPitchYin(short[] buffer, int length) {
        int minTau = SAMPLE_RATE / MAX_FREQ_HZ;
        int maxTau = Math.min(SAMPLE_RATE / MIN_FREQ_HZ, length / 2);
        if (maxTau <= minTau) {
            return -1.0;
        }

        double[] diff = new double[maxTau + 1];
        for (int tau = 1; tau <= maxTau; tau++) {
            double sum = 0.0;
            for (int i = 0; i < maxTau; i++) {
                double delta = buffer[i] - buffer[i + tau];
                sum += delta * delta;
            }
            diff[tau] = sum;
        }

        double[] cmnd = new double[maxTau + 1];
        cmnd[0] = 1.0;
        double runningSum = 0.0;
        for (int tau = 1; tau <= maxTau; tau++) {
            runningSum += diff[tau];
            cmnd[tau] = (runningSum > 0.0) ? (diff[tau] * tau / runningSum) : 1.0;
        }

        int bestTau = -1;
        for (int tau = minTau; tau <= maxTau; tau++) {
            if (cmnd[tau] < YIN_THRESHOLD) {
                while (tau + 1 <= maxTau && cmnd[tau + 1] < cmnd[tau]) {
                    tau++;
                }
                bestTau = tau;
                break;
            }
        }

        if (bestTau <= 0) {
            return -1.0;
        }
        return (double) SAMPLE_RATE / bestTau;
    }

    private static Note mapFrequencyToNote(double freq) {
        if (freq < 740.0) {
            return Note.A;
        } else if (freq < 930.0) {
            return Note.C_DOWN;
        } else if (freq < 1180.0) {
            return Note.C_RIGHT;
        } else if (freq < 1480.0) {
            return Note.C_LEFT;
        } else {
            return Note.C_UP;
        }
    }
}
