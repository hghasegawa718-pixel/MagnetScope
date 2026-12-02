package org.magnetscope.app;

import android.graphics.Color;

/** Dynamic Light / Dark pure-Java UI color palette for MagnetScope. */
final class AppTheme {
    final boolean dark;
    final int bg;
    final int surface;
    final int ink;
    final int muted;
    final int teal;
    final int tealSoft;
    final int border;
    final int warn;
    final int warnSoft;
    final int okGreen;
    final int okGreenSoft;
    final int rippleTint;
    final int tagBg;
    final int tagInk;
    final int selectedBg;

    private AppTheme(boolean dark, int bg, int surface, int ink, int muted, int teal, int tealSoft,
                     int border, int warn, int warnSoft, int okGreen, int okGreenSoft,
                     int rippleTint, int tagBg, int tagInk, int selectedBg) {
        this.dark = dark;
        this.bg = bg;
        this.surface = surface;
        this.ink = ink;
        this.muted = muted;
        this.teal = teal;
        this.tealSoft = tealSoft;
        this.border = border;
        this.warn = warn;
        this.warnSoft = warnSoft;
        this.okGreen = okGreen;
        this.okGreenSoft = okGreenSoft;
        this.rippleTint = rippleTint;
        this.tagBg = tagBg;
        this.tagInk = tagInk;
        this.selectedBg = selectedBg;
    }

    static AppTheme of(boolean dark) {
        if (dark) {
            return new AppTheme(
                true,
                Color.rgb(16, 22, 26),    // bg
                Color.rgb(25, 34, 40),    // surface
                Color.rgb(232, 240, 244), // ink
                Color.rgb(154, 172, 182), // muted
                Color.rgb(38, 166, 154),  // teal
                Color.rgb(20, 56, 54),    // tealSoft
                Color.rgb(44, 58, 66),    // border
                Color.rgb(239, 148, 88),  // warn
                Color.rgb(62, 40, 26),    // warnSoft
                Color.rgb(86, 204, 138),  // okGreen
                Color.rgb(22, 56, 38),    // okGreenSoft
                Color.argb(56, 38, 166, 154),
                Color.rgb(34, 48, 62),    // tagBg
                Color.rgb(144, 202, 249), // tagInk
                Color.rgb(22, 50, 52)     // selectedBg
            );
        }
        return new AppTheme(
            false,
            Color.rgb(242, 246, 248), // bg
            Color.WHITE,              // surface
            Color.rgb(23, 42, 52),    // ink
            Color.rgb(91, 111, 122),  // muted
            Color.rgb(0, 110, 106),   // teal
            Color.rgb(227, 242, 241), // tealSoft
            Color.rgb(218, 228, 234), // border
            Color.rgb(176, 84, 30),   // warn
            Color.rgb(253, 240, 232), // warnSoft
            Color.rgb(27, 122, 75),   // okGreen
            Color.rgb(226, 244, 234), // okGreenSoft
            Color.argb(38, 0, 110, 106),
            Color.rgb(232, 240, 254), // tagBg
            Color.rgb(26, 86, 168),   // tagInk
            Color.rgb(227, 245, 242)  // selectedBg
        );
    }
}
