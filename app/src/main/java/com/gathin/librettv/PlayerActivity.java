package com.gathin.librettv;

import android.app.Dialog;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.KeyEvent;
import android.view.View;
import android.widget.Button;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;
import androidx.media3.common.AudioAttributes;
import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.datasource.BaseDataSource;
import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.DataSourceException;
import androidx.media3.datasource.DataSpec;
import androidx.media3.datasource.DefaultHttpDataSource;
import androidx.media3.datasource.HttpDataSource;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
import androidx.media3.exoplayer.source.MediaSource;
import androidx.media3.ui.PlayerView;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.GZIPInputStream;

import javax.net.ssl.HostnameVerifier;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLSocketFactory;

/** Full-screen playback through Media3, so no WebView is involved. */
public class PlayerActivity extends AppCompatActivity {

    private static final long SAVE_EVERY_MS = 5000;
    private static final long NEXT_EPISODE_DELAY_MS = 1500;
    private static final int MAX_LIVE_RETRIES = 8;
    private static final long LIVE_RETRY_DELAY_MS = 1500;
    private static final long LIVE_STABLE_RESET_MS = 10000;
    private static final String TAG = "LibreTV";
    private static final float[] SPEED_VALUES = {0.75f, 1.0f, 1.25f, 1.5f, 2.0f};
    private static final String[] SPEED_LABELS = {"0.75x", "1.0x", "1.25x", "1.5x", "2.0x"};

    private ExoPlayer player;
    private final Handler main = new Handler(Looper.getMainLooper());

    private PlayerView playerView;
    private TextView error;
    private TextView overlay;
    private View errorBox;
    private Button retryBtn;
    private Button lineBtn;

    /** The title this playback belongs to, used to file the position under. */
    private String historyKey = "";
    private String sourceKey = "";
    private String sourceName = "";
    private String vodId = "";
    private String title = "";
    private String pic = "";
    private String year = "";
    private String type = "";
    private String remarks = "";
    private String playUrl = "";
    private String playFrom = "";
    private String episodeName = "";
    /** The address the episode was started from, so it can be played again later. */
    private String episodeUrl = "";
    /** What the player was finally handed: the playlist, or a share page resolved to one. */
    private String mediaUrl = "";
    private String referer = "";

    /** The episodes of the line being played, so the next one can start by itself. */
    private String[] episodeNames = new String[0];
    private String[] episodeUrls = new String[0];
    private int episodeIndex = -1;
    private List<Api.Line> lines;

    private long resumePosition;
    private long knownDuration;
    private boolean seeked;
    private boolean recorded;
    /** Whether this playback has already been retried through the instance. */
    private boolean triedProxy;
    private List<String> proxyBaseCandidates = Collections.emptyList();
    private int proxyBaseIndex = 0;
    private boolean playingViaProxy;
    private String currentProxyBase = "";

    private Runnable nextEpisodeTask;
    private int openSeq;
    private float playbackSpeed = 1.0f;
    private Dialog activeDialog;

    private boolean isLive;
    private String[] channelNames = new String[0];
    private String[] channelUrls = new String[0];
    private int channelIndex = -1;
    private int liveRetryCount = 0;
    private Runnable liveRetryTask;
    private final Runnable liveStableResetTask = () -> liveRetryCount = 0;

    private final Runnable hideOverlayTask = () -> {
        if (overlay == null) {
            return;
        }
        overlay.animate().cancel();
        overlay.animate().alpha(0f).setDuration(600).withEndAction(() -> {
            if (overlay != null) {
                overlay.setVisibility(View.GONE);
            }
        }).start();
    };

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_player);
        enterImmersive();

        // The process may have been rebuilt while the TV was asleep.
        AppInit.ensure(this);

        final String url = getIntent().getStringExtra("url");
        final String referer = getIntent().getStringExtra("referer");
        this.episodeUrl = url == null ? "" : url;
        this.referer = referer == null ? "" : referer;
        error = findViewById(R.id.error);
        overlay = findViewById(R.id.overlay);
        errorBox = findViewById(R.id.error_box);
        retryBtn = findViewById(R.id.retry_btn);
        lineBtn = findViewById(R.id.line_btn);
        playerView = findViewById(R.id.player);

        historyKey = extra("historyKey");
        sourceKey = extra("sourceKey");
        sourceName = extra("sourceName");
        vodId = extra("vodId");
        title = extra("title");
        pic = extra("pic");
        year = extra("year");
        type = extra("type");
        remarks = extra("remarks");
        playUrl = extra("playUrl");
        playFrom = extra("playFrom");
        episodeName = extra("episodeName");
        isLive = getIntent().getBooleanExtra("isLive", false);
        String[] chNames = getIntent().getStringArrayExtra("channelNames");
        String[] chUrls = getIntent().getStringArrayExtra("channelUrls");
        if (chNames != null && chUrls != null && chNames.length == chUrls.length) {
            channelNames = chNames;
            channelUrls = chUrls;
            int idx = getIntent().getIntExtra("channelIndex", -1);
            if (idx >= 0 && idx < channelUrls.length) {
                channelIndex = idx;
            } else if (channelUrls.length > 0 && !episodeUrl.isEmpty()) {
                for (int i = 0; i < channelUrls.length; i++) {
                    if (episodeUrl.equals(channelUrls[i])) {
                        channelIndex = i;
                        break;
                    }
                }
            }
        }
        if (isLive) {
            if (episodeUrl.isEmpty() && channelIndex >= 0 && channelIndex < channelUrls.length) {
                episodeUrl = channelUrls[channelIndex];
            }
            if (playerView != null) {
                // Keep D-pad UP/DOWN direct for channel zapping instead of popping up a VOD timeline.
                playerView.setUseController(false);
            }
        }
        resumePosition = getIntent().getLongExtra("resumePosition", 0L);
        knownDuration = getIntent().getLongExtra("durationMs", 0L);
        String[] names = getIntent().getStringArrayExtra("episodeNames");
        String[] urls = getIntent().getStringArrayExtra("episodeUrls");
        if (names != null && urls != null && names.length == urls.length) {
            episodeNames = names;
            episodeUrls = urls;
            episodeIndex = getIntent().getIntExtra("episodeIndex", -1);
        }
        lines = Api.parseLines(playUrl, playFrom);
        if (episodeUrls.length == 0 && !lines.isEmpty()) {
            resolveEpisodeList();
        }

        retryBtn.setOnClickListener(v -> retry());
        lineBtn.setOnClickListener(v -> switchLine());

        AudioAttributes audioAttrs = new AudioAttributes.Builder()
                .setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                .build();
        player = new ExoPlayer.Builder(this)
                .setAudioAttributes(audioAttrs, true)
                .build();
        playerView.setPlayer(player);
        player.addListener(new Player.Listener() {
            @Override
            public void onPlayerError(PlaybackException e) {
                onPlayFailed(e);
            }

            @Override
            public void onPlaybackStateChanged(int state) {
                Log.d(TAG, "state=" + state + " pos=" + player.getCurrentPosition() + "/" + player.getDuration());
                if (state == Player.STATE_READY) {
                    if (playingViaProxy && !currentProxyBase.isEmpty()) {
                        Server.markActiveBase(currentProxyBase);
                    }
                    if (isLive) {
                        main.removeCallbacks(liveStableResetTask);
                        main.postDelayed(liveStableResetTask, LIVE_STABLE_RESET_MS);
                    } else {
                        if (!seeked && resumePosition > 0) {
                            seeked = true;
                            player.seekTo(resumePosition);
                            showOverlay("从 " + History.formatMs(resumePosition) + " 继续播放");
                        }
                        scheduleSave();
                    }
                } else if (state == Player.STATE_ENDED) {
                    if (playingViaProxy && !currentProxyBase.isEmpty()) {
                        Server.markActiveBase(currentProxyBase);
                    }
                    if (isLive) {
                        main.removeCallbacks(liveStableResetTask);
                        handleLiveFailure(null);
                    } else {
                        saveProgress(true);
                        playNextIfAny();
                    }
                }
            }
        });

        if (episodeUrl.isEmpty()) {
            showError("没有播放地址", false);
            return;
        }
        open(episodeUrl, false);
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) {
            enterImmersive();
        }
    }

    private void enterImmersive() {
        WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
        WindowInsetsControllerCompat controller =
                WindowCompat.getInsetsController(getWindow(), getWindow().getDecorView());
        if (controller != null) {
            controller.hide(WindowInsetsCompat.Type.systemBars());
            controller.setSystemBarsBehavior(
                    WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
        }
    }

    /** Resolves a share page to its playlist, then starts playing. */
    private void open(String url, boolean viaProxy) {
        final int seq = ++openSeq;
        boolean effProxy = viaProxy || alwaysProxy();
        if (!effProxy) {
            proxyBaseIndex = 0;
            proxyBaseCandidates = Collections.emptyList();
        }
        if (isLive || Api.looksLikeMedia(url)) {
            play(url, effProxy);
            return;
        }
        // A "/share/xxxx" page: follow it to the real playlist before handing it to the player.
        showBusy("正在解析播放地址…");
        AppExecutors.network().execute(() -> {
            final String media = Api.resolveMediaUrl(url, referer);
            main.post(() -> {
                if (seq != openSeq || isFinishing() || isDestroyed() || player == null) {
                    return;
                }
                if (media == null) {
                    showError("该线路无法播放，换一条线路试试", true);
                    return;
                }
                play(media, effProxy);
            });
        });
    }

    /** A TV that cannot reach the playback CDNs at all should not wait for the first failure. */
    private boolean alwaysProxy() {
        return Server.playAlways() && !Server.cookie().isEmpty();
    }

    private void play(String media, boolean viaProxy) {
        if (player == null || isFinishing() || isDestroyed()) {
            return;
        }
        mediaUrl = media;
        playingViaProxy = viaProxy;
        currentProxyBase = "";
        Log.d(TAG, "play " + episodeName + " index=" + episodeIndex + "/" + episodeUrls.length
                + " proxy=" + viaProxy + " media=" + media);
        Map<String, String> headers = new HashMap<>();
        String target = media;
        if (viaProxy) {
            if (Server.cookie().isEmpty()) {
                showError("无法通过实例播放（未登录）", true);
                return;
            }
            if (proxyBaseCandidates.isEmpty() || proxyBaseIndex == 0) {
                proxyBaseCandidates = Server.baseCandidates();
            }
            String base = (proxyBaseIndex >= 0 && proxyBaseIndex < proxyBaseCandidates.size())
                    ? proxyBaseCandidates.get(proxyBaseIndex)
                    : Server.activeBase();
            String proxied = Server.proxyUrlForBase(base, media);
            if (proxied == null) {
                showError("无法通过实例播放（实例地址无效）", true);
                return;
            }
            currentProxyBase = base;
            target = proxied;
            headers.put("Cookie", Server.cookie());
            if (!referer.isEmpty()) {
                headers.put("Referer", referer);
            }
        } else if (!referer.isEmpty()) {
            headers.put("Referer", referer);
        }
        DataSource.Factory httpFactory;
        if (viaProxy && Server.trustCert()) {
            httpFactory = new TrustAllHttpDataSource.Factory()
                    .setUserAgent(Api.UA)
                    .setConnectTimeoutMs(15000)
                    .setReadTimeoutMs(30000)
                    .setDefaultRequestProperties(headers);
        } else {
            httpFactory = new DefaultHttpDataSource.Factory()
                    .setUserAgent(Api.UA)
                    .setAllowCrossProtocolRedirects(true)
                    .setConnectTimeoutMs(15000)
                    .setReadTimeoutMs(30000)
                    .setDefaultRequestProperties(headers);
        }
        errorBox.setVisibility(View.GONE);
        if (playerView != null) {
            playerView.requestFocus();
        }
        MediaItem.Builder item = MediaItem.fromUri(target).buildUpon();
        if (media.toLowerCase().contains(".m3u8")) {
            // The proxied address ends in "/api/proxy?url=…", so the player cannot tell from the
            // path that it is a playlist and would try to read it as a plain video file.
            item.setMimeType(MimeTypes.APPLICATION_M3U8);
        }
        String hint = buildEpisodeHint();
        if (!hint.isEmpty()) {
            showOverlay(hint);
        }
        MediaSource mediaSource = new DefaultMediaSourceFactory(httpFactory).createMediaSource(item.build());
        player.setMediaSource(mediaSource);
        player.prepare();
        player.play();
    }

    private String buildEpisodeHint() {
        if (isLive) {
            if (channelNames.length > 0 && channelIndex >= 0 && channelIndex < channelNames.length) {
                return channelNames[channelIndex] + " · " + (channelIndex + 1) + "/" + channelNames.length;
            }
            return title;
        }
        if (!title.isEmpty() && !episodeName.isEmpty()) {
            return title + " · " + episodeName;
        }
        return !title.isEmpty() ? title : episodeName;
    }

    /**
     * A stream that fails straight from the TV is tried once more through the instance: a playback
     * CDN the TV cannot reach is the common case on a home network, and the NAS can.
     */
    private void onPlayFailed(PlaybackException e) {
        if (playingViaProxy && proxyBaseIndex + 1 < proxyBaseCandidates.size()
                && !mediaUrl.isEmpty() && !Server.cookie().isEmpty()) {
            proxyBaseIndex++;
            showOverlay("实例代理地址切换重试 (" + (proxyBaseIndex + 1) + "/" + proxyBaseCandidates.size() + ")…");
            play(mediaUrl, true);
            return;
        }
        if (isLive) {
            handleLiveFailure(e);
            return;
        }
        if (!triedProxy && Server.playFallback() && !Server.cookie().isEmpty()) {
            triedProxy = true;
            proxyBaseIndex = 0;
            proxyBaseCandidates = Server.baseCandidates();
            showOverlay("直连失败，改由 NAS 代理播放…");
            // Through open() rather than play(): a share page has to be resolved again, and the
            // resolution itself then goes through the instance as well.
            open(episodeUrl, true);
            return;
        }
        showError(friendlyError(e), true);
    }

    /** Reconnects live streams with brief backoff and proxy fallback before showing an error. */
    private void handleLiveFailure(@Nullable PlaybackException e) {
        if (isFinishing() || isDestroyed() || player == null) {
            return;
        }
        main.removeCallbacks(liveStableResetTask);
        if (liveRetryCount < MAX_LIVE_RETRIES) {
            liveRetryCount++;
            boolean useProxy = alwaysProxy()
                    || (liveRetryCount >= 2 && Server.playFallback() && !Server.cookie().isEmpty());
            showOverlay("直播断流，正在重连 (" + liveRetryCount + "/" + MAX_LIVE_RETRIES + ")…");
            cancelLiveRetry();
            final String targetUrl = episodeUrl;
            liveRetryTask = () -> {
                liveRetryTask = null;
                if (isFinishing() || isDestroyed() || player == null) {
                    return;
                }
                open(targetUrl, useProxy);
            };
            main.postDelayed(liveRetryTask, LIVE_RETRY_DELAY_MS);
            return;
        }
        showError(e != null ? friendlyError(e) : "直播信号已断开，请重试或换台", true);
    }

    private void retry() {
        cancelNextEpisode();
        cancelLiveRetry();
        main.removeCallbacks(liveStableResetTask);
        liveRetryCount = 0;
        triedProxy = false;
        proxyBaseIndex = 0;
        proxyBaseCandidates = Collections.emptyList();
        playingViaProxy = false;
        currentProxyBase = "";
        seeked = false;
        open(episodeUrl, false);
    }

    /** Moves to the next play line of the same title, preserving episode and progress when possible. */
    private void switchLine() {
        if (lines == null || lines.size() < 2) {
            return;
        }
        int current = currentLineIndex();
        switchToLine((current + 1) % lines.size());
    }

    private void switchToLine(int lineIndex) {
        if (lines == null || lineIndex < 0 || lineIndex >= lines.size()) {
            return;
        }
        Api.Line next = lines.get(lineIndex);
        if (next.episodes.isEmpty()) {
            return;
        }
        cancelNextEpisode();
        main.removeCallbacks(saveTask);

        int targetIndex = -1;
        if (!episodeName.isEmpty()) {
            for (int i = 0; i < next.episodes.size(); i++) {
                if (episodeName.equals(next.episodes.get(i)[0])) {
                    targetIndex = i;
                    break;
                }
            }
        }
        if (targetIndex < 0) {
            targetIndex = Math.min(Math.max(0, episodeIndex), next.episodes.size() - 1);
        }
        long currentPos = player != null ? player.getCurrentPosition() : 0L;
        resumePosition = currentPos > 5000L ? currentPos : 0L;

        String[] ep = next.episodes.get(targetIndex);
        episodeUrl = ep[1];
        episodeName = ep[0];
        setLineEpisodes(next, targetIndex);
        knownDuration = 0;
        seeked = false;
        recorded = false;
        triedProxy = false;
        showOverlay("换到线路：" + next.label);
        open(episodeUrl, false);
    }

    private int currentLineIndex() {
        if (lines == null) {
            return -1;
        }
        for (int i = 0; i < lines.size(); i++) {
            for (String[] ep : lines.get(i).episodes) {
                if (ep[1].equals(episodeUrl)) {
                    return i;
                }
            }
        }
        return -1;
    }

    /** When an episode runs to its end the next one of the same line starts by itself. */
    private void playNextIfAny() {
        cancelNextEpisode();
        final int next = episodeIndex + 1;
        Log.d(TAG, "ended: index=" + episodeIndex + " episodes=" + episodeUrls.length);
        if (episodeIndex < 0 || next >= episodeUrls.length) {
            return;
        }
        showOverlay("即将播放：" + episodeNames[next]);
        nextEpisodeTask = () -> {
            nextEpisodeTask = null;
            if (isFinishing() || isDestroyed() || player == null) {
                return;
            }
            episodeIndex = next;
            episodeName = episodeNames[next];
            episodeUrl = episodeUrls[next];
            resumePosition = 0;
            knownDuration = 0;
            seeked = false;
            recorded = false;
            triedProxy = false;
            open(episodeUrl, false);
        };
        main.postDelayed(nextEpisodeTask, NEXT_EPISODE_DELAY_MS);
    }

    private void playEpisode(int index) {
        if (index < 0 || index >= episodeUrls.length || isFinishing() || isDestroyed() || player == null) {
            return;
        }
        cancelNextEpisode();
        main.removeCallbacks(saveTask);
        episodeIndex = index;
        episodeName = episodeNames[index];
        episodeUrl = episodeUrls[index];
        resumePosition = 0;
        knownDuration = 0;
        seeked = false;
        recorded = false;
        triedProxy = false;
        open(episodeUrl, false);
    }

    private void cancelNextEpisode() {
        if (nextEpisodeTask != null) {
            main.removeCallbacks(nextEpisodeTask);
            nextEpisodeTask = null;
        }
    }

    private void cancelLiveRetry() {
        if (liveRetryTask != null) {
            main.removeCallbacks(liveRetryTask);
            liveRetryTask = null;
        }
    }

    /** Switches to another live channel with safe wrap-around and resets retry state. */
    private void switchChannel(int nextIndex) {
        if (!isLive || channelUrls.length == 0 || isFinishing() || isDestroyed() || player == null) {
            return;
        }
        int count = channelUrls.length;
        int targetIndex = ((nextIndex % count) + count) % count;
        cancelLiveRetry();
        main.removeCallbacks(liveStableResetTask);
        liveRetryCount = 0;
        triedProxy = false;
        openSeq++;
        channelIndex = targetIndex;
        episodeUrl = channelUrls[targetIndex] == null ? "" : channelUrls[targetIndex];
        String name = (targetIndex < channelNames.length && channelNames[targetIndex] != null)
                ? channelNames[targetIndex]
                : "";
        title = name;
        episodeName = name;
        if (episodeUrl.isEmpty()) {
            showError("该频道没有播放地址", false);
            return;
        }
        open(episodeUrl, false);
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_MENU && event.getRepeatCount() == 0) {
            if (isLive) {
                showLiveMenu();
            } else {
                showPlayMenu();
            }
            return true;
        }
        if (isLive && channelUrls.length > 1
                && (errorBox == null || errorBox.getVisibility() != View.VISIBLE)) {
            if (keyCode == KeyEvent.KEYCODE_CHANNEL_UP || keyCode == KeyEvent.KEYCODE_DPAD_UP) {
                if (event.getRepeatCount() == 0) {
                    int base = channelIndex < 0 ? -1 : channelIndex;
                    switchChannel((base + 1) % channelUrls.length);
                }
                return true;
            }
            if (keyCode == KeyEvent.KEYCODE_CHANNEL_DOWN || keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                if (event.getRepeatCount() == 0) {
                    int base = channelIndex < 0 ? 1 : channelIndex;
                    switchChannel((base - 1 + channelUrls.length) % channelUrls.length);
                }
                return true;
            }
        }
        return super.onKeyDown(keyCode, event);
    }

    private void showLiveMenu() {
        if (isFinishing() || isDestroyed() || player == null) {
            return;
        }
        final List<String> labels = new ArrayList<>();
        final List<Runnable> actions = new ArrayList<>();
        if (channelUrls.length > 0) {
            int pos = channelIndex >= 0 ? channelIndex + 1 : 0;
            labels.add("频道列表（" + pos + "/" + channelUrls.length + "）");
            actions.add(this::showChannelPicker);
        }
        labels.add("重新连接当前频道");
        actions.add(this::retry);

        String menuTitle = buildEpisodeHint();
        showDialog(TvDialogs.builder(this)
                .title(menuTitle.isEmpty() ? "直播菜单" : menuTitle)
                .items(labels.toArray(new String[0]), which -> actions.get(which).run())
                .negative("关闭", null));
    }

    private void showChannelPicker() {
        if (channelUrls.length == 0) {
            return;
        }
        String[] labels = new String[channelUrls.length];
        for (int i = 0; i < channelUrls.length; i++) {
            String name = (i < channelNames.length && channelNames[i] != null && !channelNames[i].isEmpty())
                    ? channelNames[i]
                    : "频道 " + (i + 1);
            labels[i] = i == channelIndex ? "▶ " + name : name;
        }
        showDialog(TvDialogs.builder(this)
                .title("频道列表")
                .subtitle("共 " + channelUrls.length + " 个频道")
                .items(labels, channelIndex, this::switchChannel)
                .negative("取消", null));
    }

    private void showPlayMenu() {
        if (isFinishing() || isDestroyed() || player == null) {
            return;
        }
        final List<String> labels = new ArrayList<>();
        final List<Runnable> actions = new ArrayList<>();
        if (episodeUrls.length > 0) {
            labels.add("选集");
            actions.add(this::showEpisodePicker);
        }
        if (lines != null && lines.size() > 1) {
            labels.add("换线路");
            actions.add(this::showLinePicker);
        }
        labels.add("倍速选择（" + speedLabel(playbackSpeed) + "）");
        actions.add(this::showSpeedPicker);

        showDialog(TvDialogs.builder(this)
                .title(buildEpisodeHint().isEmpty() ? "播放菜单" : buildEpisodeHint())
                .items(labels.toArray(new String[0]), which -> actions.get(which).run())
                .negative("关闭", null));
    }

    private void showEpisodePicker() {
        if (episodeUrls.length == 0) {
            return;
        }
        String[] labels = new String[episodeNames.length];
        for (int i = 0; i < episodeNames.length; i++) {
            labels[i] = i == episodeIndex ? "▶ " + episodeNames[i] : episodeNames[i];
        }
        showDialog(TvDialogs.builder(this)
                .title("选集")
                .subtitle("共 " + episodeNames.length + " 集")
                .items(labels, episodeIndex, this::playEpisode)
                .negative("取消", null));
    }

    private void showLinePicker() {
        if (lines == null || lines.size() < 2) {
            return;
        }
        int current = currentLineIndex();
        String[] labels = new String[lines.size()];
        for (int i = 0; i < lines.size(); i++) {
            labels[i] = lines.get(i).label;
        }
        showDialog(TvDialogs.builder(this)
                .title("换线路")
                .items(labels, current, which -> {
                    if (which != current) {
                        switchToLine(which);
                    }
                })
                .negative("取消", null));
    }

    private void showSpeedPicker() {
        int current = 1;
        for (int i = 0; i < SPEED_VALUES.length; i++) {
            if (Math.abs(SPEED_VALUES[i] - playbackSpeed) < 0.01f) {
                current = i;
                break;
            }
        }
        showDialog(TvDialogs.builder(this)
                .title("倍速选择")
                .items(SPEED_LABELS, current, which -> {
                    playbackSpeed = SPEED_VALUES[which];
                    if (player != null) {
                        player.setPlaybackSpeed(playbackSpeed);
                    }
                    showOverlay("播放倍速：" + SPEED_LABELS[which]);
                })
                .negative("取消", null));
    }

    private String speedLabel(float speed) {
        for (int i = 0; i < SPEED_VALUES.length; i++) {
            if (Math.abs(SPEED_VALUES[i] - speed) < 0.01f) {
                return SPEED_LABELS[i];
            }
        }
        return "1.0x";
    }

    private void showDialog(TvDialogs.Builder builder) {
        dismissActiveDialog();
        final Dialog dialog = builder.create();
        dialog.setOnDismissListener(d -> {
            if (activeDialog == d) {
                activeDialog = null;
            }
        });
        activeDialog = dialog;
        dialog.show();
    }

    private void dismissActiveDialog() {
        if (activeDialog != null) {
            if (activeDialog.isShowing()) {
                activeDialog.dismiss();
            }
            activeDialog = null;
        }
    }

    /**
     * Populates {@link #episodeNames}, {@link #episodeUrls}, and {@link #episodeIndex} from
     * {@link #lines} when playback is launched without an explicit episode list (e.g. history resume).
     */
    private void resolveEpisodeList() {
        if (!episodeUrl.isEmpty() && matchEpisode(true, episodeUrl)) {
            return;
        }
        if (!episodeName.isEmpty()) {
            matchEpisode(false, episodeName);
        }
    }

    private boolean matchEpisode(boolean byUrl, String target) {
        int slot = byUrl ? 1 : 0;
        for (Api.Line line : lines) {
            for (int i = 0; i < line.episodes.size(); i++) {
                if (target.equals(line.episodes.get(i)[slot])) {
                    setLineEpisodes(line, i);
                    return true;
                }
            }
        }
        return false;
    }

    private void setLineEpisodes(Api.Line line, int index) {
        episodeNames = new String[line.episodes.size()];
        episodeUrls = new String[line.episodes.size()];
        for (int i = 0; i < line.episodes.size(); i++) {
            episodeNames[i] = line.episodes.get(i)[0];
            episodeUrls[i] = line.episodes.get(i)[1];
        }
        episodeIndex = index;
    }

    private void showBusy(String text) {
        retryBtn.setVisibility(View.GONE);
        lineBtn.setVisibility(View.GONE);
        error.setText(text);
        error.setTextColor(getColor(R.color.text));
        errorBox.setVisibility(View.VISIBLE);
    }

    private void showError(String text, boolean offerActions) {
        error.setText(text);
        error.setTextColor(getColor(R.color.bad));
        retryBtn.setVisibility(offerActions ? View.VISIBLE : View.GONE);
        lineBtn.setVisibility(offerActions && lines.size() > 1 ? View.VISIBLE : View.GONE);
        errorBox.setVisibility(View.VISIBLE);
        if (offerActions) {
            retryBtn.requestFocus();
        }
    }

    private String extra(String key) {
        String v = getIntent().getStringExtra(key);
        return v == null ? "" : v;
    }

    /** Shows a short hint about what is playing and disappears again. */
    private void showOverlay(String text) {
        if (text == null || text.isEmpty() || overlay == null) {
            return;
        }
        main.removeCallbacks(hideOverlayTask);
        overlay.animate().cancel();
        if (overlay.getVisibility() != View.VISIBLE) {
            overlay.setAlpha(0f);
            overlay.setVisibility(View.VISIBLE);
        }
        overlay.setText(text);
        overlay.animate().alpha(1f).setDuration(200).start();
        main.postDelayed(hideOverlayTask, 3200);
    }

    private void scheduleSave() {
        if (isLive) {
            return;
        }
        main.removeCallbacks(saveTask);
        main.postDelayed(saveTask, SAVE_EVERY_MS);
    }

    private final Runnable saveTask = new Runnable() {
        @Override
        public void run() {
            saveProgress(false);
            if (player != null && player.isPlaying()) {
                scheduleSave();
            }
        }
    };

    /**
     * Files how far the title was watched. {@code ended} means the last episode ran to its end,
     * so the title is offered as a fresh start instead of a resume.
     */
    private void saveProgress(boolean ended) {
        if (isLive || player == null || historyKey.isEmpty() || (recorded && ended)) {
            return;
        }
        if (!ended && resumePosition > 0 && !seeked) {
            // Still buffering/resolving before seeking to the resume position: keep existing progress intact.
            return;
        }
        long pos = player.getCurrentPosition();
        long dur = player.getDuration();
        if (dur <= 0) {
            dur = knownDuration;
        }
        if (ended) {
            pos = 0;
        }
        Log.d(TAG, "save ended=" + ended + " pos=" + pos + "/" + dur + " episode=" + episodeName);
        if (!ended && !History.worthKeeping(pos)) {
            return;
        }
        History.Entry e = new History.Entry();
        e.key = historyKey;
        e.sourceKey = sourceKey;
        e.sourceName = sourceName;
        e.id = vodId;
        e.name = title;
        e.pic = pic;
        e.year = year;
        e.type = type;
        e.remarks = remarks;
        e.playUrl = playUrl;
        e.playFrom = playFrom;
        e.episodeName = episodeName;
        e.episodeUrl = episodeUrl;
        e.referer = referer;
        e.positionMs = pos;
        e.durationMs = dur;
        e.finished = ended;
        History.record(this, e);
        if (ended) {
            recorded = true;
        }
    }

    private String friendlyError(PlaybackException e) {
        switch (e.errorCode) {
            case PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED:
            case PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT:
                return "播放失败：网络连接不上";
            case PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS:
                return "播放失败：服务器拒绝了访问（换一条线路试试）";
            case PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED:
                return "播放失败：播放地址已失效（换一条线路试试）";
            case PlaybackException.ERROR_CODE_DECODER_INIT_FAILED:
            case PlaybackException.ERROR_CODE_DECODING_FAILED:
                return "播放失败：电视不支持该视频格式";
            default:
                return "播放失败：" + (e.getErrorCodeName() == null ? e.getMessage() : e.getErrorCodeName());
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (player != null) {
            player.pause();
        }
        saveProgress(false);
    }

    @Override
    protected void onStop() {
        super.onStop();
        if (player != null) {
            player.pause();
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        cancelNextEpisode();
        cancelLiveRetry();
        main.removeCallbacks(liveStableResetTask);
        main.removeCallbacks(saveTask);
        main.removeCallbacks(hideOverlayTask);
        main.removeCallbacksAndMessages(null);
        dismissActiveDialog();
        if (player != null) {
            player.release();
            player = null;
        }
    }

    @Override
    public void onBackPressed() {
        saveProgress(false);
        if (player != null) {
            player.stop();
        }
        super.onBackPressed();
    }

    /**
     * HTTP {@link DataSource} backed by {@link HttpURLConnection} that installs
     * {@link Server#trustAllSocketFactory()} and {@link Server#trustAllHostnameVerifier()} on HTTPS
     * connections so streams proxied through a self-signed NAS instance can play.
     */
    static final class TrustAllHttpDataSource extends BaseDataSource {

        private static final int MAX_REDIRECTS = 5;

        static final class Factory implements DataSource.Factory {
            private String userAgent = Api.UA;
            private final Map<String, String> defaultHeaders = new HashMap<>();
            private int connectTimeoutMs = 15000;
            private int readTimeoutMs = 30000;

            Factory setUserAgent(String userAgent) {
                this.userAgent = userAgent;
                return this;
            }

            Factory setDefaultRequestProperties(Map<String, String> properties) {
                defaultHeaders.clear();
                if (properties != null) {
                    defaultHeaders.putAll(properties);
                }
                return this;
            }

            Factory setConnectTimeoutMs(int connectTimeoutMs) {
                this.connectTimeoutMs = connectTimeoutMs;
                return this;
            }

            Factory setReadTimeoutMs(int readTimeoutMs) {
                this.readTimeoutMs = readTimeoutMs;
                return this;
            }

            @NonNull
            @Override
            public DataSource createDataSource() {
                return new TrustAllHttpDataSource(
                        userAgent, new HashMap<>(defaultHeaders), connectTimeoutMs, readTimeoutMs);
            }
        }

        private final String userAgent;
        private final Map<String, String> defaultHeaders;
        private final int connectTimeoutMs;
        private final int readTimeoutMs;

        private HttpURLConnection connection;
        private InputStream inputStream;
        private Uri uri;
        private Map<String, List<String>> responseHeaders = Collections.emptyMap();
        private boolean opened;
        private long bytesToRead;
        private long bytesRead;

        TrustAllHttpDataSource(
                String userAgent,
                Map<String, String> defaultHeaders,
                int connectTimeoutMs,
                int readTimeoutMs) {
            super(true);
            this.userAgent = userAgent;
            this.defaultHeaders = defaultHeaders == null ? Collections.emptyMap() : defaultHeaders;
            this.connectTimeoutMs = connectTimeoutMs;
            this.readTimeoutMs = readTimeoutMs;
        }

        @Override
        public long open(@NonNull DataSpec dataSpec) throws IOException {
            uri = dataSpec.uri;
            bytesRead = 0;
            bytesToRead = 0;
            transferInitializing(dataSpec);

            HttpURLConnection conn = makeConnectionWithRedirects(dataSpec);
            connection = conn;
            uri = Uri.parse(conn.getURL().toString());
            responseHeaders = sanitizeHeaders(conn.getHeaderFields());

            int responseCode = conn.getResponseCode();
            String responseMessage = conn.getResponseMessage();
            if (responseCode < 200 || responseCode > 299) {
                byte[] errorBody = readErrorBody(conn);
                closeConnectionQuietly();
                throw new HttpDataSource.InvalidResponseCodeException(
                        responseCode, responseMessage, null, responseHeaders, dataSpec, errorBody);
            }

            boolean isCompressed = "gzip".equalsIgnoreCase(conn.getContentEncoding());
            long bytesToSkip = (responseCode == 200 && dataSpec.position != 0) ? dataSpec.position : 0;
            if (dataSpec.length != C.LENGTH_UNSET) {
                bytesToRead = dataSpec.length;
            } else if (!isCompressed) {
                long contentLength = conn.getContentLengthLong();
                bytesToRead = contentLength >= 0
                        ? Math.max(0L, contentLength - bytesToSkip)
                        : C.LENGTH_UNSET;
            } else {
                bytesToRead = C.LENGTH_UNSET;
            }

            try {
                inputStream = conn.getInputStream();
                if (isCompressed) {
                    inputStream = new GZIPInputStream(inputStream);
                }
                skipFully(inputStream, bytesToSkip, dataSpec);
            } catch (IOException e) {
                closeConnectionQuietly();
                throw HttpDataSource.HttpDataSourceException.createForIOException(
                        e, dataSpec, HttpDataSource.HttpDataSourceException.TYPE_OPEN);
            }

            opened = true;
            transferStarted(dataSpec);
            return bytesToRead;
        }

        private HttpURLConnection makeConnectionWithRedirects(DataSpec dataSpec) throws IOException {
            URL url = new URL(dataSpec.uri.toString());
            int httpMethod = dataSpec.httpMethod;
            byte[] httpBody = dataSpec.httpBody;
            boolean allowGzip = dataSpec.isFlagSet(DataSpec.FLAG_ALLOW_GZIP);

            for (int redirects = 0; redirects <= MAX_REDIRECTS; redirects++) {
                HttpURLConnection conn = openSingleConnection(
                        url,
                        httpMethod,
                        httpBody,
                        dataSpec.position,
                        dataSpec.length,
                        allowGzip,
                        dataSpec.httpRequestHeaders);
                int code = conn.getResponseCode();
                String location = conn.getHeaderField("Location");
                if (isRedirect(code) && location != null) {
                    conn.disconnect();
                    if (redirects == MAX_REDIRECTS) {
                        throw new HttpDataSource.HttpDataSourceException(
                                "Too many redirects",
                                dataSpec,
                                PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
                                HttpDataSource.HttpDataSourceException.TYPE_OPEN);
                    }
                    URL nextUrl = new URL(url, location);
                    String protocol = nextUrl.getProtocol();
                    if (!"http".equalsIgnoreCase(protocol) && !"https".equalsIgnoreCase(protocol)) {
                        throw new HttpDataSource.HttpDataSourceException(
                                "Unsupported protocol redirect: " + protocol,
                                dataSpec,
                                PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
                                HttpDataSource.HttpDataSourceException.TYPE_OPEN);
                    }
                    if ((code == 301 || code == 302 || code == 303)
                            && httpMethod == DataSpec.HTTP_METHOD_POST) {
                        httpMethod = DataSpec.HTTP_METHOD_GET;
                        httpBody = null;
                    }
                    url = nextUrl;
                    continue;
                }
                return conn;
            }
            throw new HttpDataSource.HttpDataSourceException(
                    "Too many redirects",
                    dataSpec,
                    PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
                    HttpDataSource.HttpDataSourceException.TYPE_OPEN);
        }

        private HttpURLConnection openSingleConnection(
                URL url,
                int httpMethod,
                @Nullable byte[] httpBody,
                long position,
                long length,
                boolean allowGzip,
                Map<String, String> requestHeaders) throws IOException {
            HttpURLConnection conn = (HttpURLConnection) url.openConnection();
            conn.setConnectTimeout(connectTimeoutMs);
            conn.setReadTimeout(readTimeoutMs);
            conn.setInstanceFollowRedirects(false);
            conn.setUseCaches(false);
            if (conn instanceof HttpsURLConnection) {
                HttpsURLConnection https = (HttpsURLConnection) conn;
                SSLSocketFactory sf = Server.trustAllSocketFactory();
                if (sf != null) {
                    https.setSSLSocketFactory(sf);
                }
                HostnameVerifier hv = Server.trustAllHostnameVerifier();
                if (hv != null) {
                    https.setHostnameVerifier(hv);
                }
            }

            Map<String, String> merged = new HashMap<>(defaultHeaders);
            if (requestHeaders != null) {
                merged.putAll(requestHeaders);
            }
            for (Map.Entry<String, String> entry : merged.entrySet()) {
                if (entry.getKey() != null && entry.getValue() != null) {
                    conn.setRequestProperty(entry.getKey(), entry.getValue());
                }
            }
            if (!hasHeaderIgnoreCase(merged, "User-Agent") && userAgent != null && !userAgent.isEmpty()) {
                conn.setRequestProperty("User-Agent", userAgent);
            }
            if (position != 0 || length != C.LENGTH_UNSET) {
                String range = "bytes=" + position + "-"
                        + (length != C.LENGTH_UNSET ? String.valueOf(position + length - 1) : "");
                conn.setRequestProperty("Range", range);
            }
            conn.setRequestProperty("Accept-Encoding", allowGzip ? "gzip" : "identity");
            conn.setRequestMethod(DataSpec.getStringForHttpMethod(httpMethod));
            if (httpBody != null) {
                conn.setDoOutput(true);
                conn.setFixedLengthStreamingMode(httpBody.length);
                try (OutputStream os = conn.getOutputStream()) {
                    os.write(httpBody);
                }
            } else {
                conn.connect();
            }
            return conn;
        }

        private static boolean isRedirect(int code) {
            return code == 300 || code == 301 || code == 302
                    || code == 303 || code == 307 || code == 308;
        }

        private static boolean hasHeaderIgnoreCase(Map<String, String> headers, String target) {
            for (String k : headers.keySet()) {
                if (target.equalsIgnoreCase(k)) {
                    return true;
                }
            }
            return false;
        }

        private static Map<String, List<String>> sanitizeHeaders(Map<String, List<String>> raw) {
            if (raw == null || raw.isEmpty()) {
                return Collections.emptyMap();
            }
            Map<String, List<String>> clean = new HashMap<>();
            for (Map.Entry<String, List<String>> entry : raw.entrySet()) {
                if (entry.getKey() != null) {
                    clean.put(entry.getKey(), entry.getValue());
                }
            }
            return clean;
        }

        private static byte[] readErrorBody(HttpURLConnection conn) {
            try (InputStream es = conn.getErrorStream()) {
                if (es == null) {
                    return new byte[0];
                }
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[1024];
                int n;
                while (out.size() < 8192 && (n = es.read(buf)) != -1) {
                    out.write(buf, 0, n);
                }
                return out.toByteArray();
            } catch (IOException ignored) {
                return new byte[0];
            }
        }

        private static void skipFully(InputStream in, long bytesToSkip, DataSpec dataSpec) throws IOException {
            if (bytesToSkip <= 0) {
                return;
            }
            byte[] skipBuf = new byte[4096];
            long remaining = bytesToSkip;
            while (remaining > 0) {
                int toRead = (int) Math.min(remaining, skipBuf.length);
                int read = in.read(skipBuf, 0, toRead);
                if (read == -1) {
                    throw new DataSourceException(DataSourceException.POSITION_OUT_OF_RANGE);
                }
                remaining -= read;
            }
        }

        @Override
        public int read(@NonNull byte[] buffer, int offset, int length) throws IOException {
            if (length == 0) {
                return 0;
            }
            if (bytesToRead != C.LENGTH_UNSET) {
                long remaining = bytesToRead - bytesRead;
                if (remaining == 0) {
                    return C.RESULT_END_OF_INPUT;
                }
                length = (int) Math.min(length, remaining);
            }
            int read = inputStream.read(buffer, offset, length);
            if (read == -1) {
                return C.RESULT_END_OF_INPUT;
            }
            bytesRead += read;
            bytesTransferred(read);
            return read;
        }

        @Nullable
        @Override
        public Uri getUri() {
            return opened ? uri : null;
        }

        @NonNull
        @Override
        public Map<String, List<String>> getResponseHeaders() {
            return responseHeaders;
        }

        @Override
        public void close() throws IOException {
            try {
                if (inputStream != null) {
                    inputStream.close();
                }
            } finally {
                inputStream = null;
                closeConnectionQuietly();
                if (opened) {
                    opened = false;
                    transferEnded();
                }
                uri = null;
                responseHeaders = Collections.emptyMap();
            }
        }

        private void closeConnectionQuietly() {
            if (connection != null) {
                try {
                    connection.disconnect();
                } catch (Exception ignored) {
                }
                connection = null;
            }
        }
    }
}
