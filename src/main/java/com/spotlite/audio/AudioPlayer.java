package com.spotlite.audio;

import javax.sound.sampled.*;
import java.io.BufferedInputStream;
import java.io.InputStream;
import java.net.URI;
import java.util.concurrent.atomic.AtomicBoolean;

public class AudioPlayer {
    private Clip clip;
    private final AtomicBoolean isPlaying = new AtomicBoolean(false);
    private float volumeLinear = 0.5f;

    public synchronized void playStream(String audioUrl) {
        stop();
        if (audioUrl == null || audioUrl.isBlank()) return;

        Thread thread = new Thread(() -> {
            try {
                InputStream in = new BufferedInputStream(URI.create(audioUrl).toURL().openStream());
                AudioInputStream ais = AudioSystem.getAudioInputStream(in);
                AudioFormat baseFormat = ais.getFormat();
                AudioFormat decodedFormat = new AudioFormat(
                        AudioFormat.Encoding.PCM_SIGNED,
                        baseFormat.getSampleRate(),
                        16,
                        baseFormat.getChannels(),
                        baseFormat.getChannels() * 2,
                        baseFormat.getSampleRate(),
                        false
                );
                AudioInputStream dais = AudioSystem.getAudioInputStream(decodedFormat, ais);

                Clip newClip = AudioSystem.getClip();
                newClip.open(dais);
                synchronized (AudioPlayer.this) {
                    this.clip = newClip;
                    setVolume(this.volumeLinear);
                    this.clip.start();
                    this.isPlaying.set(true);
                }
            } catch (Exception e) {
                // If direct streaming codec isn't natively supported, silent fallback
                isPlaying.set(false);
            }
        }, "SpotLite-AudioThread");
        thread.setDaemon(true);
        thread.start();
    }

    public synchronized void pause() {
        if (clip != null && clip.isRunning()) {
            clip.stop();
            isPlaying.set(false);
        }
    }

    public synchronized void resume() {
        if (clip != null && !clip.isRunning()) {
            clip.start();
            isPlaying.set(true);
        }
    }

    public synchronized void stop() {
        if (clip != null) {
            clip.stop();
            clip.close();
            clip = null;
        }
        isPlaying.set(false);
    }

    public synchronized void setVolume(float linear) {
        this.volumeLinear = Math.max(0.0f, Math.min(1.0f, linear));
        if (clip != null && clip.isControlSupported(FloatControl.Type.MASTER_GAIN)) {
            FloatControl gain = (FloatControl) clip.getControl(FloatControl.Type.MASTER_GAIN);
            if (this.volumeLinear <= 0.001f) {
                gain.setValue(gain.getMinimum());
            } else {
                float db = (float) (20.0 * Math.log10(this.volumeLinear));
                gain.setValue(Math.max(gain.getMinimum(), Math.min(gain.getMaximum(), db)));
            }
        }
    }

    public synchronized long getPositionMs() {
        if (clip != null) {
            return clip.getMicrosecondPosition() / 1000;
        }
        return 0;
    }

    public boolean isPlaying() {
        return isPlaying.get();
    }
}
