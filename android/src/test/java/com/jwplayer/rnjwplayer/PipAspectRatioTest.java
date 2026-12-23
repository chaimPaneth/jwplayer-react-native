package com.jwplayer.rnjwplayer;

/**
 * Plain-JVM coverage for PipAspectRatio, the guard against the SDK's "Aspect ratio is too
 * extreme" PiP crash. Android accepts 1:2.39 .. 2.39:1. The JW SDK's setPipAspectRatio accepts
 * only 0.42 .. 2.30 and replaces any other ratio with the player view's size, so every result
 * must be inside the SDK's range, not only inside Android's.
 * Run with:
 *   javac -d <out> PipAspectRatio.java PipAspectRatioTest.java
 *   java -cp <out> com.jwplayer.rnjwplayer.PipAspectRatioTest
 */
public final class PipAspectRatioTest {
    // JW SDK 4.26.0 setPipAspectRatio: Rational(42, 100) .. Rational(23, 10), inside Android's range.
    private static final double SDK_MIN = 0.42;
    private static final double SDK_MAX = 2.30;
    private static int failures;

    private static boolean insideSdkRange(double value) {
        return value > SDK_MIN && value < SDK_MAX;
    }

    private static void check(String name, int w, int h, int expectW, int expectH) {
        int[] r = PipAspectRatio.forVideo(w, h);
        double value = (double) r[0] / r[1];
        boolean inRange = insideSdkRange(value);
        boolean matches = r[0] == expectW && r[1] == expectH;
        if (!inRange || !matches) {
            failures++;
            System.out.println("FAIL " + name + ": " + w + "x" + h + " -> " + r[0] + ":" + r[1]
                    + " (expected " + expectW + ":" + expectH + ", inSdkRange=" + inRange + ")");
        } else {
            System.out.println("ok   " + name + ": " + w + "x" + h + " -> " + r[0] + ":" + r[1]);
        }
    }

    private static void checkLimits() {
        double wide = (double) PipAspectRatio.LIMIT_LONG / PipAspectRatio.LIMIT_SHORT;
        double tall = (double) PipAspectRatio.LIMIT_SHORT / PipAspectRatio.LIMIT_LONG;
        if (!insideSdkRange(wide) || !insideSdkRange(tall)) {
            failures++;
            System.out.println("FAIL limits " + wide + " and " + tall
                    + " must be inside the SDK range " + SDK_MIN + " .. " + SDK_MAX);
        } else {
            System.out.println("ok   limits " + PipAspectRatio.LIMIT_LONG + ":"
                    + PipAspectRatio.LIMIT_SHORT + " and " + PipAspectRatio.LIMIT_SHORT + ":"
                    + PipAspectRatio.LIMIT_LONG + " are inside the SDK range");
        }
    }

    public static void main(String[] args) {
        checkLimits();
        check("unknown size (0x0, view not laid out)", 0, 0, 16, 9);
        check("audio item reports width only", 1080, 0, 16, 9);
        check("negative size", -1, 720, 16, 9);
        check("16:9 video kept", 1920, 1080, 1920, 1080);
        check("4:3 video kept", 640, 480, 640, 480);
        check("portrait 9:16 video kept", 1080, 1920, 1080, 1920);
        check("2.2:1 video kept", 2200, 1000, 2200, 1000);
        check("2.35:1 video clamped (the SDK rejects 2.35)", 2350, 1000, 229, 100);
        check("2.39:1 video clamped", 2390, 1000, 229, 100);
        check("1:2.35 portrait video clamped", 1000, 2350, 100, 229);
        check("ultra-wide 32:9 clamped", 3840, 1080, 229, 100);
        check("mini-player bar 1080x150 clamped", 1080, 150, 229, 100);
        check("tall strip 100x1000 clamped", 100, 1000, 100, 229);
        check("exactly 2.29:1 kept", 229, 100, 229, 100);
        check("huge sizes do not overflow", Integer.MAX_VALUE, 1, 229, 100);
        if (failures > 0) {
            System.out.println(failures + " failure(s)");
            System.exit(1);
        }
        System.out.println("all passed");
    }
}
