package com.dennis.masterroom.ui;

import android.content.Context;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.media.AudioMixerAttributes;
import android.os.Build;

import java.util.List;
import java.util.Locale;

/**
 * Reports what Android says a connected USB DAC can do. Bit-perfect output depends on the phone,
 * the Android version, the audio route and the DAC, so it is only described, never assumed:
 * Master Room's player always uses Android's normal mixed output, and nothing in the app shows a
 * bit-perfect indicator. Using the bit-perfect mode is left for a later, separately tested build.
 */
final class Usb {
    private Usb() {}

    /** One line about a connected USB output, or null when there is none. */
    static String describe(Context c) {
        AudioManager am = (AudioManager) c.getSystemService(Context.AUDIO_SERVICE);
        if (am == null) return null;
        AudioDeviceInfo usb = null;
        try {
            for (AudioDeviceInfo d : am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)) {
                int t = d.getType();
                if (t == AudioDeviceInfo.TYPE_USB_DEVICE || t == AudioDeviceInfo.TYPE_USB_HEADSET || t == AudioDeviceInfo.TYPE_USB_ACCESSORY) { usb = d; break; }
            }
        } catch (RuntimeException e) {
            return null;
        }
        if (usb == null) return null;
        String name = "USB audio" + (usb.getProductName() == null || usb.getProductName().length() == 0 ? "" : " (" + usb.getProductName() + ")");
        String playback = " Master Room plays through Android's normal mixed output, so playback here is not bit-perfect.";
        if (Build.VERSION.SDK_INT < 34) return name + ": bit-perfect output needs Android 14 or later." + playback;
        try {
            List<AudioMixerAttributes> modes = am.getSupportedMixerAttributes(usb);
            StringBuilder formats = new StringBuilder();
            for (AudioMixerAttributes m : modes) {
                if (m.getMixerBehavior() != AudioMixerAttributes.MIXER_BEHAVIOR_BIT_PERFECT) continue;
                android.media.AudioFormat f = m.getFormat();
                String one = String.format(Locale.US, "%s %.1f kHz", encoding(f.getEncoding()), f.getSampleRate() / 1000.0);
                if (formats.indexOf(one) < 0) formats.append(formats.length() == 0 ? "" : ", ").append(one);
            }
            if (formats.length() == 0) return name + ": Android reports no bit-perfect mode for it." + playback;
            return name + ": Android reports bit-perfect output is possible (" + formats + ")." + playback;
        } catch (RuntimeException e) {
            return name + ": Android did not say what it supports." + playback;
        }
    }

    private static String encoding(int e) {
        switch (e) {
            case android.media.AudioFormat.ENCODING_PCM_16BIT: return "16-bit";
            case android.media.AudioFormat.ENCODING_PCM_24BIT_PACKED: return "24-bit";
            case android.media.AudioFormat.ENCODING_PCM_32BIT: return "32-bit";
            case android.media.AudioFormat.ENCODING_PCM_FLOAT: return "float";
            default: return "format " + e;
        }
    }
}
