package com.jwplayer.rnjwplayer;

import android.content.Context;
import com.facebook.react.bridge.ReactApplicationContext;
import com.facebook.react.bridge.ReadableMap;
import com.facebook.react.bridge.WritableMap;
import com.facebook.react.bridge.WritableArray;
import com.facebook.react.bridge.Arguments;
import com.facebook.react.bridge.ReadableArray;
import com.facebook.react.modules.core.DeviceEventManagerModule;
import com.facebook.react.ReactApplication;
import com.facebook.react.ReactNativeHost;
import com.facebook.react.ReactInstanceManager;
import com.facebook.react.bridge.ReactContext;
import com.facebook.react.common.LifecycleState;
import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;
import java.lang.reflect.Type;
import java.util.Map;
import java.util.List;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Locale;
import java.util.Timer;
import java.util.TimerTask;
import android.os.Handler;
import android.os.Looper;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import java.net.URL;
import java.io.InputStream;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;

// JWPlayer imports for headless playback
import com.jwplayer.pub.api.JWPlayer;
import com.jwplayer.pub.api.PlayerState;
import com.jwplayer.pub.api.configuration.PlayerConfig;
import com.jwplayer.pub.api.media.playlists.PlaylistItem;
import com.jwplayer.pub.api.events.ReadyEvent;
import com.jwplayer.pub.api.events.PlayEvent;
import com.jwplayer.pub.api.events.PauseEvent;
import com.jwplayer.pub.api.events.ErrorEvent;
import com.jwplayer.pub.api.events.CompleteEvent;
import com.jwplayer.pub.api.events.listeners.VideoPlayerEvents;
import com.jwplayer.pub.api.license.LicenseUtil;
import com.jwplayer.pub.api.background.ServiceMediaApi;
import com.jwplayer.rnjwplayer.session.RNJWMediaSessionHelper;
import com.jwplayer.rnjwplayer.session.RNJWMediaService;
import com.jwplayer.rnjwplayer.session.RNJWMediaServiceController;
import com.jwplayer.rnjwplayer.session.RNJWNotificationHelper;
import com.jwplayer.rnjwplayer.utils.JWLog;

// For creating minimal player view
import android.view.ViewGroup;
import android.widget.FrameLayout;

// Audio and MediaSession imports
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkInfo;
import android.app.NotificationManager;
import android.os.Build;
import android.os.Bundle;
import android.support.v4.media.MediaBrowserCompat;
import android.support.v4.media.session.MediaSessionCompat;
import android.support.v4.media.session.PlaybackStateCompat;
import android.support.v4.media.MediaMetadataCompat;
import com.jwplayer.rnjwplayer.session.RNJWSharedMediaSession;

// Lifecycle imports for JWPlayer
import androidx.lifecycle.Lifecycle;
import androidx.lifecycle.LifecycleOwner;
import androidx.lifecycle.LifecycleRegistry;

/**
 * Native playback handler for JWPlayer to handle headless mode media playback
 * 
 * Note: Due to JWPlayer's architecture, we cannot directly create headless players.
 * Instead, this handler stores the media info for later app restoration and sends
 * events to React Native to handle the actual playback through existing UI components.
 */
public class JWPlayerNativePlaybackHandler implements VideoPlayerEvents.OnReadyListener, 
        VideoPlayerEvents.OnPlayListener, VideoPlayerEvents.OnPauseListener, 
        VideoPlayerEvents.OnErrorListener, VideoPlayerEvents.OnCompleteListener,
        AudioManager.OnAudioFocusChangeListener, LifecycleOwner {
    private static final String TAG = "JWPlayerNativePlaybackHandler";
    private static final String CLOUDINARY_BASE = "https://res.cloudinary.com/ouinternal/image/upload/c_scale,f_auto,q_auto,w_275/";
    private static final String JW_MANIFEST_BASE = "https://cdn.jwplayer.com/manifests/";
    private static final String HEADLESS_PLAYBACK_AVAILABLE_EVENT = "onActiveHeadlessPlaybackAvailable";
    private static JWPlayerNativePlaybackHandler instance;
    private final Context context;
    private final GlobalPlayingInfoManager playingInfoManager;
    private final Gson gson;
    
    // Background playback components
    private RNJWPlayer backgroundPlayerView;
    private JWPlayer backgroundPlayer;
    private ServiceMediaApi serviceMediaApi;
    private RNJWMediaSessionHelper mediaSessionHelper;
    private RNJWNotificationHelper notificationHelper;
    private RNJWMediaServiceController mediaServiceController;
    
    // Audio focus management
    private AudioManager audioManager;
    private AudioFocusRequest focusRequest;
    private boolean hasAudioFocus = false;
    private boolean playbackNowAuthorized = false;
    private boolean playbackDelayed = false;
    private final Object focusLock = new Object();
    
    // Lifecycle management for JWPlayer
    private final LifecycleRegistry lifecycleRegistry;
    private final Handler mainHandler;
    
    // Position update timer
    private Timer positionUpdateTimer;
    private boolean isPlaying = false;
    
    // Autostart and resume flags
    private int autostartAttempts = 0;
    private boolean hasStartedPlayback = false; // first successful play marker
    private boolean wasPlayingBeforeSeek = false; // used to resume after seek
    private boolean autoStartEnabled = true; // can be toggled if needed
    private boolean isPlayerReady = false; // becomes true in onReady
    private String currentPlaybackUrl = null;
    private boolean currentMediaRequiresNetwork = true;
    private boolean networkStoppedForRecovery = false;
    private boolean pendingResumeAfterNetworkRecovery = false;
    private boolean backgroundRecoveryInProgress = false;
    private int backgroundRecoveryReloadAttempts = 0;
    private long lastKnownRealPlaybackPositionMs = 0L;
    /**
     * A background player that has been retired by cleanupBackgroundPlayer while its
     * asynchronous setup() may still be in flight. Held only so the first event it emits can
     * stop it — see retireLateBackgroundPlayer(). Never used for playback.
     */
    private JWPlayer retiredBackgroundPlayer = null;
    /**
     * The resume position the current background player was created with, in ms. Used as the
     * handoff snapshot's position while getPosition() still reads 0 (pre-start / seek not yet
     * committed). Reset per createBackgroundPlayer call.
     */
    private long backgroundStartPositionMs = 0L;
    private final ExecutorService artworkExecutor = Executors.newSingleThreadExecutor();
    private static final AtomicLong MEDIA_GENERATION = new AtomicLong(0L);
    private long currentMediaGeneration = 0L;
    private boolean pausedByUser = false;
    // Set when the media session stops the headless player (see noteStoppedFromMediaSession).
    private boolean stoppedFromSession = false;
    private boolean completionPending = false;
    private long completionPendingGeneration = 0L;
    private long lastResolvedCompletionSeq = -1L;
    private static final long COMPLETION_OUTCOME_TIMEOUT_MS = 60000L;

    // [PLAYLIST-ADVANCE-FIX] RC-5 / 1d: dedupe duplicate headless media selections (the double
    // createBackgroundPlayer churn seen when the advance is dispatched twice ~1.3s apart).
    private static volatile String lastHeadlessSelectionMediaId = null;
    private static volatile long lastHeadlessSelectionAtMs = 0L;
    private static final long HEADLESS_SELECTION_DEDUPE_WINDOW_MS = 3000L;
    
    private JWPlayerNativePlaybackHandler(Context context) {
        JWLog.d(TAG, "JWPlayerNativePlaybackHandler::<init>(context=" + context + ")");
        this.context = context.getApplicationContext();
        this.playingInfoManager = GlobalPlayingInfoManager.getInstance(this.context);
        this.gson = new Gson();
        
        // Initialize main thread handler
        this.mainHandler = new Handler(Looper.getMainLooper());
        
        // Initialize lifecycle registry for JWPlayer
        this.lifecycleRegistry = new LifecycleRegistry(this);
        
        // Initialize lifecycle on main thread
        mainHandler.post(() -> {
            lifecycleRegistry.markState(Lifecycle.State.CREATED);
            lifecycleRegistry.markState(Lifecycle.State.STARTED);
        });
        
        // Initialize audio manager for background audio
        this.audioManager = (AudioManager) this.context.getSystemService(Context.AUDIO_SERVICE);
        
        // Get shared media session from MediaBrowser
    }
    
    private String stringOrNull(Object value) {
        if (value instanceof String) {
            String result = ((String) value).trim();
            return result.isEmpty() || "null".equalsIgnoreCase(result) ? null : result;
        }
        return null;
    }

    private boolean isJWManifestIdCandidate(String candidate) {
        if (candidate == null) {
            return false;
        }
        String value = candidate.trim();
        if (value.isEmpty()) {
            return false;
        }
        int length = value.length();
        if (length < 6 || length > 20) {
            return false;
        }
        boolean hasLetter = false;
        for (int i = 0; i < length; i++) {
            char ch = value.charAt(i);
            if (Character.isLetter(ch)) {
                hasLetter = true;
            }
            if (!Character.isLetterOrDigit(ch)) {
                return false;
            }
        }
        return hasLetter;
    }

    private String normalizeArtworkValue(Object candidate) {
        String raw = stringOrNull(candidate);
        if (raw == null) {
            return null;
        }
        if (raw.startsWith("http://") || raw.startsWith("https://")) {
            return raw;
        }
        if (raw.startsWith("//")) {
            return "https:" + raw;
        }
        String normalized = raw.startsWith("/") ? raw.substring(1) : raw;
        String lower = normalized.toLowerCase(Locale.US);
        boolean hasExtension = lower.endsWith(".jpg") || lower.endsWith(".jpeg") || lower.endsWith(".png") || lower.endsWith(".webp");
        if (!hasExtension) {
            normalized = normalized + ".jpeg";
        }
        return CLOUDINARY_BASE + normalized;
    }

    private boolean isLocalPlaybackUrl(String source) {
        if (source == null) return false;
        String normalized = source.trim().toLowerCase(Locale.US);
        return normalized.startsWith("file://")
                || normalized.startsWith("content://")
                || normalized.startsWith("android.resource://")
                || normalized.startsWith("asset://")
                || normalized.startsWith("data:");
    }

    /** The `file://` url when it names a non-empty file on disk, otherwise null. */
    private String existingLocalFileUrl(String url) {
        if (url == null) return null;
        String trimmed = url.trim();
        if (!trimmed.toLowerCase(Locale.US).startsWith("file://")) return null;
        try {
            java.io.File file = new java.io.File(android.net.Uri.parse(trimmed).getPath());
            return file.isFile() && file.length() > 0 ? trimmed : null;
        } catch (Exception e) {
            JWLog.w(TAG, "existingLocalFileUrl: cannot check " + JWLog.safe(trimmed) + ": " + e.getMessage());
            return null;
        }
    }

    private boolean isNetworkAvailable() {
        try {
            ConnectivityManager manager = (ConnectivityManager) context.getApplicationContext().getSystemService(Context.CONNECTIVITY_SERVICE);
            if (manager == null) return true;

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                Network activeNetwork = manager.getActiveNetwork();
                if (activeNetwork == null) return false;
                NetworkCapabilities capabilities = manager.getNetworkCapabilities(activeNetwork);
                return capabilities != null
                        && capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                        && capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED);
            }

            NetworkInfo info = manager.getActiveNetworkInfo();
            return info != null && info.isConnected();
        } catch (Exception e) {
            JWLog.w(TAG, "NETWORK_GUARD: headless network check failed: " + e.getMessage());
            return true;
        }
    }

    private long getBackgroundPositionMs() {
        try {
            if (backgroundPlayer != null) {
                return Math.max(0L, (long) (backgroundPlayer.getPosition() * 1000L));
            }
        } catch (Exception ignored) {}
        return Math.max(0L, lastKnownRealPlaybackPositionMs);
    }

    private long rememberBackgroundPosition(String reason) {
        long positionMs = getBackgroundPositionMs();
        lastKnownRealPlaybackPositionMs = positionMs;
        JWLog.d(TAG, "NETWORK_GUARD: headless remember position reason=" + reason + " positionMs=" + positionMs);
        saveCurrentSeekPosition();
        return positionMs;
    }

    private boolean shouldBlockPlayForNetwork(String reason) {
        if (!currentMediaRequiresNetwork || isNetworkAvailable()) {
            return false;
        }

        PlayerState currentState = null;
        try { currentState = backgroundPlayer != null ? backgroundPlayer.getState() : null; } catch (Exception ignored) {}
        if (currentState == PlayerState.PLAYING && !networkStoppedForRecovery) {
            JWLog.d(TAG, "NETWORK_GUARD: headless allowing already-buffered playback while offline reason=" + reason);
            return false;
        }

        JWLog.d(TAG, "NETWORK_GUARD: headless blocking play reason=" + reason
                + " source=" + JWLog.safe(currentPlaybackUrl)
                + " positionMs=" + lastKnownRealPlaybackPositionMs, true);
        return true;
    }

    private void publishBackgroundPausedForNetwork(String reason) {
        // Resolved per call, never cached in a field: media-browser may release and
        // recreate the shared session, and a stale reference publishes into a dead one.
        final MediaSessionCompat sharedMediaSession = RNJWSharedMediaSession.get(this.context);
        long positionMs = rememberBackgroundPosition(reason);
        isPlaying = false;
        networkStoppedForRecovery = true;
        pendingResumeAfterNetworkRecovery = true;
        backgroundRecoveryInProgress = false;
        backgroundRecoveryReloadAttempts = 0;

        if (sharedMediaSession != null) {
            PlaybackStateCompat.Builder builder = new PlaybackStateCompat.Builder()
                    .setState(PlaybackStateCompat.STATE_PAUSED, positionMs, 0.0f)
                    .setActions(PlaybackStateCompat.ACTION_PLAY |
                               PlaybackStateCompat.ACTION_PLAY_PAUSE |
                               PlaybackStateCompat.ACTION_PAUSE |
                               PlaybackStateCompat.ACTION_STOP |
                               PlaybackStateCompat.ACTION_SEEK_TO |
                               PlaybackStateCompat.ACTION_SKIP_TO_NEXT |
                               PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS |
                               PlaybackStateCompat.ACTION_PLAY_FROM_MEDIA_ID);
            try {
                PlaybackStateCompat existing = sharedMediaSession.getController().getPlaybackState();
                if (existing != null) {
                    for (PlaybackStateCompat.CustomAction ca : existing.getCustomActions()) {
                        builder.addCustomAction(ca);
                    }
                }
            } catch (Exception ignored) {}
            { PlaybackStateCompat outgoingState = builder.build(); logHandlerStateWrite(sharedMediaSession, outgoingState); sharedMediaSession.setPlaybackState(outgoingState); }
            sharedMediaSession.setActive(true);
        }

        JWLog.d(TAG, "NETWORK_GUARD: headless published paused state reason=" + reason
                + " pendingResume=" + pendingResumeAfterNetworkRecovery
                + " positionMs=" + positionMs, true);
    }

    private boolean isBackgroundStateNeedingReload(PlayerState state) {
        return state == null || (state != PlayerState.PLAYING && state != PlayerState.BUFFERING);
    }

    private boolean reloadBackgroundPlayerForNetworkRecovery(long resumePositionMs, String reason) {
        if (backgroundPlayer == null) {
            JWLog.w(TAG, "NETWORK_GUARD: headless cannot reload; backgroundPlayer is null reason=" + reason);
            return false;
        }

        if (backgroundRecoveryReloadAttempts >= 2) {
            JWLog.w(TAG, "NETWORK_GUARD: headless reload limit reached reason=" + reason
                    + " resumePositionMs=" + resumePositionMs);
            return false;
        }

        try {
            PlayerConfig config = backgroundPlayer.getConfig();
            if (config == null) {
                JWLog.w(TAG, "NETWORK_GUARD: headless cannot reload; config is null reason=" + reason);
                return false;
            }

            long safeResumePositionMs = Math.max(0L, resumePositionMs);
            PlayerState stateBeforeReload = null;
            try { stateBeforeReload = backgroundPlayer.getState(); } catch (Exception ignored) {}

            backgroundRecoveryReloadAttempts++;
            backgroundRecoveryInProgress = true;
            isPlayerReady = false;

            JWLog.d(TAG, "NETWORK_GUARD: headless reloading player for recovery reason=" + reason
                    + " state=" + stateBeforeReload
                    + " resumePositionMs=" + safeResumePositionMs
                    + " attempt=" + backgroundRecoveryReloadAttempts, true);

            backgroundPlayer.setup(config);

            mainHandler.postDelayed(() -> {
                if (!isNetworkAvailable() || backgroundPlayer == null) {
                    JWLog.d(TAG, "NETWORK_GUARD: headless delayed recovery skipped networkAvailable=" + isNetworkAvailable()
                            + " hasPlayer=" + (backgroundPlayer != null));
                    backgroundRecoveryInProgress = false;
                    return;
                }

                try {
                    if (safeResumePositionMs > 0) {
                        backgroundPlayer.seek(safeResumePositionMs / 1000.0);
                    }
                    backgroundPlayer.play();
                    startPositionUpdates();
                    scheduleBackgroundRecoveryVerification(safeResumePositionMs, reason + "-reload");
                } catch (Exception e) {
                    JWLog.w(TAG, "NETWORK_GUARD: headless delayed recovery play failed: " + e.getMessage());
                    backgroundRecoveryInProgress = false;
                }
            }, 700);

            return true;
        } catch (Exception e) {
            JWLog.w(TAG, "NETWORK_GUARD: headless reload failed reason=" + reason + " error=" + e.getMessage());
            return false;
        }
    }

    private void scheduleBackgroundRecoveryVerification(long resumePositionMs, String reason) {
        mainHandler.postDelayed(() -> {
            if (!backgroundRecoveryInProgress || !isNetworkAvailable() || backgroundPlayer == null) {
                return;
            }

            PlayerState state = null;
            try { state = backgroundPlayer.getState(); } catch (Exception ignored) {}
            boolean recovered = state == PlayerState.PLAYING || state == PlayerState.BUFFERING;
            JWLog.d(TAG, "NETWORK_GUARD: headless recovery verification reason=" + reason
                    + " state=" + state
                    + " recovered=" + recovered
                    + " resumePositionMs=" + resumePositionMs
                    + " reloadAttempts=" + backgroundRecoveryReloadAttempts, true);

            if (recovered) {
                if (state == PlayerState.PLAYING) {
                    isPlaying = true;
                    hasStartedPlayback = true;
                    networkStoppedForRecovery = false;
                    pendingResumeAfterNetworkRecovery = false;
                    backgroundRecoveryReloadAttempts = 0;
                }
                backgroundRecoveryInProgress = false;
                return;
            }

            if (isBackgroundStateNeedingReload(state) && reloadBackgroundPlayerForNetworkRecovery(resumePositionMs, reason + "-verify")) {
                return;
            }

            backgroundRecoveryInProgress = false;
        }, 1600);
    }

    public boolean isManagingPlayer(JWPlayer player) {
        return player != null && backgroundPlayer != null && player == backgroundPlayer;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> getRecoverablePostData(Map<String, Object> playingInfo) {
        if (playingInfo == null) {
            return null;
        }

        Object extrasObj = playingInfo.get("extras");
        if (!(extrasObj instanceof Map)) {
            return null;
        }

        Object infoObj = ((Map<String, Object>) extrasObj).get("info");
        if (!(infoObj instanceof String)) {
            return null;
        }

        Type type = new TypeToken<Map<String, Object>>(){}.getType();
        return gson.fromJson((String) infoObj, type);
    }

    public boolean recreateBackgroundPlayerForNetworkRecovery(long resumePositionMs, String reason) {
        long safeResumePositionMs = Math.max(0L, resumePositionMs);

        if (currentMediaRequiresNetwork && !isNetworkAvailable()) {
            JWLog.d(TAG, "NETWORK_GUARD: headless recreate skipped; network unavailable reason=" + reason);
            return false;
        }

        if (backgroundRecoveryReloadAttempts >= 4) {
            JWLog.w(TAG, "NETWORK_GUARD: headless recreate limit reached reason=" + reason
                    + " resumePositionMs=" + safeResumePositionMs);
            return false;
        }

        try {
            Map<String, Object> playingInfo = playingInfoManager != null ? playingInfoManager.getCurrentPlayingInfo() : null;
            Map<String, Object> postData = getRecoverablePostData(playingInfo);
            if (postData == null) {
                JWLog.w(TAG, "NETWORK_GUARD: headless recreate skipped; no recoverable post data reason=" + reason);
                return false;
            }

            double resumeSeconds = safeResumePositionMs / 1000.0;
            postData.put("startTime", resumeSeconds);
            postData.put("timepoint", resumeSeconds);

            String title = playingInfo != null ? stringOrNull(playingInfo.get("title")) : stringOrNull(postData.get("title"));
            String subtitle = playingInfo != null ? stringOrNull(playingInfo.get("subtitle")) : null;
            String icon = playingInfo != null ? stringOrNull(playingInfo.get("icon")) : resolveImageUrl(postData);

            backgroundRecoveryReloadAttempts++;
            backgroundRecoveryInProgress = true;
            networkStoppedForRecovery = true;
            pendingResumeAfterNetworkRecovery = true;
            lastKnownRealPlaybackPositionMs = safeResumePositionMs;
            isPlaying = false;

            JWLog.d(TAG, "NETWORK_GUARD: headless recreating player for recovery reason=" + reason
                    + " resumePositionMs=" + safeResumePositionMs
                    + " attempt=" + backgroundRecoveryReloadAttempts, true);

            updateMediaSessionMetadata(title, subtitle, icon, postData);
            createBackgroundPlayer(postData, true, safeResumePositionMs);

            if (backgroundPlayer == null) {
                JWLog.w(TAG, "NETWORK_GUARD: headless recreate failed; backgroundPlayer is null reason=" + reason);
                backgroundRecoveryInProgress = false;
                return false;
            }

            requestAudioFocus();

            mainHandler.postDelayed(() -> {
                if (!isNetworkAvailable() || backgroundPlayer == null) {
                    JWLog.d(TAG, "NETWORK_GUARD: headless recreate delayed play skipped networkAvailable=" + isNetworkAvailable()
                            + " hasPlayer=" + (backgroundPlayer != null));
                    backgroundRecoveryInProgress = false;
                    return;
                }

                try {
                    if (safeResumePositionMs > 0) {
                        backgroundPlayer.seek(safeResumePositionMs / 1000.0);
                    }
                    backgroundPlayer.play();
                    startPositionUpdates();
                    scheduleBackgroundRecoveryVerification(safeResumePositionMs, reason + "-recreate");
                } catch (Exception e) {
                    JWLog.w(TAG, "NETWORK_GUARD: headless recreate delayed play failed: " + e.getMessage());
                    backgroundRecoveryInProgress = false;
                }
            }, 700);

            return true;
        } catch (Exception e) {
            JWLog.w(TAG, "NETWORK_GUARD: headless recreate failed reason=" + reason + " error=" + e.getMessage());
            backgroundRecoveryInProgress = false;
            return false;
        }
    }

    @SuppressWarnings("unchecked")
    private String resolveImageUrl(Map<String, Object> postData) {
        if (postData == null) {
            return null;
        }

        String[] primaryKeys = new String[]{"seriesImage", "image", "featuredImage", "icon", "artwork", "artworkUrl"};
        for (String key : primaryKeys) {
            String candidate = normalizeArtworkValue(postData.get(key));
            if (candidate != null) {
                return candidate;
            }
        }

        Object seriesObj = postData.get("series");
        if (seriesObj instanceof Map) {
            Map<String, Object> seriesMap = (Map<String, Object>) seriesObj;
            String[] seriesKeys = new String[]{"image", "featuredImage", "seriesImage"};
            for (String key : seriesKeys) {
                String candidate = normalizeArtworkValue(seriesMap.get(key));
                if (candidate != null) {
                    return candidate;
                }
            }
        }

        Object seoObj = postData.get("seo");
        if (seoObj instanceof Map) {
            Map<String, Object> seoMap = (Map<String, Object>) seoObj;
            String candidate = normalizeArtworkValue(seoMap.get("image"));
            if (candidate != null) {
                return candidate;
            }
        }

        Object authorsObj = postData.get("authors");
        if (authorsObj instanceof List) {
            List<?> authors = (List<?>) authorsObj;
            for (Object authorObj : authors) {
                if (authorObj instanceof Map) {
                    Map<String, Object> authorMap = (Map<String, Object>) authorObj;
                    String candidate = normalizeArtworkValue(authorMap.get("image"));
                    if (candidate != null) {
                        return candidate;
                    }
                }
            }
        }

        JWLog.d(TAG, "resolveImageUrl: no artwork found in postData");
        return null;
    }

    @SuppressWarnings("unchecked")
    private String resolvePlaybackUrl(Map<String, Object> postData) {
        if (postData == null) {
            return null;
        }

        // A downloaded file wins over the network: it plays with no connection, and a
        // file source is exempt from the NETWORK_GUARD. Used only if it exists, so a
        // download whose file went missing still falls back to the stream below.
        String localFileUrl = existingLocalFileUrl(stringOrNull(postData.get("localFileUrl")));
        if (localFileUrl != null) {
            JWLog.d(TAG, "resolvePlaybackUrl: playing downloaded file=" + JWLog.safe(localFileUrl));
            return localFileUrl;
        }

        String hlsUrl = stringOrNull(postData.get("hls_url"));
        if (hlsUrl != null) {
            return hlsUrl;
        }

        String s3Url = stringOrNull(postData.get("s3Url"));
        if (s3Url != null) {
            return s3Url;
        }

        Object playerSources = postData.get("playerSources");
        if (playerSources instanceof List) {
            List<?> sources = (List<?>) playerSources;
            for (Object sourceObj : sources) {
                if (sourceObj instanceof Map) {
                    Map<String, Object> sourceMap = (Map<String, Object>) sourceObj;
                    String file = stringOrNull(sourceMap.get("file"));
                    if (file != null) {
                        return file;
                    }
                }
            }
        }

        String mediaId = stringOrNull(postData.get("mediaId"));
        if (isJWManifestIdCandidate(mediaId)) {
            String synthesizedUrl = JW_MANIFEST_BASE + mediaId + ".m3u8";
            JWLog.d(TAG, "resolvePlaybackUrl: synthesized JW manifest URL=" + JWLog.safe(synthesizedUrl));
            return synthesizedUrl;
        }

        JWLog.w(TAG, "resolvePlaybackUrl: no playback URL found in postData");
        return null;
    }

    /**
     * Create and configure background player for media playback
     * Following the same pattern as RNJWPlayerView.setConfig()
     */
    private void createBackgroundPlayer(Map<String, Object> postData) {
        createBackgroundPlayer(postData, false, 0L);
    }

    private void createBackgroundPlayer(Map<String, Object> postData, boolean preserveRecoveryState, long resumePositionMs) {
        JWLog.d(TAG, "createBackgroundPlayer(postDataKeys=" + (postData != null ? postData.keySet() : null) + ")");
        try {
            // If a UI player is currently active, do not create a headless/background player
            if (PlaybackManager.getInstance().isUIActive()) {
                JWLog.w(TAG, "UI player is active, skipping background player creation");
                return;
            }
            // Ensure no other player is active and wait for cleanup to finish
            if (preserveRecoveryState) {
                PlaybackManager.getInstance().clearPlayer(this);
            } else {
                PlaybackManager.getInstance().stopAndCleanupCurrentPlayer();
            }

            if (backgroundPlayer != null) {
                cleanupBackgroundPlayer(true);
            }
            
            String playbackUrl = resolvePlaybackUrl(postData);
            if (playbackUrl == null) {
                JWLog.e(TAG, "No playback URL available");
                return;
            }
            currentPlaybackUrl = playbackUrl;
            currentMediaRequiresNetwork = !isLocalPlaybackUrl(playbackUrl);
            if (preserveRecoveryState) {
                networkStoppedForRecovery = true;
                pendingResumeAfterNetworkRecovery = true;
                backgroundRecoveryInProgress = true;
                lastKnownRealPlaybackPositionMs = Math.max(0L, resumePositionMs);
            } else {
                networkStoppedForRecovery = false;
                pendingResumeAfterNetworkRecovery = false;
                backgroundRecoveryInProgress = false;
                backgroundRecoveryReloadAttempts = 0;
                lastKnownRealPlaybackPositionMs = 0L;
            }
            JWLog.d(TAG, "NETWORK_GUARD: headless media requiresNetwork=" + currentMediaRequiresNetwork
                    + " url=" + JWLog.safe(playbackUrl));

            String title = stringOrNull(postData.get("title"));
            String mediaId = stringOrNull(postData.get("mediaId"));
                Map<String, Object> playingInfo = playingInfoManager != null
                    ? playingInfoManager.getCurrentPlayingInfo() : null;
                String subtitle = playingInfo != null ? stringOrNull(playingInfo.get("subtitle")) : null;

            int duration = 0;
            Object durationObj = postData.get("duration");
            if (durationObj instanceof Number) {
                duration = ((Number) durationObj).intValue();
            }

            int startTime = 0;
            Object startTimeObj = postData.get("startTime");
            if (startTimeObj instanceof Number) {
                startTime = ((Number) startTimeObj).intValue();
            } else {
                Object timepointObj = postData.get("timepoint");
                if (timepointObj instanceof Number) {
                    startTime = ((Number) timepointObj).intValue();
                }
            }

            String imageUrl = resolveImageUrl(postData);
            JWLog.d(TAG, "Resolved background playback URL=" + JWLog.safe(playbackUrl) + ", image=" + JWLog.safe(imageUrl));
            
            // Create playlist item like RNJWPlayerView does with image
            PlaylistItem.Builder playlistBuilder = new PlaylistItem.Builder()
                    .file(playbackUrl)
                    .title(title != null ? title : "Unknown Title")
                    .description(subtitle)
                    .mediaId(mediaId != null ? mediaId : "unknown");

            // Add duration if available
            if (duration > 0) {
                playlistBuilder.duration(duration);
            }

            // Add start time if available
            if (startTime > 0) {
                playlistBuilder.startTime(startTime);
            }
            // Remember the position this player was BUILT to resume from. getPosition() reads 0
            // until the ExoPlayer exists and the seek commits, so a handoff snapshot taken in that
            // window would tell the app to open at 0:00 and discard the user's place in the track.
            // See getComprehensivePlaybackState().
            backgroundStartPositionMs = Math.max(0L, (long) startTime * 1000L);
            
            // Add image if available
            if (imageUrl != null) {
                playlistBuilder.image(imageUrl);
                JWLog.d(TAG, "📱 JAVA: Added image to PlaylistItem: " + imageUrl);
            }
            
            PlaylistItem playlistItem = playlistBuilder.build();
            
            JWLog.d(TAG, "📱 JAVA: Created PlaylistItem");
            
            // Create player config for background audio
            PlayerConfig playerConfig = new PlayerConfig.Builder()
                    .playlist(java.util.Arrays.asList(playlistItem))
                    .autostart(true) // Auto-start for headless mode
                    .build();
            
            // Set JWPlayer license (required before creating player)
            try {
                // Use the same Android license as the main app
                String jwLicense = "mPb2iD4lDPvP42HIrush+pnBtg/q+9nUUCZfVw==";
                new LicenseUtil().setLicenseKey(context, jwLicense);
            } catch (Exception e) {
                JWLog.e(TAG, "Error setting JWPlayer license", e);
                // Continue anyway, license might already be set by main app
            }
            
            // Create RNJWPlayer view first (required pattern)
            backgroundPlayerView = new RNJWPlayer(context);
            
            // Get the actual JWPlayer from the view (pass this as LifecycleOwner)
            backgroundPlayer = backgroundPlayerView.getPlayer(this);

            // Reset readiness flags for fresh player
            isPlayerReady = false;
            hasStartedPlayback = false;
            
            // Register this new player as the active one
            PlaybackManager.getInstance().setActivePlayer(backgroundPlayer, this);

            // Add event listeners before setup
            backgroundPlayer.addListeners(this);

            // Attach service ownership before setup() starts DNS/manifest loading. The service
            // already has a bootstrap notification, and this attachment replaces it with the
            // shared MediaSession notification as soon as binding completes.
            serviceMediaApi = new ServiceMediaApi(backgroundPlayer);
            NotificationManager notificationManager = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
            notificationHelper = new RNJWNotificationHelper.Builder(context, notificationManager).build();
            mediaServiceController = new RNJWMediaServiceController.Builder(context, backgroundPlayer)
                    .serviceMediaApi(serviceMediaApi)
                    .notificationHelper(notificationHelper)
                    .owner("headless", currentMediaGeneration)
                    .build();
                mediaSessionHelper = mediaServiceController.getMediaSessionHelper();
            mediaServiceController.bindService();

            backgroundPlayer.setup(playerConfig);

            if (backgroundPlayer.getPlaylist() != null && !backgroundPlayer.getPlaylist().isEmpty()) {
                PlaylistItem currentItem = backgroundPlayer.getPlaylist().get(0);
            } else {
                JWLog.w(TAG, "WARNING: Playlist is null or empty after setup!");
            }
            
            JWLog.d(TAG, "📱 JAVA: Background player creation completed successfully");
            emitActiveHeadlessPlaybackAvailable("background-player-created");
            // Artwork fetch gating (avoid duplicate network if metadata already has bitmap)
            try {
                // imageUrl already declared earlier in createBackgroundPlayer; reuse it here
                if (imageUrl != null) {
                    boolean needFetch = true;
                    final MediaSessionCompat sharedMediaSession =
                            RNJWSharedMediaSession.get(this.context);
                    if (sharedMediaSession != null) {
                        try {
                            MediaMetadataCompat md = sharedMediaSession.getController().getMetadata();
                            if (md != null && md.getBitmap(MediaMetadataCompat.METADATA_KEY_ALBUM_ART) != null) {
                                needFetch = false;
                                JWLog.d(TAG, "ARTWORK_DEBUG: existing bitmap present; skip fetch");
                            }
                        } catch (Exception metaEx) {
                            JWLog.w(TAG, "ARTWORK_DEBUG: metadata inspection failed: " + metaEx.getMessage());
                        }
                    }
                    if (needFetch) {
                        scheduleAlbumArtFetch(imageUrl);
                    } else {
                        JWLog.d(TAG, "ARTWORK_DEBUG: Skipping artwork fetch (bitmap already present)");
                    }
                }
            } catch (Exception artEx) {
                JWLog.w(TAG, "ARTWORK_DEBUG: gating error: " + artEx.getMessage());
            }
        } catch (Exception e) {
            JWLog.e(TAG, "Error creating background player", e);
            cleanupBackgroundPlayer(preserveRecoveryState);
        }
    }
    
    public static synchronized JWPlayerNativePlaybackHandler getInstance(Context context) {
        // JWLog.d(TAG, "getInstance(context=" + context + ")");
        if (instance == null) {
            instance = new JWPlayerNativePlaybackHandler(context);
        }
        return instance;
    }
    
    /**
     * Public method to stop and cleanup all background playback
     * Called when notification is dismissed or app needs to cleanup
     */
    public void stopAndCleanup() {
        // Resolved per call, never cached in a field: media-browser may release and
        // recreate the shared session, and a stale reference publishes into a dead one.
        final MediaSessionCompat sharedMediaSession = RNJWSharedMediaSession.get(this.context);
        JWLog.d(TAG, "📱 JAVA: stopAndCleanup called - stopping all background playback");
        boolean replacingOwner = PlaybackManager.getInstance().isTransitioning();
        
        saveCurrentSeekPosition();

        // Let the playback manager know this player is being destroyed.
        PlaybackManager.getInstance().clearPlayer(this);

        try {
            // Stop position updates
            stopPositionUpdates();
            
            // Preserve handoff state until the UI owner confirms the same generation.
            if (!replacingOwner && playingInfoManager != null) {
                playingInfoManager.clearPlayingInfo();
            }
            
            // Cleanup background player
            cleanupBackgroundPlayer(replacingOwner);
            
            // Update MediaSession to stopped state
            if (!replacingOwner && sharedMediaSession != null && sharedMediaSession.isActive()) {
                PlaybackStateCompat.Builder builder = new PlaybackStateCompat.Builder()
                    .setState(PlaybackStateCompat.STATE_STOPPED, 0, 1.0f)
                    .setActions(PlaybackStateCompat.ACTION_PLAY | 
                               PlaybackStateCompat.ACTION_PAUSE | 
                               PlaybackStateCompat.ACTION_STOP |
                               PlaybackStateCompat.ACTION_SKIP_TO_NEXT |
                               PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS |
                               PlaybackStateCompat.ACTION_SEEK_TO);
                // Preserve custom actions (e.g. Android Auto speed button)
                try {
                    PlaybackStateCompat existing = sharedMediaSession.getController().getPlaybackState();
                    if (existing != null) {
                        for (PlaybackStateCompat.CustomAction ca : existing.getCustomActions()) {
                            builder.addCustomAction(ca);
                        }
                    }
                } catch (Exception ignored) {}
                { PlaybackStateCompat outgoingState = builder.build(); logHandlerStateWrite(sharedMediaSession, outgoingState); sharedMediaSession.setPlaybackState(outgoingState); }
            }
            
            JWLog.d(TAG, "📱 JAVA: stopAndCleanup completed successfully");
        } catch (Exception e) {
            JWLog.e(TAG, "📱 JAVA: Error during stopAndCleanup", e);
        }
    }
    
    private void saveCurrentSeekPosition() {
        JWLog.d(TAG, "saveCurrentSeekPosition()");

        // Persist last known position before stopping to enable accurate UI resume
        try {
            long lastMs = 0L;
            try { lastMs = (long) (backgroundPlayer != null ? backgroundPlayer.getPosition() * 1000 : 0); } catch (Exception ignored) {}
            if (lastMs > 0) {
                Map<String, Object> info = playingInfoManager != null ? playingInfoManager.getCurrentPlayingInfo() : null;
                if (info != null) {
                    Object extIdObj = info.get("mediaId");
                    if (extIdObj instanceof String) {
                        String externalMediaId = (String) extIdObj;
                        if (externalMediaId != null && !externalMediaId.isEmpty()) {
                            if (RNJWMediaSessionHelper.isBeforeResumeSeek(externalMediaId, lastMs)) {
                                JWLog.d(TAG, "saveCurrentSeekPosition: " + lastMs + "ms for mediaId="
                                        + externalMediaId + " is from before its resume seek; not kept");
                                return;
                            }
                            // CRITICAL: Also update static cache in RNJWMediaSessionHelper
                            // This ensures the UI player gets the correct position on handoff
                            try {
                                RNJWMediaSessionHelper.cachePositionForHandoff(externalMediaId, lastMs);
                                JWLog.d(TAG, "Cached position in RNJWMediaSessionHelper: " + lastMs + "ms for mediaId=" + externalMediaId);
                            } catch (Exception cacheEx) {
                                JWLog.w(TAG, "Failed to cache position in RNJWMediaSessionHelper: " + cacheEx.getMessage());
                            }
                            
                            Class<?> mediaBrowserServiceClass = Class.forName("com.mediabrowser.MediaBrowserService");
                            java.lang.reflect.Method reportSeek = mediaBrowserServiceClass.getMethod("updateSeekPosition", String.class, long.class);
                            reportSeek.invoke(null, externalMediaId, lastMs);
                            
                            JWLog.d(TAG, "Persisted last headless position: " + lastMs + "ms for mediaId=" + externalMediaId);
                        }
                    } else {
                        JWLog.w(TAG, "Invalid mediaId type when persisting last headless position");
                    }
                } else {
                    JWLog.w(TAG, "No playing info available to persist last headless position");
                }
            }
        } catch (Exception persistLastEx) {
            JWLog.w(TAG, "Persist last headless position failed: " + persistLastEx.getMessage());
        }
    }

    /**
     * Public method to stop background playback (called from UI components)
     */
    public void stopBackgroundPlayback() {
        JWLog.d(TAG, "📱 JAVA: stopBackgroundPlayback called from UI");
        if (backgroundPlayer != null) {
            cleanupBackgroundPlayer(false);
        }
    }
    
    /**
     * Seek to a specific position in the background player
     */
    public void seekToPosition(long positionMs) {
        JWLog.d(TAG, "seekToPosition(positionMs=" + positionMs + ")");
        if (backgroundPlayer != null) {
            try {
                boolean shouldResume = isPlaying || (autoStartEnabled && !hasStartedPlayback);
                wasPlayingBeforeSeek = isPlaying;
                double positionSeconds = positionMs / 1000.0;
                backgroundPlayer.seek(positionSeconds);
                JWLog.d(TAG, "Background player seeked to: " + positionSeconds + "s (wasPlaying=" + wasPlayingBeforeSeek + " shouldResume=" + shouldResume + ")");
                if (shouldResume) {
                    mainHandler.postDelayed(() -> {
                        if (backgroundPlayer != null && (wasPlayingBeforeSeek || (autoStartEnabled && !hasStartedPlayback))) {
                            try {
                                JWLog.d(TAG, "Attempting autoplay resume after seek");
                                backgroundPlayer.play();
                            } catch (Exception e) {
                                JWLog.w(TAG, "Autoplay resume after seek failed: " + e.getMessage());
                            }
                        }
                    }, 150);
                }
            } catch (Exception e) {
                JWLog.e(TAG, "Error seeking background player", e);
            }
        } else {
            JWLog.w(TAG, "Cannot seek: background player is null");
        }
    }
    
    /**
     * Check if background player is active and playing
     */
    public boolean isBackgroundPlayerActive() {
        JWLog.d(TAG, "isBackgroundPlayerActive() -> " + (backgroundPlayer != null && isPlaying));
        return backgroundPlayer != null && isPlaying;
    }

    /**
     * DIAGNOSTIC ONLY: records this owner's writes to the shared MediaSession, in the same
     * STATEWRITE format RNJWMediaSessionHelper uses, so two owners that disagree are attributable
     * in one grep.
     *
     * Added 2026-09-19. Until now only the helper's write sites were instrumented, while this class
     * has five and MediaBrowserService eleven — so the capture in which Android Auto and the app
     * showed two different clocks (logcat_android17_2026-09-19_12-19-29) could not rule this owner
     * in or out. Changes no behaviour.
     */
    private void logHandlerStateWrite(MediaSessionCompat session, PlaybackStateCompat outgoing) {
        if (!JWLog.isVerbose() || outgoing == null) {
            return;
        }
        String site = "unknown";
        try {
            site = Thread.currentThread().getStackTrace()[3].getMethodName();
        } catch (Throwable ignored) {}
        int previousState = -1;
        long previousPositionMs = -1L;
        try {
            PlaybackStateCompat previous = session != null
                    ? session.getController().getPlaybackState() : null;
            if (previous != null) {
                previousState = previous.getState();
                previousPositionMs = previous.getPosition();
            }
        } catch (Throwable ignored) {}
        long liveMs = -1L;
        try {
            if (backgroundPlayer != null) {
                liveMs = (long) (backgroundPlayer.getPosition() * 1000d);
            }
        } catch (Throwable ignored) {}
        JWLog.d(TAG, "STATEWRITE[handler." + site + "] newState=" + outgoing.getState()
                + " newPosition=" + outgoing.getPosition() + "ms speed=" + outgoing.getPlaybackSpeed()
                + " backgroundLive=" + liveMs + "ms"
                + " previousState=" + previousState
                + " previousPosition=" + previousPositionMs + "ms");
    }

    /**
     * Whether the background player is ready to actually accept a {@code seek()} call right now,
     * as opposed to still IDLE/loading a just-selected item, where JW silently swallows
     * {@code seek()} with no callback at all.
     * Mirrors {@code RNJWMediaSessionHelper.isStateReadyForSeek} exactly — keep the two in step.
     * {@code isPlayerReady}/{@code isBackgroundPlayerActive} do not answer this: the former is
     * never actually set true anywhere in this class, and the latter reflects "is playing", not
     * "is ready for a seek".
     *
     * BUFFERING requires a known duration: measured 2026-09-18, a seek dispatched while a freshly
     * selected item was still loading (state BUFFERING, duration still 0) was swallowed, and the
     * session then published the lost target while playback ran from 0. Accepting BUFFERING on its
     * own admitted precisely that case.
     */
    public boolean isBackgroundPlayerReadyForSeek() {
        if (backgroundPlayer == null) {
            return false;
        }
        double duration = 0;
        PlayerState state = null;
        try {
            duration = backgroundPlayer.getDuration();
            state = backgroundPlayer.getState();
        } catch (Exception ignored) {
            // fall through with duration == 0, state == null
        }
        if (state == PlayerState.PLAYING || state == PlayerState.PAUSED) {
            return true;
        }
        return state == PlayerState.BUFFERING && duration > 0;
    }
    
    /**
     * Get current background player info for session coordination
     */
    public Map<String, Object> getCurrentBackgroundPlayerInfo() {
        // JWLog.d(TAG, "getCurrentBackgroundPlayerInfo()");
        if (backgroundPlayer != null && playingInfoManager.hasPendingMedia()) {
            Map<String, Object> currentInfo = playingInfoManager.getCurrentPlayingInfo();
            if (currentInfo != null) {
                Map<String, Object> playerInfo = new HashMap<>();
                playerInfo.put("mediaId", currentInfo.get("mediaId"));
                playerInfo.put("title", currentInfo.get("title"));
                playerInfo.put("isPlaying", isPlaying);
                try {
                    playerInfo.put("position", backgroundPlayer.getPosition());
                } catch (Exception e) {
                    playerInfo.put("position", 0.0);
                }
                return playerInfo;
            }
        }
        return null;
    }
    
    /**
     * Transfer playback to UI player (stop background, return current state)
     */
    public Map<String, Object> transferToUIPlayer() {
        // Resolved per call, never cached in a field: media-browser may release and
        // recreate the shared session, and a stale reference publishes into a dead one.
        final MediaSessionCompat sharedMediaSession = RNJWSharedMediaSession.get(this.context);
        JWLog.d(TAG, "transferToUIPlayer()");
        Map<String, Object> currentState = getCurrentBackgroundPlayerInfo();
        if (backgroundPlayer != null) {
            JWLog.d(TAG, "Transferring background player to UI player");
            // Stop background player but don't clean up session
            try {
                // Get current position before stopping
                long currentPositionMs = 0;
                try {
                    currentPositionMs = (long)(backgroundPlayer.getPosition() * 1000); // Convert to milliseconds
                } catch (Exception e) {
                    currentPositionMs = 0;
                }

                saveCurrentSeekPosition();
                
                backgroundPlayer.pause();
                backgroundPlayer.stop();
                backgroundPlayer = null;
                isPlaying = false;
                
                // Update session state to indicate transfer with current position
                if (sharedMediaSession != null) {
                    PlaybackStateCompat.Builder builder = new PlaybackStateCompat.Builder()
                        .setState(PlaybackStateCompat.STATE_PAUSED, currentPositionMs, 1.0f)
                        .setActions(PlaybackStateCompat.ACTION_PLAY | 
                                   PlaybackStateCompat.ACTION_PAUSE | 
                                   PlaybackStateCompat.ACTION_STOP |
                                   PlaybackStateCompat.ACTION_SEEK_TO);
                    // Preserve custom actions (e.g. Android Auto speed button)
                    try {
                        PlaybackStateCompat existing = sharedMediaSession.getController().getPlaybackState();
                        if (existing != null) {
                            for (PlaybackStateCompat.CustomAction ca : existing.getCustomActions()) {
                                builder.addCustomAction(ca);
                            }
                        }
                    } catch (Exception ignored) {}
                    { PlaybackStateCompat outgoingState = builder.build(); logHandlerStateWrite(sharedMediaSession, outgoingState); sharedMediaSession.setPlaybackState(outgoingState); }
                }
            } catch (Exception e) {
                JWLog.e(TAG, "Error during background player transfer", e);
            }
        }
        return currentState;
    }
    
    /**
     * Handle media item selection triggered from Android Auto or MediaBrowser
     * Now attempts to create actual background playback using JWPlayer ServiceMediaApi
     */
    public void handleHeadlessMediaSelection(String mediaId, String title, String subtitle, 
                                           String icon, Map<String, Object> extras) {
        JWLog.d(TAG, "handleHeadlessMediaSelection(mediaId=" + JWLog.safe(mediaId) + ", title=" + JWLog.safe(title) + ")");

        // [PLAYLIST-ADVANCE-FIX] RC-5 / 1d: drop a duplicate selection of the same mediaId within the
        // dedupe window. The advance was delivered twice ~1.3s apart, spinning up two background
        // players (ExoPlayer init/release churn) while the network was blocked.
        long nowMs = System.currentTimeMillis();
        if (mediaId != null && mediaId.equals(lastHeadlessSelectionMediaId)
                && (nowMs - lastHeadlessSelectionAtMs) < HEADLESS_SELECTION_DEDUPE_WINDOW_MS) {
            JWLog.d(TAG, "[PLAYLIST-ADVANCE-FIX] handleHeadlessMediaSelection: dropping duplicate selection for mediaId="
                    + mediaId + " within " + (nowMs - lastHeadlessSelectionAtMs) + "ms");
            return;
        }
        lastHeadlessSelectionMediaId = mediaId;
        lastHeadlessSelectionAtMs = nowMs;

        // Log current state
        if (playingInfoManager.hasPendingMedia()) {
            Map<String, Object> currentInfo = playingInfoManager.getCurrentPlayingInfo();
            String currentMediaId = currentInfo != null ? (String) currentInfo.get("mediaId") : "null";
        }
        
        try {
            // If UI is already active, command the UI player to load this media instead of creating headless
            if (PlaybackManager.getInstance().isUIActive()) {
                // Note: MediaBrowserService already emits onMediaItemSelected, so we don't need to emit it again here

                // If we have the post payload, also command the current UI JWPlayer directly for immediate response
                final String postJsonForUi = extras != null ? (String) extras.get("info") : null;
                try {
                    final JWPlayer uiPlayer = PlaybackManager.getInstance().getActivePlayerIfUI();
                    if (uiPlayer != null && postJsonForUi != null) {
                        Type t = new TypeToken<Map<String, Object>>(){}.getType();
                        final Map<String, Object> post =
                                withAppPlaybackSource(mediaId, gson.fromJson(postJsonForUi, t));
                        final String playbackUrl = resolvePlaybackUrl(post);
                        final String artworkUrl = resolveImageUrl(post);
                        final int duration = post != null && post.get("duration") instanceof Number
                                ? ((Number) post.get("duration")).intValue()
                                : 0;

                        final String metadataArtwork = artworkUrl != null ? artworkUrl : icon;
                        updateMediaSessionMetadata(title, subtitle, metadataArtwork, post);

                        if (playbackUrl != null) {
                            final String finalArtworkUrl = artworkUrl;
                            final int finalDuration = duration;
                            final String finalPlaybackUrl = playbackUrl;
                            // Ensure player calls are made on the main thread
                            mainHandler.post(() -> {
                                try {
                                    PlaylistItem.Builder builder = new PlaylistItem.Builder()
                                            .file(finalPlaybackUrl)
                                            .title(title != null ? title : "Unknown Title 1")
                                            .mediaId(mediaId != null ? mediaId : "unknown");
                                    if (finalArtworkUrl != null) {
                                        builder.image(finalArtworkUrl);
                                    }
                                    if (finalDuration > 0) {
                                        builder.duration(finalDuration);
                                    }

                                    PlaylistItem item = builder.build();

                                    PlayerConfig cfg = new PlayerConfig.Builder()
                                            .playlist(java.util.Collections.singletonList(item))
                                            .autostart(true)
                                            .build();
                                    // setup() below rebuilds JW's UI from this bare config, which
                                    // re-enables the control bar with default styling. Capture the
                                    // real controls state first and hand the decision straight back
                                    // to the owning view, which knows whether PiP is suppressing
                                    // controls. Without this the full-size overlay reappeared inside
                                    // the PiP window on a native advance, and flashed on every
                                    // advance outside PiP.
                                    // See RNJWPlayerView.reassertControlsAfterExternalSetup.
                                    boolean controlsBeforeSetup = false;
                                    try {
                                        controlsBeforeSetup = uiPlayer.getControls();
                                    } catch (Exception ignored) {}
                                    final RNJWPlayerView ownerView =
                                            PlaybackManager.getInstance().getActiveUiPlayerView();

                                    uiPlayer.setup(cfg);

                                    // Same runnable, immediately after setup(), so no frame is
                                    // drawn with the control bar visible.
                                    if (ownerView != null) {
                                        ownerView.reassertControlsAfterExternalSetup(controlsBeforeSetup);
                                    } else {
                                        JWLog.w(TAG, "no owning RNJWPlayerView for controls re-assert"
                                                + " after native setup; leaving SDK default");
                                    }
                                    // Explicitly start playback for immediate response from AA (in case autostart is gated)
                                    try { uiPlayer.play(); } catch (Exception ignored) {}
                                    // Re-apply persisted playback speed — setup() resets to 1x
                                    try {
                                        float savedSpeed = RNJWMediaSessionHelper.currentSpeed;
                                        if (savedSpeed != 1.0f && savedSpeed > 0f) {
                                            uiPlayer.setPlaybackRate(savedSpeed);
                                            JWLog.d(TAG, "📱 JAVA: Restored playback speed to " + savedSpeed + "x on UI player");
                                        }
                                    } catch (Exception speedEx) {
                                        JWLog.w(TAG, "📱 JAVA: Failed to restore UI player speed: " + speedEx.getMessage());
                                    }
                                } catch (Exception e) {
                                    JWLog.w(TAG, "UI player load failed: " + e.getMessage());
                                    fallbackToReactNative(mediaId, uiPlayer);
                                }
                            });
                        } else {
                            JWLog.w(TAG, "UI player load skipped: no playback URL in post data; falling back to React dispatch");
                            fallbackToReactNative(mediaId, uiPlayer);
                        }
                    } else {
                        if (uiPlayer == null) {
                            JWLog.w(TAG, "UI player load skipped: active UI player not available; falling back to React dispatch");
                        } else {
                            JWLog.w(TAG, "UI player load skipped: no post payload supplied; falling back to React dispatch");
                        }
                        fallbackToReactNative(mediaId, uiPlayer);
                    }
                } catch (Exception ex) {
                    JWLog.w(TAG, "Failed to instruct UI player to load selection: " + ex.getMessage());
                    fallbackToReactNative(mediaId, null);
                }
                return;
            }

            currentMediaGeneration = MEDIA_GENERATION.incrementAndGet();
            pausedByUser = false;
            stoppedFromSession = false;
            completionPending = false;
            completionPendingGeneration = 0L;
            JWLog.d(TAG, "Accepted headless media generation=" + currentMediaGeneration
                    + " mediaId=" + mediaId);
            
            // Use PlaybackManager to stop any active player (UI or headless) and wait for idle
            PlaybackManager.getInstance().stopAndCleanupCurrentPlayer();
            
            // Emit stop event to React Native to stop any UI players
            emitStopEventToReactNative();
            
            // Extract post data from extras (if available)
            Map<String, Object> post = null;
            String postJson = extras != null ? (String) extras.get("info") : null;
            if (postJson != null) {
                JWLog.d(TAG, "📱 JAVA: Found post JSON in extras, parsing...");
                Type type = new TypeToken<Map<String, Object>>(){}.getType();
                post = withAppPlaybackSource(mediaId, gson.fromJson(postJson, type));
            } else {
                JWLog.w(TAG, "📱 JAVA: No post JSON found in extras");
            }

            String artworkUrl = stringOrNull(icon);
            if ((artworkUrl == null || artworkUrl.isEmpty()) && post != null) {
                artworkUrl = resolveImageUrl(post);
            }

            // Store the playing info for app restoration
            playingInfoManager.setCurrentPlayingInfo(mediaId, title, subtitle, artworkUrl, extras);
            JWLog.d(TAG, "📱 JAVA: Stored playing info for mediaId: " + mediaId);

            if (post != null) {
                String playbackUrl = resolvePlaybackUrl(post);
                JWLog.d(TAG, "📱 JAVA: Resolved playback URL=" + JWLog.safe(playbackUrl));

                updateMediaSessionMetadata(title, subtitle, artworkUrl, post);

                if (playbackUrl != null) {
                    JWLog.d(TAG, "📱 JAVA: Starting background playback for new media");
                    startBackgroundPlayback(post, title, subtitle);
                } else {
                    JWLog.w(TAG, "📱 JAVA: No valid URLs found for playback");
                    forgetUnloadedSelection(mediaId);
                }
            } else {
                updateMediaSessionMetadata(title, subtitle, artworkUrl, null);
                forgetUnloadedSelection(mediaId);
            }
            
        } catch (Exception e) {
            JWLog.e(TAG, "📱 JAVA: Error handling headless media selection", e);
        }
    }
    
    /**
     * Start background playback using JWPlayer ServiceMediaApi
     * Following the same pattern as RNJWPlayerView with background audio
     */
    private void startBackgroundPlayback(Map<String, Object> postData, String title, String subtitle) {
        JWLog.d(TAG, "📱 JAVA: startBackgroundPlayback called for: " + JWLog.safe(title) + " / " + JWLog.safe(subtitle));
        
        try {
            if (!RNJWMediaService.ensureStarted(
                    context,
                    "headless-selection-" + currentMediaGeneration)) {
                JWLog.e(TAG, "Playback FGS start rejected; refusing unowned headless playback");
                return;
            }

            // Request audio focus before starting playback
            if (!requestAudioFocus()) {
                JWLog.w(TAG, "📱 JAVA: Failed to get audio focus, delaying playback");
                return;
            }
            
            JWLog.d(TAG, "📱 JAVA: Audio focus granted, creating new background player");
            
            // Always create a new background player for the new media
            createBackgroundPlayer(postData);
            
            if (backgroundPlayer != null) {
                JWLog.d(TAG, "📱 JAVA: Background player created successfully");
                if (autoStartEnabled) {
                    startAutostartChain();
                }
                // Re-apply persisted playback speed to the new player instance.
                // JWPlayer.setup() resets speed to 1x, but the user's last chosen
                // speed is preserved in the static RNJWMediaSessionHelper.currentSpeed.
                try {
                    float savedSpeed = RNJWMediaSessionHelper.currentSpeed;
                    if (savedSpeed != 1.0f && savedSpeed > 0f) {
                        final float speedToApply = savedSpeed;
                        final JWPlayer player = backgroundPlayer;
                        // Delay slightly to ensure player is initialized after setup()
                        mainHandler.postDelayed(() -> {
                            try {
                                if (player != null) {
                                    player.setPlaybackRate(speedToApply);
                                    JWLog.d(TAG, "📱 JAVA: Restored playback speed to " + speedToApply + "x on new background player");
                                }
                            } catch (Exception e) {
                                JWLog.w(TAG, "📱 JAVA: Failed to restore playback speed: " + e.getMessage());
                            }
                        }, 300);
                    }
                } catch (Exception speedEx) {
                    JWLog.w(TAG, "📱 JAVA: Error reading saved speed: " + speedEx.getMessage());
                }
            } else {
                JWLog.e(TAG, "📱 JAVA: Failed to create background player");
            }
            
        } catch (Exception e) {
            JWLog.e(TAG, "📱 JAVA: Error starting background playback", e);
        }
    }
    
    /**
     * Get comprehensive playback state for app handoff (includes position and post data)
     * This method is designed for React Native app wake-up scenarios
     */
    /**
     * [2b FIX] Resolves whether the headless->UI handoff should hand back a PLAYING or PAUSED
     * player, from authoritative signals rather than the `isPlaying` bookkeeping flag (which can
     * be stale). Precedence:
     *   1. explicit user pause  -> paused;
     *   2. network-recovery intent (was playing, blocked, will resume) -> playing;
     *   3. live player state PLAYING/BUFFERING -> playing;
     *   4. not started yet (IDLE or unreadable) with autostart on -> playing;
     *   5. any other definite state (PAUSED/IDLE/COMPLETE/ERROR) -> paused;
     *   6. state unreadable -> fall back to the tracked flag.
     */
    private boolean resolveDesiredPlayingState(PlayerState observedState) {
        if (pausedByUser) {
            return false;
        }
        if (networkStoppedForRecovery || pendingResumeAfterNetworkRecovery) {
            return true;
        }
        if (observedState == PlayerState.PLAYING || observedState == PlayerState.BUFFERING) {
            return true;
        }
        // Stopped from the media session and not playing again: the user ended it. Play or Next
        // after the stop makes the player PLAYING or BUFFERING, which the rule above lets through.
        if (stoppedFromSession) {
            return false;
        }
        // Pre-start window: a background player that has never played yet reports IDLE, and the
        // rule below would translate that into desiredState="paused". That is wrong for the case
        // this snapshot exists to serve -- the user just picked something in Android Auto and the
        // app is opening to adopt it -- because player.setup() builds its ExoPlayer on an internal
        // thread and the snapshot is taken before playback can possibly have begun. Handing back
        // "paused" makes the adopting UI mount with autostart=false, so the user has to press play
        // a SECOND time in the car. Autostart plus "never started" is the same intent-to-play
        // reasoning already used for network-recovery resumes further down this class.
        // A PAUSED, COMPLETE or ERROR player has left that window, so only IDLE or an unreadable
        // state counts as not started.
        boolean notStartedState = observedState == null || observedState == PlayerState.IDLE;
        if (autoStartEnabled && !hasStartedPlayback && notStartedState) {
            return true;
        }
        if (observedState != null) {
            return false;
        }
        return isPlaying;
    }

    public WritableMap getComprehensivePlaybackState() {
        JWLog.d(TAG, "getComprehensivePlaybackState()");
        if (backgroundPlayer != null && playingInfoManager.hasPendingMedia()) {
            Map<String, Object> playingInfo = playingInfoManager.getCurrentPlayingInfo();
            if (playingInfo != null) {
                WritableMap result = Arguments.createMap();
                result.putString("mediaId", (String) playingInfo.get("mediaId"));
                result.putString("title", (String) playingInfo.get("title"));
                result.putString("subtitle", (String) playingInfo.get("subtitle"));
                result.putString("icon", (String) playingInfo.get("icon"));
                
                // [2b FIX] Derive the handoff's desired state from the ACTUAL player state, not the
                // stale `isPlaying` bookkeeping flag. That flag can read false while playback is
                // genuinely ongoing (e.g. a transient audio-focus blip at headless start set it
                // false and it was never corrected), which made the reopened UI mount paused
                // (autostart=false) even though MediaSession stayed PLAYING the whole background
                // window. getState() plus the recovery/user-pause intent flags are authoritative.
                PlayerState observedState = null;
                try {
                    observedState = backgroundPlayer.getState();
                } catch (Exception stateEx) {
                    JWLog.w(TAG, "getComprehensivePlaybackState: getState() failed: " + stateEx.getMessage());
                }
                boolean effectivePlaying = resolveDesiredPlayingState(observedState);

                // Add current player state
                result.putBoolean("isPlaying", effectivePlaying);
                result.putBoolean("hasActivePlayer", true);
                result.putString("desiredState", effectivePlaying ? "playing" : "paused");
                result.putString("pauseReason", effectivePlaying
                    ? "none"
                    : (pausedByUser || stoppedFromSession ? "user" : "system"));
                result.putDouble("mediaGeneration", (double) currentMediaGeneration);
                if (currentPlaybackUrl != null && !currentPlaybackUrl.isEmpty()) {
                    result.putString("currentPlaybackUrl", currentPlaybackUrl);
                    String lowerUrl = currentPlaybackUrl.toLowerCase();
                    result.putString("sourceKind",
                        lowerUrl.contains(".m3u8")
                            ? "hls"
                            : (isLocalPlaybackUrl(currentPlaybackUrl)
                                ? "local"
                                : "progressive"));
                }
                
                // Add current position (critical for seamless handoff)
                try {
                    double currentPosition = backgroundPlayer.getPosition();
                    // Fall back to the position this player was built to resume from while the live
                    // playhead still reads 0: setup() creates the ExoPlayer asynchronously, so a
                    // snapshot taken before it exists (the Android-Auto-selection handoff, which is
                    // requested within ~2ms of creation) would otherwise report 0 and the adopting
                    // app would restart the track from the beginning.
                    if (currentPosition <= 0.0 && !hasStartedPlayback && backgroundStartPositionMs > 0L) {
                        currentPosition = backgroundStartPositionMs / 1000.0;
                        JWLog.d(TAG, "📱 JAVA: handoff position not yet live; using intended resume "
                                + currentPosition + "s (backgroundStartPositionMs="
                                + backgroundStartPositionMs + ")");
                    }
                    result.putDouble("currentPosition", currentPosition);
                    JWLog.d(TAG, "📱 JAVA: Current headless position: " + currentPosition + "s");
                } catch (Exception e) {
                    result.putDouble("currentPosition", 0.0);
                    JWLog.w(TAG, "📱 JAVA: Could not get current position: " + e.getMessage());
                }
                
                // Convert extras back to WritableMap (includes full post object)
                @SuppressWarnings("unchecked")
                Map<String, Object> extras = (Map<String, Object>) playingInfo.get("extras");
                if (extras != null) {
                    WritableMap extrasMap = Arguments.createMap();
                    for (Map.Entry<String, Object> entry : extras.entrySet()) {
                        Object value = entry.getValue();
                        if (value instanceof String) {
                            extrasMap.putString(entry.getKey(), (String) value);
                        } else if (value instanceof Integer) {
                            extrasMap.putInt(entry.getKey(), (Integer) value);
                        } else if (value instanceof Boolean) {
                            extrasMap.putBoolean(entry.getKey(), (Boolean) value);
                        } else if (value instanceof Double) {
                            extrasMap.putDouble(entry.getKey(), (Double) value);
                        }
                    }
                    result.putMap("extras", extrasMap);
                    
                    // Extract and add the post object for React Native openPlayer method
                    String postJson = (String) extras.get("info");
                    if (postJson != null) {
                        result.putString("postJson", postJson);
                        JWLog.d(TAG, "📱 JAVA: Added post JSON for handoff");
                    }
                }
                
                JWLog.d(TAG, "📱 JAVA: Comprehensive playback state prepared for handoff"
                    + " generation=" + currentMediaGeneration
                    + " desiredState=" + (effectivePlaying ? "playing" : "paused")
                    + " source=" + JWLog.safe(currentPlaybackUrl));
                return result;
            }
        }
        
        // Return null if no active headless playback
        JWLog.d(TAG, "📱 JAVA: No active headless playback found");
        return null;
    }

    /**
     * Get pending media info for app restoration (legacy method)
     */
    public WritableMap getPendingMediaInfo() {
        JWLog.d(TAG, "getPendingMediaInfo()");
        if (playingInfoManager.hasPendingMedia()) {
            Map<String, Object> playingInfo = playingInfoManager.getCurrentPlayingInfo();
            if (playingInfo != null) {
                WritableMap result = Arguments.createMap();
                result.putString("mediaId", (String) playingInfo.get("mediaId"));
                result.putString("title", (String) playingInfo.get("title"));
                result.putString("subtitle", (String) playingInfo.get("subtitle"));
                result.putString("icon", (String) playingInfo.get("icon"));
                
                // Convert extras back to WritableMap
                @SuppressWarnings("unchecked")
                Map<String, Object> extras = (Map<String, Object>) playingInfo.get("extras");
                if (extras != null) {
                    WritableMap extrasMap = Arguments.createMap();
                    for (Map.Entry<String, Object> entry : extras.entrySet()) {
                        Object value = entry.getValue();
                        if (value instanceof String) {
                            extrasMap.putString(entry.getKey(), (String) value);
                        } else if (value instanceof Integer) {
                            extrasMap.putInt(entry.getKey(), (Integer) value);
                        } else if (value instanceof Boolean) {
                            extrasMap.putBoolean(entry.getKey(), (Boolean) value);
                        }
                    }
                    result.putMap("extras", extrasMap);
                }
                
                return result;
            }
        }
        return null;
    }
    
    /**
     * Clear pending media info and cleanup background player
     */
    public void clearPendingMedia() {
        JWLog.d(TAG, "clearPendingMedia()");
        playingInfoManager.clearPlayingInfo();
        cleanupBackgroundPlayer(false);
    }
    
    /**
     * Get the current background player instance for MediaSession control
     */
    public JWPlayer getBackgroundPlayer() {
        JWLog.d(TAG, "getBackgroundPlayer() -> " + JWLog.id(backgroundPlayer));
        return backgroundPlayer;
    }
    
    /**
     * Control methods for MediaSession callbacks
     */
    public void playFromMediaSession() {
        JWLog.d(TAG, "playFromMediaSession()");
        pausedByUser = false;
        if (shouldBlockPlayForNetwork("playFromMediaSession")) {
            publishBackgroundPausedForNetwork("playFromMediaSession");
            return;
        }

        if (backgroundPlayer != null) {
            PlayerState stateBeforePlay = null;
            try { stateBeforePlay = backgroundPlayer.getState(); } catch (Exception ignored) {}
            if (currentMediaRequiresNetwork
                    && isNetworkAvailable()
                    && (networkStoppedForRecovery || pendingResumeAfterNetworkRecovery)
                    && isBackgroundStateNeedingReload(stateBeforePlay)) {
                long resumePositionMs = rememberBackgroundPosition("playFromMediaSession-reload");
                if (reloadBackgroundPlayerForNetworkRecovery(resumePositionMs, "playFromMediaSession")) {
                    return;
                }
            }

            backgroundPlayer.play();
            if (networkStoppedForRecovery || pendingResumeAfterNetworkRecovery) {
                scheduleBackgroundRecoveryVerification(lastKnownRealPlaybackPositionMs, "playFromMediaSession");
            }
        }
    }
    
    public void pauseFromMediaSession() {
        JWLog.d(TAG, "pauseFromMediaSession()");
        pausedByUser = true;
        pendingResumeAfterNetworkRecovery = false;
        networkStoppedForRecovery = false;
        backgroundRecoveryInProgress = false;
        if (backgroundPlayer != null) {
            backgroundPlayer.pause();
        }
    }
    
    /**
     * A stop from the media session (car or media key) is the user's decision: the handoff
     * snapshot must not report the stopped item as wanting to play. The stop itself goes to the
     * JW ServiceMediaApi, so RNJWMediaSessionHelper.performStop tells us here. It only counts
     * while the player is not playing (see resolveDesiredPlayingState), and a new selection
     * clears it.
     */
    public void noteStoppedFromMediaSession() {
        JWLog.d(TAG, "noteStoppedFromMediaSession()");
        stoppedFromSession = true;
        pendingResumeAfterNetworkRecovery = false;
        networkStoppedForRecovery = false;
        backgroundRecoveryInProgress = false;
    }

    public void stopFromMediaSession() {
        JWLog.d(TAG, "stopFromMediaSession()");
        if (backgroundPlayer != null) {
            backgroundPlayer.stop();
            cleanupBackgroundPlayer(false);
        }
    }
    
    /**
     * Start position updates for MediaSession
     */
    private void startPositionUpdates() {
        JWLog.d(TAG, "startPositionUpdates()");
        if (positionUpdateTimer != null) {
            positionUpdateTimer.cancel();
        }
        
        positionUpdateTimer = new Timer();
        positionUpdateTimer.scheduleAtFixedRate(new TimerTask() {
            @Override
            public void run() {
                updateMediaSessionPosition();
            }
        }, 1000, 1000); // Update every second
    }
    
    /**
     * Stop position updates
     */
    private void stopPositionUpdates() {
        JWLog.d(TAG, "stopPositionUpdates()");
        if (positionUpdateTimer != null) {
            positionUpdateTimer.cancel();
            positionUpdateTimer = null;
        }
    }
    
    /**
     * Update MediaSession with current position
     */
    private void updateMediaSessionPosition() {
        // Resolved per call, never cached in a field: media-browser may release and
        // recreate the shared session, and a stale reference publishes into a dead one.
        final MediaSessionCompat sharedMediaSession = RNJWSharedMediaSession.get(this.context);
        JWLog.d(TAG, "updateMediaSessionPosition()");
        if (backgroundPlayer != null) {
            try {
                long position = (long)(backgroundPlayer.getPosition() * 1000); // Convert to milliseconds
                lastKnownRealPlaybackPositionMs = Math.max(0L, position);
                PlayerState playerState;
                try {
                    playerState = backgroundPlayer.getState();
                } catch (Exception ignored) {
                    playerState = isPlaying ? PlayerState.PLAYING : PlayerState.PAUSED;
                }

                if (playerState == PlayerState.PLAYING && networkStoppedForRecovery && isNetworkAvailable()) {
                    JWLog.d(TAG, "NETWORK_GUARD: headless clearing stale recovery stop flag from position sync");
                    networkStoppedForRecovery = false;
                    pendingResumeAfterNetworkRecovery = false;
                    backgroundRecoveryInProgress = false;
                    backgroundRecoveryReloadAttempts = 0;
                    hasStartedPlayback = true;
                }

                boolean actuallyPlaying = playerState == PlayerState.PLAYING && !networkStoppedForRecovery;
                int sessionState = actuallyPlaying
                        ? PlaybackStateCompat.STATE_PLAYING
                        : (playerState == PlayerState.BUFFERING
                            ? PlaybackStateCompat.STATE_BUFFERING
                            : PlaybackStateCompat.STATE_PAUSED);
                // Keep MediaSession playback state in sync when available
                if (sharedMediaSession != null) {
                    float speed = actuallyPlaying ? RNJWMediaSessionHelper.currentSpeed : 0.0f;
                    PlaybackStateCompat.Builder builder = new PlaybackStateCompat.Builder()
                        .setState(sessionState, position, speed)
                        .setActions(PlaybackStateCompat.ACTION_PLAY | 
                                   PlaybackStateCompat.ACTION_PLAY_PAUSE |
                                   PlaybackStateCompat.ACTION_PAUSE | 
                                   PlaybackStateCompat.ACTION_STOP |
                                   PlaybackStateCompat.ACTION_SEEK_TO |
                                   PlaybackStateCompat.ACTION_SKIP_TO_NEXT |
                                   PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS |
                                   PlaybackStateCompat.ACTION_PLAY_FROM_MEDIA_ID);
                    // Preserve custom actions (e.g. Android Auto speed button)
                    try {
                        PlaybackStateCompat existing = sharedMediaSession.getController().getPlaybackState();
                        if (existing != null) {
                            for (PlaybackStateCompat.CustomAction ca : existing.getCustomActions()) {
                                builder.addCustomAction(ca);
                            }
                        }
                    } catch (Exception ignored) {}
                    { PlaybackStateCompat outgoingState = builder.build(); logHandlerStateWrite(sharedMediaSession, outgoingState); sharedMediaSession.setPlaybackState(outgoingState); }
                    sharedMediaSession.setActive(true);
                }

                saveCurrentSeekPosition();
                    
            } catch (Exception e) {
                // Ignore errors during position updates
            }
        }
    }
    
    /**
     * Cleanup background player resources
     */
    private void cleanupBackgroundPlayer() {
        cleanupBackgroundPlayer(PlaybackManager.getInstance().isTransitioning());
    }

    private void cleanupBackgroundPlayer(boolean transfer) {
        JWLog.d(TAG, "cleanupBackgroundPlayer(transfer=" + transfer + ")");
        try {
            JWLog.d(TAG, "🎵 JWPlayerNativePlaybackHandler: Cleaning up background player");

            if (mediaServiceController != null) {
                if (transfer) {
                    mediaServiceController.prepareForTransfer("headless-player-replacement");
                } else {
                    mediaServiceController.stopAndUnbind("headless-player-stop");
                }
                mediaServiceController = null;
                // Deliberately NOT clearing mediaSessionHelper here. The old code assumed the
                // controller had already detached it through the service, but that only happens
                // when RNJWMediaService.prepareOwnerTransfer accepts the token — and it rejects
                // it ("Ignoring stale transfer token=… current=null") whenever the owner has not
                // attached yet, which is the normal case here: bindService() is asynchronous and
                // a UI player replacing us arrives within ~80ms, long before onServiceConnected.
                // Nulling the reference then skipped the explicit detach block below, leaving the
                // helper subscribed to the player: it went on to receive onPlaylistItem, request
                // audio focus and TRIGGER PLAY on a player nobody owned any more. Keep the
                // reference so that block always runs; detachForTransfer() is what removes its
                // listeners and releases its focus.
            }
            
            // Stop position updates
            stopPositionUpdates();
            
            saveCurrentSeekPosition();
            
            // Release audio focus
            releaseAudioFocus();
            
            if (backgroundPlayer != null) {
                JWLog.d(TAG, "🎵 JWPlayerNativePlaybackHandler: 🔧 Player state before cleanup: " + backgroundPlayer.getState());
                
                // Stop the player before cleanup
                try {
                    backgroundPlayer.stop();
                    JWLog.d(TAG, "🎵 JWPlayerNativePlaybackHandler: 🔧 Player stopped successfully");
                } catch (Exception e) {
                    JWLog.w(TAG, "🎵 JWPlayerNativePlaybackHandler: 🔧 Error stopping player: " + e.getMessage());
                }
                
                // The stop() above is NOT reliable on its own: createBackgroundPlayer calls
                // player.setup(config), which builds the ExoPlayer asynchronously on a JWPlayer
                // internal thread. When a UI player replaces us within the same main-thread frame
                // (Android Auto selection -> app opens its own player, ~80ms), stop() lands before
                // that ExoPlayer exists, so it does nothing — and the player then STARTS after
                // being retired, with every reference to it already nulled. That is the "ghost"
                // stream: audible, uncontrollable, and only killed by force-stopping the app.
                //
                // So keep this handler subscribed and remember the instance. The first event it
                // emits after retirement (see onReady / onPlay) means its setup finally completed,
                // and retireLateBackgroundPlayer() stops and unsubscribes it then. Event-driven on
                // purpose: no polling, no timers.
                retiredBackgroundPlayer = backgroundPlayer;
                backgroundPlayer = null;
            }
            
            if (mediaSessionHelper != null) {
                JWLog.d(TAG, "🎵 JWPlayerNativePlaybackHandler: Releasing orphaned media session helper");
                try {
                    if (transfer) {
                        mediaSessionHelper.detachForTransfer();
                    } else {
                        mediaSessionHelper.cleanup();
                    }
                    JWLog.d(TAG, "🎵 JWPlayerNativePlaybackHandler: Media session helper release completed");
                } catch (Exception e) {
                    JWLog.w(TAG, "🎵 JWPlayerNativePlaybackHandler: Error releasing media session helper: " + e.getMessage());
                }
                mediaSessionHelper = null;
            }
            
            if (serviceMediaApi != null) {
                // Clean up service media api
                serviceMediaApi = null;
            }
            
            if (backgroundPlayerView != null) {
                // Clean up player view
                backgroundPlayerView = null;
            }
            
            if (notificationHelper != null) {
                notificationHelper = null;
            }
            
            // Mark lifecycle as stopped on main thread
            mainHandler.post(() -> {
                if (lifecycleRegistry.getCurrentState().isAtLeast(Lifecycle.State.STARTED)) {
                    lifecycleRegistry.markState(Lifecycle.State.CREATED);
                }
            });
            
            JWLog.d(TAG, "🎵 JWPlayerNativePlaybackHandler: Background player cleanup completed");
            
        } catch (Exception e) {
            JWLog.e(TAG, "🎵 JWPlayerNativePlaybackHandler: Error during background player cleanup", e);
        }
    }
    
    /**
     * Request audio focus for background playback
     * Following the same pattern as RNJWPlayerView
     */
    private boolean requestAudioFocus() {
        JWLog.d(TAG, "📱 JAVA: requestAudioFocus called - current hasAudioFocus: " + hasAudioFocus);

        if (audioManager == null) {
            audioManager = (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
        }   

        if (audioManager == null) {
            JWLog.w(TAG, "📱 JAVA: AudioManager is null, cannot request audio focus");
            return false;
        }
        
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            if (hasAudioFocus) {
                JWLog.d(TAG, "📱 JAVA: Audio focus already granted");
                return true;
            }

            JWLog.d(TAG, "📱 JAVA: Requesting audio focus for API 26+");
            
            AudioAttributes playbackAttributes = new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build();
                    
            focusRequest = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                    .setAudioAttributes(playbackAttributes)
                    .setAcceptsDelayedFocusGain(true)
                    .setOnAudioFocusChangeListener(this)
                    .build();

            int res = audioManager.requestAudioFocus(focusRequest);
            synchronized (focusLock) {
                if (res == AudioManager.AUDIOFOCUS_REQUEST_FAILED) {
                    JWLog.w(TAG, "📱 JAVA: Audio focus request failed");
                    playbackNowAuthorized = false;
                    return false;
                } else if (res == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
                    JWLog.d(TAG, "📱 JAVA: Audio focus granted");
                    playbackNowAuthorized = true;
                    hasAudioFocus = true;
                    return true;
                } else if (res == AudioManager.AUDIOFOCUS_REQUEST_DELAYED) {
                    JWLog.d(TAG, "📱 JAVA: Audio focus delayed");
                    playbackDelayed = true;
                    playbackNowAuthorized = false;
                    return false;
                }
            }
        } else {
            // For older Android versions, use deprecated API
            JWLog.d(TAG, "📱 JAVA: Requesting audio focus for API < 26");
            int res = audioManager.requestAudioFocus(this, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN);
            JWLog.d(TAG, "📱 JAVA: Audio focus request result: " + res);
            if (res == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
                hasAudioFocus = true;
                playbackNowAuthorized = true;
                JWLog.d(TAG, "📱 JAVA: Audio focus granted for older API");
                return true;
            }
        }
        
        JWLog.w(TAG, "📱 JAVA: Audio focus request failed or not handled");
        return false;
    }
    
    /**
     * Release audio focus
     */
    private void releaseAudioFocus() {
        JWLog.d(TAG, "releaseAudioFocus()");
        if (audioManager != null && hasAudioFocus) {
            JWLog.d(TAG, "🎵 JWPlayerNativePlaybackHandler: Releasing audio focus");
            
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && focusRequest != null) {
                audioManager.abandonAudioFocusRequest(focusRequest);
            } else {
                audioManager.abandonAudioFocus(this);
            }
            
            hasAudioFocus = false;
            playbackNowAuthorized = false;
        }
    }
    
    /**
     * Audio focus change listener
     */
    @Override
    public void onAudioFocusChange(int focusChange) {
        JWLog.d(TAG, "📱 JAVA: onAudioFocusChange called with focusChange: " + focusChange);
        
        switch (focusChange) {
            case AudioManager.AUDIOFOCUS_GAIN:
                JWLog.d(TAG, "📱 JAVA: Audio focus gained");
                synchronized (focusLock) {
                    playbackNowAuthorized = true;
                    hasAudioFocus = true;
                    if (playbackDelayed) {
                        playbackDelayed = false;
                        if (backgroundPlayer != null) {
                            JWLog.d(TAG, "📱 JAVA: Resuming delayed playback");
                            backgroundPlayer.play();
                        }
                    }
                }
                break;
                
            case AudioManager.AUDIOFOCUS_LOSS:
                JWLog.d(TAG, "📱 JAVA: Audio focus lost");
                synchronized (focusLock) {
                    playbackNowAuthorized = false;
                    hasAudioFocus = false;
                    if (backgroundPlayer != null) {
                        JWLog.d(TAG, "📱 JAVA: Pausing player due to audio focus loss");
                        backgroundPlayer.pause();
                    }
                }
                break;
                
            case AudioManager.AUDIOFOCUS_LOSS_TRANSIENT:
                JWLog.d(TAG, "📱 JAVA: Audio focus lost (transient)");
                synchronized (focusLock) {
                    playbackNowAuthorized = false;
                    if (backgroundPlayer != null) {
                        JWLog.d(TAG, "📱 JAVA: Pausing player due to transient focus loss");
                        backgroundPlayer.pause();
                    }
                }
                break;
                
            case AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK:
                JWLog.d(TAG, "📱 JAVA: Audio focus lost (can duck)");
                // Could implement ducking here, for now just continue playing
                break;
        }
    }
    
    /**
     * Stops a background player that was retired while its setup() was still running.
     *
     * cleanupBackgroundPlayer cannot rely on stop(): setup() builds the ExoPlayer on a JWPlayer
     * internal thread, so a player retired within ~80ms of creation (Android Auto selection
     * followed by the app opening its own player) ignores that stop and begins playing after the
     * fact, unreachable and audible until the process dies. This runs on the first event such a
     * player emits — proof that its setup completed — and shuts it down for good.
     *
     * Safe to call from any player event: it acts only when a retired instance exists, and never
     * touches the live backgroundPlayer.
     */
    private boolean retireLateBackgroundPlayer(String event) {
        JWPlayer retired = retiredBackgroundPlayer;
        if (retired == null) return false;
        retiredBackgroundPlayer = null;

        JWLog.w(TAG, "📱 JAVA: retire-late-background-player event=" + event
                + " state=" + safePlayerState(retired));
        try {
            retired.stop();
        } catch (Exception e) {
            JWLog.w(TAG, "📱 JAVA: retire-late-background-player stop failed: " + e.getMessage());
        }
        try {
            retired.removeListeners(this);
        } catch (Exception e) {
            JWLog.w(TAG, "📱 JAVA: retire-late-background-player removeListeners failed: " + e.getMessage());
        }
        // The retired player held audio focus for a stream nobody can control any more.
        releaseAudioFocus();
        return true;
    }

    private String safePlayerState(JWPlayer player) {
        try {
            return String.valueOf(player.getState());
        } catch (Exception e) {
            return "unknown";
        }
    }

    // JWPlayer Event Listeners - Enhanced for actual background playback
    @Override
    public void onReady(ReadyEvent readyEvent) {
        // A retired player reaching ready means its deferred setup just finished; stop it before
        // it can autostart. Intentionally does not return early: when a NEW background player is
        // the one reporting ready, its own handling below must still run.
        retireLateBackgroundPlayer("onReady");

        JWLog.d(TAG, "📱 JAVA: 🎵 onReady event - Background player is ready for playback");
        JWLog.d(TAG, "📱 JAVA: 🎵 onReady - Thread: " + Thread.currentThread().getName());
        JWLog.d(TAG, "📱 JAVA: 🎵 onReady - Timestamp: " + System.currentTimeMillis());
        
        if (backgroundPlayer != null && playbackNowAuthorized && hasAudioFocus) {
            JWLog.d(TAG, "📱 JAVA: 🎵 Player ready and authorized, should start playing automatically");
        } else {
            JWLog.d(TAG, "📱 JAVA: 🎵 Player ready but waiting - authorized: " + playbackNowAuthorized + ", hasAudioFocus: " + hasAudioFocus);
        }
    }
    
    @Override
    public void onPlay(PlayEvent playEvent) {
        // Backstop for the retirement race in case a retired player starts without us having seen
        // its onReady (see retireLateBackgroundPlayer). If that retirement is what this event came
        // from — no live background player exists — stop here: the state below describes real
        // background playback and must not be set for a player we just shut down.
        if (retireLateBackgroundPlayer("onPlay") && backgroundPlayer == null) {
            return;
        }

        JWLog.d(TAG, "📱 JAVA: ✅ onPlay event - Background playback started successfully!");

        if ((!hasStartedPlayback || networkStoppedForRecovery) && shouldBlockPlayForNetwork("onPlay")) {
            publishBackgroundPausedForNetwork("onPlay");
            return;
        }
        
        // RNJWMediaSessionHelper will handle MediaSession state updates
        isPlaying = true;
        pausedByUser = false;
        hasStartedPlayback = true; // mark first successful start
        autostartAttempts = 0; // reset attempts
        networkStoppedForRecovery = false;
        pendingResumeAfterNetworkRecovery = false;
        backgroundRecoveryInProgress = false;
        backgroundRecoveryReloadAttempts = 0;
        rememberBackgroundPosition("onPlay");
        startPositionUpdates();
    }
    
    @Override
    public void onPause(PauseEvent pauseEvent) {
        JWLog.d(TAG, "📱 JAVA: ⏸️ onPause event - Background playback paused");
        
        // RNJWMediaSessionHelper will handle MediaSession state updates
        isPlaying = false;
        rememberBackgroundPosition("onPause");
        // keep position updates running for scrub accuracy
        startPositionUpdates();
    }
    
    @Override
    public void onError(ErrorEvent errorEvent) {
        JWLog.e(TAG, "📱 JAVA: ❌ onError event - Background playback error: " + errorEvent.getMessage());
        if (currentMediaRequiresNetwork && !isNetworkAvailable()) {
            publishBackgroundPausedForNetwork("onError");
            stopPositionUpdates();
            return;
        }
        
        // Clear pending media on error
        playingInfoManager.clearPlayingInfo();
        
        // Cleanup background player on error
        cleanupBackgroundPlayer(false);
    }
    
    @Override
    public void onComplete(CompleteEvent completeEvent) {
        JWLog.d(TAG, "📱 JAVA: ✅ onComplete event - Background playback completed");
        isPlaying = false;
        rememberBackgroundPosition("onComplete");
        stopPositionUpdates();
        completionPending = true;
        completionPendingGeneration = currentMediaGeneration;
        final long expectedGeneration = currentMediaGeneration;
        mainHandler.postDelayed(
                () -> finishCompletionIfStillPending(expectedGeneration, "outcome-timeout"),
                COMPLETION_OUTCOME_TIMEOUT_MS);
    }

    /** Called from JS after completion navigation decides whether a successor was selected. */
    public synchronized void resolveCompletion(long completionSeq, String outcome) {
        if ("failed".equals(outcome)) {
            JWLog.w(TAG, "Completion navigation failed; retaining owner for retry window"
                    + " seq=" + completionSeq + " generation=" + completionPendingGeneration);
            return;
        }
        if (completionSeq <= lastResolvedCompletionSeq) {
            JWLog.d(TAG, "Ignoring stale completion outcome seq=" + completionSeq);
            return;
        }
        lastResolvedCompletionSeq = completionSeq;
        JWLog.d(TAG, "resolveCompletion seq=" + completionSeq + " outcome=" + outcome
                + " pendingGeneration=" + completionPendingGeneration
                + " currentGeneration=" + currentMediaGeneration);

        if ("next-selected".equals(outcome)) {
            completionPending = false;
            completionPendingGeneration = 0L;
            return;
        }
        if ("no-next".equals(outcome)) {
            finishCompletionIfStillPending(completionPendingGeneration, "no-next");
        }
        // "failed" intentionally remains pending for a bounded retry window.
    }

    private void finishCompletionIfStillPending(long expectedGeneration, String reason) {
        synchronized (this) {
            if (!completionPending
                    || completionPendingGeneration != expectedGeneration
                    || currentMediaGeneration != expectedGeneration) {
                return;
            }
            completionPending = false;
            completionPendingGeneration = 0L;
        }
        JWLog.d(TAG, "Completing terminal headless cleanup generation=" + expectedGeneration
                + " reason=" + reason);
        playingInfoManager.clearPlayingInfo();
        cleanupBackgroundPlayer(false);
    }
    
    /**
     * Update MediaSession metadata for now playing display
     */
    private void updateMediaSessionMetadata(String title, String subtitle, String iconUrl, Map<String, Object> post) {
        JWLog.d(TAG, "updateMediaSessionMetadata(title=" + JWLog.safe(title) + ", subtitle=" + JWLog.safe(subtitle) + ")");
        // Resolved per call, never cached in a field: media-browser may release and
        // recreate the shared session, and a stale reference publishes into a dead one.
        final MediaSessionCompat sharedMediaSession = RNJWSharedMediaSession.get(this.context);
        if (sharedMediaSession == null) {
            return;
        }
        
        try {
            if ((iconUrl == null || iconUrl.isEmpty()) && post != null) {
                iconUrl = resolveImageUrl(post);
            } else if (iconUrl != null) {
                iconUrl = normalizeArtworkValue(iconUrl);
            }

            MediaMetadataCompat.Builder metadataBuilder = new MediaMetadataCompat.Builder()
                .putString(MediaMetadataCompat.METADATA_KEY_TITLE, title != null ? title : "Unknown Title")
                .putString(MediaMetadataCompat.METADATA_KEY_ARTIST, subtitle != null ? subtitle : "Unknown Artist");
            
            // Add media ID if available
            if (post != null && post.containsKey("mediaId")) {
                metadataBuilder.putString(MediaMetadataCompat.METADATA_KEY_MEDIA_ID, (String) post.get("mediaId"));
            }
            
            // Add duration if available
            if (post != null && post.containsKey("duration")) {
                Object durationObj = post.get("duration");
                if (durationObj instanceof Number) {
                    long durationMs = (long) (((Number) durationObj).doubleValue() * 1000);
                    metadataBuilder.putLong(MediaMetadataCompat.METADATA_KEY_DURATION, durationMs);
                }
            }
            
            // Add artwork if available
            if (iconUrl != null && !iconUrl.isEmpty()) {
                metadataBuilder.putString(MediaMetadataCompat.METADATA_KEY_ALBUM_ART_URI, iconUrl);
                metadataBuilder.putString(MediaMetadataCompat.METADATA_KEY_DISPLAY_ICON_URI, iconUrl);
            }
            
            // Update the MediaSession with new metadata
            sharedMediaSession.setMetadata(metadataBuilder.build());
            
            // Set initial playback state with position from timepoint
            long positionMs = 0;
            if (post != null && post.containsKey("timepoint")) {
                Object timepointObj = post.get("timepoint");
                if (timepointObj instanceof Number) {
                    positionMs = (long) (((Number) timepointObj).doubleValue() * 1000); // Convert seconds to milliseconds
                }
            }
            
            PlaybackStateCompat.Builder builder = new PlaybackStateCompat.Builder()
                .setState(PlaybackStateCompat.STATE_STOPPED, positionMs, 1.0f)
                .setActions(PlaybackStateCompat.ACTION_PLAY | 
                           PlaybackStateCompat.ACTION_PAUSE | 
                           PlaybackStateCompat.ACTION_STOP |
                           PlaybackStateCompat.ACTION_SEEK_TO |
                           PlaybackStateCompat.ACTION_SKIP_TO_NEXT |
                           PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS);
            // Preserve custom actions (e.g. Android Auto speed button)
            try {
                PlaybackStateCompat existing = sharedMediaSession.getController().getPlaybackState();
                if (existing != null) {
                    for (PlaybackStateCompat.CustomAction ca : existing.getCustomActions()) {
                        builder.addCustomAction(ca);
                    }
                }
            } catch (Exception ignored) {}
            { PlaybackStateCompat outgoingState = builder.build(); logHandlerStateWrite(sharedMediaSession, outgoingState); sharedMediaSession.setPlaybackState(outgoingState); }
        } catch (Exception e) {
            JWLog.e(TAG, "Error updating MediaSession metadata", e);
        }
    }
    
    /**
     * Emit stop event to React Native to stop any UI players
     */
    private void emitStopEventToReactNative() {
        JWLog.d(TAG, "emitStopEventToReactNative()");
        try {
            ReactContext reactContext = getReactContext();
            if (reactContext != null) {
                WritableMap eventData = Arguments.createMap();
                eventData.putString("action", "stop_ui_player");
                eventData.putString("reason", "background_playback_starting");
                
                reactContext.getJSModule(DeviceEventManagerModule.RCTDeviceEventEmitter.class)
                    .emit("onStopUIPlayer", eventData);
                    
                JWLog.d(TAG, "📱 JAVA: Emitted stop UI player event");
            }
        } catch (Exception e) {
            JWLog.e(TAG, "Error emitting stop UI player event", e);
        }
    }

    private void emitActiveHeadlessPlaybackAvailable(String reason) {
        JWLog.d(TAG, "emitActiveHeadlessPlaybackAvailable(reason=" + reason + ")");
        try {
            ReactContext reactContext = getReactContext();
            if (reactContext != null) {
                WritableMap eventData = Arguments.createMap();
                eventData.putString("reason", reason);

                reactContext.getJSModule(DeviceEventManagerModule.RCTDeviceEventEmitter.class)
                    .emit(HEADLESS_PLAYBACK_AVAILABLE_EVENT, eventData);
            }
        } catch (Exception e) {
            JWLog.e(TAG, "Error emitting active headless playback event", e);
        }
    }
    
    /**
     * Fallback: dispatch media selection to React Native to let app-side loaders resolve playback
     */
    private void dispatchMediaItemToReactNative(String mediaId) {
        if (mediaId == null || mediaId.isEmpty()) {
            JWLog.w(TAG, "dispatchMediaItemToReactNative: skipped due to empty mediaId");
            return;
        }

        try {
            Class<?> mediaBrowserServiceClass = Class.forName("com.mediabrowser.MediaBrowserService");
            java.lang.reflect.Method sendToReactMethod = mediaBrowserServiceClass.getMethod("sendMediaItemToReactNative", String.class);
            sendToReactMethod.invoke(null, mediaId);
            JWLog.d(TAG, "dispatchMediaItemToReactNative: forwarded mediaId=" + JWLog.safe(mediaId));
        } catch (Exception e) {
            JWLog.w(TAG, "dispatchMediaItemToReactNative failed: " + e.getMessage());
        }
    }

    /** Post fields {@link #resolvePlaybackUrl} plays from. */
    private static final String[] PLAYBACK_SOURCE_KEYS =
            {"localFileUrl", "hls_url", "s3Url", "playerSources", "mediaId"};

    /**
     * The car's copy of a list item ({@code carPost}, from the selection's extras), with the
     * playback address taken from the app's own copy of the same item when the car's has none.
     *
     * Android Auto keeps showing a list it loaded earlier, and a list loaded before sign-in
     * finished carries no playback address, while the media browser's item store already holds
     * the app's newer copy of the same item (the copy the app's JS also receives for the
     * selection). Without an address nothing loads the selection, and the car shows the new title
     * while the previous item keeps playing. Only the address fields are taken; title, position
     * and the rest stay the car's.
     */
    private Map<String, Object> withAppPlaybackSource(String mediaId, Map<String, Object> carPost) {
        if (carPost == null || resolvePlaybackUrl(carPost) != null) return carPost;
        Map<String, Object> appPost = appCopyOfListItem(mediaId);
        if (appPost == null || resolvePlaybackUrl(appPost) == null) return carPost;
        Map<String, Object> merged = new HashMap<>(carPost);
        for (String key : PLAYBACK_SOURCE_KEYS) {
            if (appPost.containsKey(key)) merged.put(key, appPost.get(key));
        }
        JWLog.d(TAG, "withAppPlaybackSource: car copy of mediaId=" + JWLog.safe(mediaId)
                + " has no playback URL; using the app's copy");
        return merged;
    }

    /** The app's copy of a car list item from the media browser's item store, or null. */
    private Map<String, Object> appCopyOfListItem(String mediaId) {
        if (mediaId == null) return null;
        try {
            Class<?> storeClass = Class.forName("com.mediabrowser.MediaItemsStore");
            Object store = storeClass.getMethod("getInstance").invoke(null);
            Object item = storeClass.getMethod("getMediaItemById", String.class).invoke(store, mediaId);
            if (!(item instanceof MediaBrowserCompat.MediaItem)) return null;
            Bundle itemExtras = ((MediaBrowserCompat.MediaItem) item).getDescription().getExtras();
            Object info = itemExtras != null ? itemExtras.get("info") : null;
            if (!(info instanceof String)) return null;
            Type type = new TypeToken<Map<String, Object>>(){}.getType();
            return gson.fromJson((String) info, type);
        } catch (Exception e) {
            JWLog.w(TAG, "appCopyOfListItem(mediaId=" + JWLog.safe(mediaId) + ") failed: " + e.getMessage());
            return null;
        }
    }

    /**
     * Forgets {@code mediaId} in both duplicate-selection filters when nothing was loaded for it
     * and the app is not in front. A car list item can carry no playback URL. While the app is
     * not in front (PiP, locked phone) React does not open it, so the app fetches the full post
     * and asks for the same item again (carSelection.ts in the vehicle package); both filters
     * must let that retry through. In front, React opens the item itself and the filters keep
     * dropping a duplicate tap.
     */
    private void forgetUnloadedSelection(String mediaId) {
        if (mediaId == null || isReactHostResumed()) return;
        if (mediaId.equals(lastHeadlessSelectionMediaId)) {
            lastHeadlessSelectionMediaId = null;
            lastHeadlessSelectionAtMs = 0L;
        }
        RNJWMediaSessionHelper.clearSelectionDedupe(mediaId);
    }

    /** True when React's host Activity is resumed: the state React Native reports as AppState 'active'. */
    private boolean isReactHostResumed() {
        try {
            ReactContext reactContext = getReactContext();
            return reactContext != null
                    && reactContext.getLifecycleState() == LifecycleState.RESUMED;
        } catch (Exception e) {
            return false;
        }
    }

    private void fallbackToReactNative(String mediaId, JWPlayer uiPlayer) {
        JWLog.d(TAG, "fallbackToReactNative(mediaId=" + JWLog.safe(mediaId) + ")");
        forgetUnloadedSelection(mediaId);
        if (uiPlayer != null) {
            try { uiPlayer.pause(); } catch (Exception ignored) {}
            try { uiPlayer.stop(); } catch (Exception ignored) {}
        }
        emitStopEventToReactNative();
        dispatchMediaItemToReactNative(mediaId);
    }

    /**
     * Helper method to get ReactContext using multiple approaches
     */
    private ReactContext getReactContext() {
        JWLog.d(TAG, "getReactContext()");
        ReactContext reactContext = null;
        
        // Approach 1: Try getting from MediaItemsStore (MediaBrowser context)
        try {
            Class<?> mediaItemsStoreClass = Class.forName("com.mediabrowser.MediaItemsStore");
            Object instance = mediaItemsStoreClass.getMethod("getInstance").invoke(null);
            reactContext = (ReactContext) mediaItemsStoreClass.getMethod("getReactApplicationContext").invoke(instance);
        } catch (Exception e) {
            // Ignore - try next approach
        }
        
        // Approach 2: Try getting from application context if first approach failed
        if (reactContext == null) {
            Context appContext = context.getApplicationContext();
            if (appContext instanceof ReactApplication) {
                ReactApplication reactApp = (ReactApplication) appContext;
                ReactNativeHost reactHost = reactApp.getReactNativeHost();
                if (reactHost != null) {
                    ReactInstanceManager reactInstanceManager = reactHost.getReactInstanceManager();
                    if (reactInstanceManager != null) {
                        reactContext = reactInstanceManager.getCurrentReactContext();
                    }
                }
            }
        }
        
        return reactContext;
    }
    
    // LifecycleOwner implementation for JWPlayer
    @Override
    public Lifecycle getLifecycle() {
        return lifecycleRegistry;
    }

    private void scheduleAlbumArtFetch(String imageUrl) {
        JWLog.d(TAG, "scheduleAlbumArtFetch(url=" + JWLog.safe(imageUrl) + ")");
        artworkExecutor.submit(() -> {
            try {
                JWLog.d(TAG, "ARTWORK_DEBUG: fetching album art " + imageUrl);
                InputStream in = new URL(imageUrl).openStream();
                Bitmap bmp = BitmapFactory.decodeStream(in);
                if (bmp != null) {
                    mainHandler.post(() -> {
                        try {
                            // Resolved here, on the main thread, rather than when the fetch was
                            // scheduled: the download can outlive a session release/recreate.
                            MediaSessionCompat session = RNJWSharedMediaSession.get(this.context);
                            if (session == null) {
                                JWLog.w(TAG, "ARTWORK_DEBUG: no media session, skipping album art");
                                return;
                            }
                            MediaMetadataCompat current = session.getController().getMetadata();
                            MediaMetadataCompat.Builder builder = new MediaMetadataCompat.Builder(current);
                            builder.putBitmap(MediaMetadataCompat.METADATA_KEY_ALBUM_ART, bmp);
                            builder.putBitmap(MediaMetadataCompat.METADATA_KEY_DISPLAY_ICON, bmp);
                            session.setMetadata(builder.build());
                            JWLog.d(TAG, "ARTWORK_DEBUG: album art applied to session");
                        } catch (Exception e) {
                            JWLog.w(TAG, "ARTWORK_DEBUG: failed applying bitmap: " + e.getMessage());
                        }
                    });
                }
            } catch (Exception e) {
                JWLog.w(TAG, "ARTWORK_DEBUG: fetch failed: " + e.getMessage());
            }
        });
    }

    private void attemptAutostart(String phase) {
        JWLog.d(TAG, "attemptAutostart(phase=" + phase + ")");
        if (!autoStartEnabled) return;
        if (backgroundPlayer == null) return;
        if (hasStartedPlayback) return; // already started
        if (!(playbackNowAuthorized && hasAudioFocus)) {
            JWLog.d(TAG, "\ud83d\udcf1 JAVA: Autostart phase " + phase + " skipped (not authorized yet)");
            return;
        }
        autostartAttempts++;
        try {
            JWLog.d(TAG, "\ud83d\udcf1 JAVA: Autostart " + phase + " attempt #" + autostartAttempts);
            backgroundPlayer.play();
        } catch (Exception e) {
            JWLog.w(TAG, "Autostart play() failed in phase " + phase + ": " + e.getMessage());
        }
    }

    private void scheduleAutostartRetry(String nextPhase, long delayMs) {
        JWLog.d(TAG, "scheduleAutostartRetry(nextPhase=" + nextPhase + ", delayMs=" + delayMs + ")");
        if (!autoStartEnabled) return;
        if (hasStartedPlayback) return;
        mainHandler.postDelayed(() -> attemptAutostart(nextPhase), delayMs);
    }

    private void startAutostartChain() {
        JWLog.d(TAG, "startAutostartChain()");
        attemptAutostart("initial");
        scheduleAutostartRetry("second", 400);
        scheduleAutostartRetry("third", 1200);
    }
}
