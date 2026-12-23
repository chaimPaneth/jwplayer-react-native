package com.jwplayer.rnjwplayer;

/**
 * Picks a Picture-in-Picture aspect ratio that both the JW SDK and Android accept.
 *
 * Android throws IllegalArgumentException from enterPictureInPictureMode for any ratio outside
 * 1:2.39 .. 2.39:1. When the JW SDK has no ratio of its own it uses the JWPlayerView's
 * width/height, unchecked, and it does so from its CLOSE_SYSTEM_DIALOGS receiver (Home,
 * Recents), where nothing of ours can catch the exception. A player laid out as a thin bar, or
 * not laid out at all (0x0), crashes the app. Its own setPipAspectRatio is no safer: it accepts
 * only 0.42 .. 2.30 (SDK 4.26.0 bytecode; the text of its warning 309104 says 0.41 .. 2.39, which
 * is wrong), and it replaces any other ratio with the view's width/height at that moment. So the
 * ratio handed to the SDK must already be inside the SDK's range, which is narrower than
 * Android's.
 *
 * No Android types, so it is covered by a plain-JVM test.
 */
final class PipAspectRatio {
    /** Used until the item's video size is known, and for audio-only items. */
    static final int DEFAULT_WIDTH = 16;
    static final int DEFAULT_HEIGHT = 9;

    // 2.29:1 and 1:2.29 (0.437): inside the SDK's 0.42 .. 2.30, so also inside Android's
    // 1:2.39 .. 2.39:1. Do not raise it: with 2.38 the SDK rejected a 2.35:1 video's ratio, kept
    // the full-screen view's 2.67:1 instead, and Home crashed again (Pixel 8 Pro, 2026-12-23).
    static final int LIMIT_LONG = 229;
    static final int LIMIT_SHORT = 100;

    private PipAspectRatio() {}

    /**
     * Returns {width, height} for the PiP window: the video's own size when known and in range,
     * the nearest limit when the video is more extreme, and 16:9 when the size is unknown.
     */
    static int[] forVideo(int width, int height) {
        if (width <= 0 || height <= 0) {
            return new int[] {DEFAULT_WIDTH, DEFAULT_HEIGHT};
        }
        if ((long) width * LIMIT_SHORT > (long) height * LIMIT_LONG) {
            return new int[] {LIMIT_LONG, LIMIT_SHORT};
        }
        if ((long) height * LIMIT_SHORT > (long) width * LIMIT_LONG) {
            return new int[] {LIMIT_SHORT, LIMIT_LONG};
        }
        return new int[] {width, height};
    }
}
