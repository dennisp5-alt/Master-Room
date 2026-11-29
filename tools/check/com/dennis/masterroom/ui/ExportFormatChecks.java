package com.dennis.masterroom.ui;

import java.util.Arrays;
import java.util.List;

/** Pure-Java delivery selection contract, run in CI without an Android device. */
public final class ExportFormatChecks {
    private static int checks;

    public static void main(String[] args) {
        verify(ExportFormat.restore(null, false) == ExportFormat.FLAC, "FLAC is new default");
        verify(ExportFormat.restore(null, true) == ExportFormat.BOTH, "legacy Also FLAC migrates to BOTH");
        verify(ExportFormat.restore("FLAC", true) == ExportFormat.FLAC, "explicit selection overrides legacy flag");
        verify(ExportFormat.restore("WAV", true) == ExportFormat.WAV, "WAV selection persists");
        verify(ExportFormat.restore("BOTH", false) == ExportFormat.BOTH, "BOTH selection persists");
        verify(ExportFormat.restore("corrupt", false) == ExportFormat.FLAC, "corrupt preference falls back safely");

        final String stem="Test Song_Clean";
        for (ExportFormat format : ExportFormat.values()) {
            List<String> names = format.files(stem);
            verify(names.size()==(format.wav?1:0)+(format.flac?1:0)+1, format + " count");
            verify(names.contains(stem+"_session.txt"), format+" always includes session report");
            verify(names.contains(stem+"_24bit.wav")==format.wav, format+" WAV inclusion");
            verify(names.contains(stem+"_24bit.flac")==format.flac, format+" FLAC inclusion");
            verify(names.stream().noneMatch(n->n.endsWith(".mp3")||n.contains("16bit")), format+" no automatic MP3/16-bit");
            verify(!format.explanation().isEmpty(), format+" help text");
        }
        verify(ExportFormat.FLAC.files(stem).equals(Arrays.asList(stem+"_24bit.flac",stem+"_session.txt")), "FLAC-only exact package");
        verify(ExportFormat.WAV.files(stem).equals(Arrays.asList(stem+"_24bit.wav",stem+"_session.txt")), "WAV-only exact package");
        verify(ExportFormat.BOTH.files(stem).equals(Arrays.asList(stem+"_24bit.wav",stem+"_24bit.flac",stem+"_session.txt")), "BOTH exact package");
        System.out.println("EXPORT_FORMAT_CHECKS_PASS " + checks);
    }

    private static void verify(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
        checks++;
    }
}
