package com.carup.car.media;

import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.media.AudioAttributes;
import android.media.MediaMetadata;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.os.IBinder;
import android.os.SystemClock;
import android.util.Log;
import android.view.KeyEvent;

import com.carup.car.cluster.FawClusterKeyController;
import com.carup.car.hs5.Hs5SessionState;

/**
 * Platform MediaSession service matching reference implementation CarPlayMediaSessionService behavior:
 * exposes CarPlay NowPlaying metadata/artwork & routes system/wheel media controls into iAP2/HID.
 */
public final class CarPlayMediaSessionService extends Service {

    private static final String TAG = "CARUP-MEDIASESS";
    private static volatile CarPlayMediaSessionService instance;

    private static volatile String lastTitle = "";
    private static volatile String lastArtist = "";
    private static volatile String lastAlbum = "";
    private static volatile boolean lastPlaying = false;
    private static volatile Bitmap lastArtwork;
    private static volatile long lastDurationMs = -1L;
    private static volatile long lastElapsedMs = -1L;

    private MediaSession session;

    public static void start(Context context) {
        if (context == null) return;
        Context app = context.getApplicationContext();
        try {
            app.startService(new Intent(app, CarPlayMediaSessionService.class));
        } catch (Throwable t) {
            Log.w(TAG, "start CarPlayMediaSessionService failed: " + t.getClass().getSimpleName());
        }
    }

    public static void stop(Context context) {
        if (context == null) return;
        Context app = context.getApplicationContext();
        lastTitle = "";
        lastArtist = "";
        lastAlbum = "";
        lastPlaying = false;
        lastArtwork = null;
        lastDurationMs = -1L;
        lastElapsedMs = -1L;
        try {
            app.stopService(new Intent(app, CarPlayMediaSessionService.class));
        } catch (Throwable ignored) {
        }
    }

    public static void updateNowPlaying(
            String title,
            String artist,
            String album,
            boolean playing,
            Bitmap artwork,
            long durationMs,
            long elapsedMs) {
        lastTitle = title != null ? title : "";
        lastArtist = artist != null ? artist : "";
        lastAlbum = album != null ? album : "";
        lastPlaying = playing;
        if (artwork != null || lastTitle.isEmpty()) {
            lastArtwork = artwork;
        }
        lastDurationMs = durationMs;
        lastElapsedMs = elapsedMs;
        CarPlayMediaSessionService svc = instance;
        if (svc != null) {
            svc.publishState();
        }
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
        try {
            MediaSession ms = new MediaSession(this, "CarUpCarPlay");
            ms.setFlags(MediaSession.FLAG_HANDLES_MEDIA_BUTTONS
                    | MediaSession.FLAG_HANDLES_TRANSPORT_CONTROLS);
            ms.setPlaybackToLocal(new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build());
            ms.setCallback(new MediaSession.Callback() {
                @Override
                public void onPlay() {
                    Hs5SessionState.dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_PLAY);
                }

                @Override
                public void onPause() {
                    Hs5SessionState.dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_PAUSE);
                }

                @Override
                public void onSkipToNext() {
                    if (!FawClusterKeyController.shouldSuppressSecondaryTrackKey(KeyEvent.KEYCODE_MEDIA_NEXT)) {
                        Hs5SessionState.dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_NEXT);
                    }
                }

                @Override
                public void onSkipToPrevious() {
                    if (!FawClusterKeyController.shouldSuppressSecondaryTrackKey(KeyEvent.KEYCODE_MEDIA_PREVIOUS)) {
                        Hs5SessionState.dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_PREVIOUS);
                    }
                }

                @Override
                public void onStop() {
                    Hs5SessionState.dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_STOP);
                }

                @Override
                public boolean onMediaButtonEvent(Intent mediaButtonIntent) {
                    if (mediaButtonIntent != null) {
                        KeyEvent ke = mediaButtonIntent.getParcelableExtra(Intent.EXTRA_KEY_EVENT);
                        if (ke != null && ke.getAction() == KeyEvent.ACTION_DOWN) {
                            if (!FawClusterKeyController.shouldSuppressSecondaryTrackKey(ke.getKeyCode())) {
                                Hs5SessionState.dispatchMediaKey(ke.getKeyCode());
                            }
                            return true;
                        }
                    }
                    return super.onMediaButtonEvent(mediaButtonIntent);
                }
            });
            ms.setActive(true);
            session = ms;
            publishState();
            Log.i(TAG, "CarPlayMediaSessionService started");
        } catch (Throwable t) {
            Log.w(TAG, "MediaSession init failed: " + t.getClass().getSimpleName());
        }
    }

    @Override
    public void onDestroy() {
        if (instance == this) {
            instance = null;
        }
        MediaSession ms = session;
        session = null;
        if (ms != null) {
            try {
                ms.setActive(false);
                ms.release();
            } catch (Throwable ignored) {
            }
        }
        super.onDestroy();
    }

    private void publishState() {
        MediaSession ms = session;
        if (ms == null) return;
        try {
            int state = lastTitle.isEmpty()
                    ? PlaybackState.STATE_NONE
                    : (lastPlaying ? PlaybackState.STATE_PLAYING : PlaybackState.STATE_PAUSED);
            long pos = lastElapsedMs >= 0L ? lastElapsedMs : 0L;
            PlaybackState ps = new PlaybackState.Builder()
                    .setActions(PlaybackState.ACTION_PLAY
                            | PlaybackState.ACTION_PAUSE
                            | PlaybackState.ACTION_PLAY_PAUSE
                            | PlaybackState.ACTION_SKIP_TO_NEXT
                            | PlaybackState.ACTION_SKIP_TO_PREVIOUS
                            | PlaybackState.ACTION_STOP)
                    .setState(state, pos, lastPlaying ? 1.0f : 0f, SystemClock.elapsedRealtime())
                    .build();
            ms.setPlaybackState(ps);

            MediaMetadata.Builder mb = new MediaMetadata.Builder()
                    .putString(MediaMetadata.METADATA_KEY_TITLE, lastTitle)
                    .putString(MediaMetadata.METADATA_KEY_ARTIST, lastArtist)
                    .putString(MediaMetadata.METADATA_KEY_ALBUM, lastAlbum);
            if (lastDurationMs > 0L) {
                mb.putLong(MediaMetadata.METADATA_KEY_DURATION, lastDurationMs);
            }
            Bitmap bmp = lastArtwork;
            if (bmp != null && !bmp.isRecycled()) {
                mb.putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, bmp);
            }
            ms.setMetadata(mb.build());
        } catch (Throwable t) {
            Log.w(TAG, "publishState failed: " + t.getClass().getSimpleName());
        }
    }
}
