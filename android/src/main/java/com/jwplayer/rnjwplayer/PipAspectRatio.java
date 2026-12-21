package com.jwplayer.rnjwplayer;

/**
 * Picks a Picture-in-Picture aspect ratio Android will accept.
 *
 * Android throws IllegalArgumentException from enterPictureInPictureMode for any ratio outside
 * 1:2.39 .. 2.39:1. When the JW SDK has no ratio of its own it uses the JWPlayerView's
 * width/height, unchecked, and it does so from its CLOSE_SYSTEM_DIALOGS receiver (Home,
 * Recents), where nothing of ours can catch the exception. A player laid out as a thin bar, or
 * not laid out at all (0x0), crashes the app. Its own setPipAspectRatio is no safer: an
 * out-of-range ratio is "replaced with the closest viable ratio", which is again the view's
 * width/height. So the ratio handed to the SDK must already be in range.
 *
 * No Android types, so it is covered by a plain-JVM test.
 */
final class PipAspectRatio {
    /** Used until the item's video size is known, and for audio-only items. */
    static final int DEFAULT_WIDTH = 16;
    static final int DEFAULT_HEIGHT = 9;

    // 2.38:1 and 1:2.38, just inside Android's limits so float rounding at the edge cannot fail.
    static final int LIMIT_LONG = 238;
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
