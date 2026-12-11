package com.gathin.librettv;

import android.app.Dialog;
import android.content.Intent;
import android.graphics.Typeface;
import android.os.Bundle;
import android.view.KeyEvent;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** Title, metadata and the episode list of one film. */
public class DetailActivity extends AppCompatActivity {

    private String name = "";
    private String pic = "";
    private String year = "";
    private String area = "";
    private String type = "";
    private String remarks = "";
    private String content = "";
    private String playUrl = "";
    private String playFrom = "";
    private String sourceKey = "";
    private String sourceName = "";
    private String sourceUrl = "";
    private String director = "";
    private String actor = "";
    private String vodId = "";
    private Sources.Source source;
    private List<Api.Line> lines = new ArrayList<>();

    private Button switchBtn;
    private TextView episodesLabel;
    private RecyclerView episodesList;
    private View lineRow;
    private LinearLayout lineBox;
    private EpisodeAdapter episodeAdapter;
    private History.Entry currentResume;
    private int currentLineIndex = 0;

    private final List<Future<List<Api.Movie>>> switchFutures = new ArrayList<>();
    private volatile Thread switchWaitThread;
    private volatile Future<?> detailFuture;
    private Dialog switchDialog;
    private List<Api.Movie> preloadedMirrors = new ArrayList<>();
    private boolean initialFocusDone = false;
    private boolean searchingSources = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_detail);

        // The process may have been rebuilt while the TV was asleep: the collector list and the
        // instance settings have to be back before the source of this title is looked up.
        AppInit.ensure(this);

        Api.Movie m = MovieExtras.movieFromIntent(getIntent());
        name = m.name;
        pic = m.pic;
        year = m.year;
        area = m.area;
        type = m.type;
        remarks = m.remarks;
        content = m.content;
        playUrl = m.playUrl;
        playFrom = m.playFrom;
        sourceKey = m.sourceKey;
        sourceName = m.sourceName;
        sourceUrl = m.sourceUrl;
        director = m.director;
        actor = m.actor;
        vodId = m.id;

        ((TextView) findViewById(R.id.title)).setText(name);
        ((TextView) findViewById(R.id.source)).setText("来源：" + sourceName);

        Sources.Source src = Sources.byKey(sourceKey);
        if (src == null && !sourceUrl.isEmpty()) {
            src = new Sources.Source(sourceKey, sourceName, sourceUrl, false, "", true);
        }
        source = src;
        renderMetadata();

        preloadedMirrors = MovieExtras.mirrorsFromIntent(getIntent());
        if (preloadedMirrors == null) {
            preloadedMirrors = new ArrayList<>();
        }
        switchBtn = findViewById(R.id.switch_btn);
        if (preloadedMirrors.size() > 1) {
            switchBtn.setText("换源 (" + preloadedMirrors.size() + ")");
        }
        switchBtn.setOnClickListener(v -> switchSource());

        currentResume = History.find(this, sourceKey, vodId);
        showResume(currentResume);

        episodesLabel = findViewById(R.id.episodes_label);
        episodesList = findViewById(R.id.episodes);
        episodesList.setLayoutManager(new GridLayoutManager(this, 6));
        episodesList.setItemAnimator(null);
        lineRow = findViewById(R.id.lines_scroll);
        lineBox = findViewById(R.id.lines);

        lines = Api.parseLines(playUrl, playFrom);
        if (lines.isEmpty()) {
            if (source != null && !vodId.isEmpty()) {
                episodesLabel.setText("正在加载剧集…");
                fetchFullDetail();
            } else {
                episodesLabel.setText("没有可播放的剧集");
            }
            return;
        }
        renderLines();
        if (Server.viaProxy() && Server.loggedIn() && source != null && !vodId.isEmpty()
                && (content.isEmpty() || pic.isEmpty() || (director.isEmpty() && actor.isEmpty()))) {
            enrichMetadata();
        }
    }

    private void renderMetadata() {
        StringBuilder meta = new StringBuilder();
        if (!year.isEmpty()) {
            meta.append(year);
        }
        if (!area.isEmpty()) {
            meta.append(meta.length() > 0 ? " · " : "").append(area);
        }
        if (!type.isEmpty()) {
            meta.append(meta.length() > 0 ? " · " : "").append(type);
        }
        if (!remarks.isEmpty()) {
            meta.append(meta.length() > 0 ? " · " : "").append(remarks);
        }
        ((TextView) findViewById(R.id.meta)).setText(meta.toString());

        StringBuilder desc = new StringBuilder();
        if (!director.isEmpty()) {
            desc.append("导演：").append(director);
        }
        if (!actor.isEmpty()) {
            if (desc.length() > 0) {
                desc.append("\n");
            }
            desc.append("主演：").append(actor);
        }
        String cleanBody = stripHtml(content);
        if (!cleanBody.isEmpty()) {
            if (desc.length() > 0) {
                desc.append("\n\n");
            }
            desc.append(cleanBody);
        }
        ((TextView) findViewById(R.id.content)).setText(desc.toString());
        ImageLoader.load((ImageView) findViewById(R.id.poster), pic, source == null ? null : source.origin() + "/");
    }

    private void applyMissingMetadata(Api.Movie resolved) {
        if (resolved == null) {
            return;
        }
        boolean changed = false;
        if (pic.isEmpty() && resolved.pic != null && !resolved.pic.isEmpty()) {
            pic = resolved.pic;
            changed = true;
        }
        if (content.trim().isEmpty() && resolved.content != null && !resolved.content.isEmpty()) {
            content = resolved.content;
            changed = true;
        }
        if (year.isEmpty() && resolved.year != null && !resolved.year.isEmpty()) {
            year = resolved.year;
            changed = true;
        }
        if (area.isEmpty() && resolved.area != null && !resolved.area.isEmpty()) {
            area = resolved.area;
            changed = true;
        }
        if (type.isEmpty() && resolved.type != null && !resolved.type.isEmpty()) {
            type = resolved.type;
            changed = true;
        }
        if (remarks.isEmpty() && resolved.remarks != null && !resolved.remarks.isEmpty()) {
            remarks = resolved.remarks;
            changed = true;
        }
        if (director.isEmpty() && resolved.director != null && !resolved.director.isEmpty()) {
            director = resolved.director;
            changed = true;
        }
        if (actor.isEmpty() && resolved.actor != null && !resolved.actor.isEmpty()) {
            actor = resolved.actor;
            changed = true;
        }
        if (changed) {
            renderMetadata();
        }
    }

    private void enrichMetadata() {
        try {
            detailFuture = AppExecutors.network().submit(() -> {
                final Api.Movie resolved = Api.detailInfo(source, vodId);
                AppExecutors.postMain(() -> {
                    if (!isFinishing() && !isDestroyed()) {
                        applyMissingMetadata(resolved);
                    }
                });
            });
        } catch (RejectedExecutionException ignored) {
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        // Coming back from the player, the position of this title may have changed.
        currentResume = History.find(this, sourceKey, vodId);
        showResume(currentResume);
        if (episodeAdapter != null) {
            episodeAdapter.setResume(currentResume);
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        cancelSwitchSource();
        if (detailFuture != null) {
            detailFuture.cancel(true);
            detailFuture = null;
        }
        if (switchDialog != null && switchDialog.isShowing()) {
            switchDialog.dismiss();
            switchDialog = null;
        }
    }

    /** Offers to pick the title up where it was left. */
    private void showResume(History.Entry entry) {
        Button btn = findViewById(R.id.resume_btn);
        if (entry == null) {
            btn.setVisibility(View.GONE);
            return;
        }
        btn.setVisibility(View.VISIBLE);
        StringBuilder sb = new StringBuilder("▶ 继续播放");
        if (!entry.episodeName.isEmpty()) {
            sb.append(" · ").append(entry.episodeName);
        }
        if (entry.finished) {
            sb.append(" · 已看完");
        } else {
            sb.append(" · ").append(History.formatMs(entry.positionMs));
            if (entry.durationMs > 0) {
                sb.append("/").append(History.formatMs(entry.durationMs));
            }
        }
        btn.setText(sb.toString());
        btn.setOnClickListener(v -> {
            Intent i = playIntent(entry.episodeUrl, entry.episodeName);
            if (!entry.referer.isEmpty()) {
                i.putExtra("referer", entry.referer);
            }
            i.putExtra("resumePosition", entry.finished ? 0L : entry.positionMs);
            i.putExtra("durationMs", entry.durationMs);
            startActivity(i);
        });
    }

    /** Fetches complete title details when the search/catalogue entry lacks play URLs. */
    private void fetchFullDetail() {
        try {
            detailFuture = AppExecutors.network().submit(() -> {
                List<Api.Movie> details = Api.detail(source, vodId);
                Api.Movie full = null;
                if (details != null) {
                    for (Api.Movie m : details) {
                        if (m != null && m.playUrl != null && !m.playUrl.isEmpty()) {
                            full = m;
                            break;
                        }
                    }
                }
                final Api.Movie resolved = full;
                AppExecutors.postMain(() -> {
                    if (isFinishing() || isDestroyed()) {
                        return;
                    }
                    if (resolved != null && resolved.playUrl != null && !resolved.playUrl.isEmpty()) {
                        playUrl = resolved.playUrl;
                        playFrom = resolved.playFrom == null ? "" : resolved.playFrom;
                        applyMissingMetadata(resolved);
                        lines = Api.parseLines(playUrl, playFrom);
                        if (lines.isEmpty()) {
                            episodesLabel.setText("没有可播放的剧集");
                        } else {
                            renderLines();
                        }
                    } else {
                        applyMissingMetadata(resolved);
                        episodesLabel.setText("没有可播放的剧集");
                    }
                });
            });
        } catch (RejectedExecutionException ignored) {
        }
    }

    /** Renders the play line selector buttons and shows the first line. */
    private void renderLines() {
        lineBox.removeAllViews();
        if (lines.size() > 1) {
            lineRow.setVisibility(View.VISIBLE);
            for (int i = 0; i < lines.size(); i++) {
                final int index = i;
                Button lineBtn = new Button(this);
                lineBtn.setText(lines.get(i).label);
                lineBtn.setTextSize(13f);
                lineBtn.setAllCaps(false);
                lineBtn.setStateListAnimator(null);
                lineBtn.setFocusable(true);
                lineBtn.setBackgroundResource(R.drawable.bg_pill);
                lineBtn.setMinHeight(0);
                lineBtn.setMinWidth(0);
                lineBtn.setPadding(dp(14), 0, dp(14), 0);
                lineBtn.setHeight(dp(38));
                lineBtn.setOnClickListener(v -> showLine(index));
                lineBtn.setOnKeyListener((v, keyCode, event) -> {
                    if (event.getAction() != KeyEvent.ACTION_DOWN) {
                        return false;
                    }
                    if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT && index == 0) {
                        return true;
                    }
                    if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT && index == lines.size() - 1) {
                        return true;
                    }
                    return false;
                });
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                lp.setMarginEnd(dp(8));
                lineBox.addView(lineBtn, lp);
            }
        } else {
            lineRow.setVisibility(View.GONE);
        }
        currentLineIndex = 0;
        showLine(currentLineIndex);
        focusPrimaryAction();
    }

    /** Moves initial TV focus to the resume action or the first episode so OK starts playback. */
    private void focusPrimaryAction() {
        if (initialFocusDone) {
            return;
        }
        initialFocusDone = true;
        Button resumeBtn = findViewById(R.id.resume_btn);
        if (resumeBtn != null && resumeBtn.getVisibility() == View.VISIBLE) {
            resumeBtn.requestFocus();
            return;
        }
        if (episodesList != null) {
            episodesList.post(() -> {
                if (isFinishing() || isDestroyed()) {
                    return;
                }
                RecyclerView.ViewHolder vh = episodesList.findViewHolderForAdapterPosition(0);
                if (vh != null) {
                    vh.itemView.requestFocus();
                }
            });
        }
    }

    /** Cancels any in-flight source search tasks and collector thread. */
    private void cancelSwitchSource() {
        searchingSources = false;
        if (switchWaitThread != null) {
            switchWaitThread.interrupt();
            switchWaitThread = null;
        }
        synchronized (switchFutures) {
            for (Future<List<Api.Movie>> f : switchFutures) {
                f.cancel(true);
            }
            switchFutures.clear();
        }
    }

    /** Offers preloaded mirror copies immediately when available, or searches all collectors. */
    private void switchSource() {
        if (preloadedMirrors.size() > 1) {
            showSources(preloadedMirrors, true);
            return;
        }
        searchAllSources();
    }

    /** Looks for the same title in every enabled collector and offers the other copies. */
    private void searchAllSources() {
        if (searchingSources) {
            return;
        }
        cancelSwitchSource();
        searchingSources = true;
        final String wanted = Api.normalizeTitle(name);
        switchBtn.setText("正在找其他源…");

        final List<Sources.Source> enabled = new ArrayList<>();
        for (Sources.Source s : Sources.ALL) {
            if (Prefs.isEnabled(this, s)) {
                enabled.add(s);
            }
        }
        if (Server.viaProxy() && Server.loggedIn() && !enabled.isEmpty()) {
            try {
                final Future<?> f = AppExecutors.network().submit(() -> {
                    Api.AggregateResult agg = Api.aggregateSearch(name, enabled);
                    if (agg.ok) {
                        List<Api.Movie> matched = new ArrayList<>();
                        for (Api.Movie m : agg.items) {
                            if (Api.normalizeTitle(m.name).equals(wanted)) {
                                matched.add(m);
                            }
                        }
                        AppExecutors.postMain(() -> {
                            if (isFinishing() || isDestroyed() || !searchingSources) {
                                return;
                            }
                            searchingSources = false;
                            if (preloadedMirrors.size() > 1) {
                                switchBtn.setText("换源 (" + preloadedMirrors.size() + ")");
                            } else {
                                switchBtn.setText(R.string.switch_source);
                            }
                            showSources(matched, false);
                        });
                        return;
                    }
                    AppExecutors.postMain(() -> {
                        if (!isFinishing() && !isDestroyed() && searchingSources) {
                            searchAllSourcesPerSource(wanted, enabled);
                        }
                    });
                });
                detailFuture = f;
                return;
            } catch (RejectedExecutionException ignored) {
            }
        }
        searchAllSourcesPerSource(wanted, enabled);
    }

    private void searchAllSourcesPerSource(String wanted, List<Sources.Source> enabled) {
        final List<Future<List<Api.Movie>>> currentFutures = new ArrayList<>();
        for (Sources.Source s : enabled) {
            try {
                currentFutures.add(AppExecutors.network().submit(() -> {
                    List<Api.Movie> matched = new ArrayList<>();
                    Api.Page p = Api.searchPage(s, name, 1);
                    for (Api.Movie m : p.items) {
                        if (Api.normalizeTitle(m.name).equals(wanted)) {
                            matched.add(m);
                        }
                    }
                    return matched;
                }));
            } catch (RejectedExecutionException ignored) {
            }
        }

        synchronized (switchFutures) {
            switchFutures.addAll(currentFutures);
        }

        // Collect results on a dedicated waiter thread so a slow collector never stalls the pool
        // or blocks the page indefinitely.
        Thread waitThread = new Thread(() -> {
            final List<Api.Movie> hits = new ArrayList<>();
            for (Future<List<Api.Movie>> f : currentFutures) {
                if (Thread.currentThread().isInterrupted() || isFinishing() || isDestroyed()) {
                    return;
                }
                try {
                    List<Api.Movie> part = f.get(10, TimeUnit.SECONDS);
                    if (part != null) {
                        hits.addAll(part);
                    }
                } catch (TimeoutException e) {
                    f.cancel(true);
                } catch (CancellationException e) {
                    f.cancel(true);
                } catch (InterruptedException e) {
                    f.cancel(true);
                    Thread.currentThread().interrupt();
                    return;
                } catch (ExecutionException ignored) {
                }
            }
            AppExecutors.postMain(() -> {
                if (isFinishing() || isDestroyed()) {
                    return;
                }
                searchingSources = false;
                if (preloadedMirrors.size() > 1) {
                    switchBtn.setText("换源 (" + preloadedMirrors.size() + ")");
                } else {
                    switchBtn.setText(R.string.switch_source);
                }
                showSources(hits, false);
            });
        }, "SwitchSourceCollector");
        switchWaitThread = waitThread;
        waitThread.start();
    }

    private void showSources(List<Api.Movie> hits, boolean fromCache) {
        if (hits == null || hits.isEmpty()) {
            Toast.makeText(this, "其他采集源没有同一部片子", Toast.LENGTH_SHORT).show();
            return;
        }
        if (switchDialog != null && switchDialog.isShowing()) {
            switchDialog.dismiss();
        }
        String[] labels = new String[hits.size()];
        int currentIdx = -1;
        for (int i = 0; i < hits.size(); i++) {
            Api.Movie m = hits.get(i);
            int lineCount = Api.parseLines(m.playUrl, m.playFrom).size();
            StringBuilder sb = new StringBuilder();
            if (sourceKey.equals(m.sourceKey) && vodId.equals(m.id)) {
                currentIdx = i;
                sb.append("（当前）");
            }
            sb.append(m.sourceName);
            if (m.remarks != null && !m.remarks.isEmpty()) {
                sb.append(" · ").append(m.remarks);
            }
            if (lineCount > 1) {
                sb.append(" · ").append(lineCount).append(" 条线路");
            }
            labels[i] = sb.toString();
        }
        TvDialogs.Builder builder = TvDialogs.builder(this)
                .title("换源 · " + name)
                .subtitle(fromCache ? "已聚合可用镜像源，选中即切换" : "已从全部采集站检索同名片源")
                .widthDp(500)
                .items(labels, currentIdx, which -> open(hits.get(which)))
                .negative("取消", null)
                .onDismiss(() -> switchDialog = null);
        if (fromCache) {
            builder.neutral("全源重搜", false, this::searchAllSources);
        }
        switchDialog = builder.show();
    }

    private void open(Api.Movie m) {
        if (m == null) {
            return;
        }
        if (preloadedMirrors.size() > 1 && m.mirrors.size() <= 1) {
            m.mirrors.clear();
            m.mirrors.addAll(preloadedMirrors);
        }
        startActivity(MovieExtras.detailIntent(this, m));
    }

    private int dp(int px) {
        return (int) (px * getResources().getDisplayMetrics().density);
    }

    /** Builds the intent that plays one episode and files the position under this title. */
    private Intent playIntent(String url, String episodeName) {
        Intent i = new Intent(this, PlayerActivity.class);
        i.putExtra("url", url);
        i.putExtra("referer", source == null ? "" : source.origin() + "/");
        i.putExtra("title", name);
        i.putExtra("episodeName", episodeName);
        i.putExtra("pic", pic);
        i.putExtra("year", year);
        i.putExtra("type", type);
        i.putExtra("remarks", remarks);
        i.putExtra("playUrl", playUrl);
        i.putExtra("playFrom", playFrom);
        i.putExtra("sourceKey", sourceKey);
        i.putExtra("sourceName", sourceName);
        i.putExtra("vodId", vodId);
        i.putExtra("historyKey", History.keyOf(sourceKey, vodId));
        // The whole line goes along, so the player can move on to the next episode by itself.
        MovieExtras.attachEpisodeLine(i, lines, url, episodeName);
        return i;
    }

    /** Shows the episodes of one play line and marks the active line button. */
    private void showLine(int index) {
        if (index < 0 || index >= lines.size()) {
            return;
        }
        currentLineIndex = index;
        Api.Line line = lines.get(index);
        episodesLabel.setText("剧集（" + line.episodes.size() + "）");
        episodeAdapter = new EpisodeAdapter(this, line.episodes, currentResume);
        episodesList.setAdapter(episodeAdapter);
        for (int i = 0; i < lineBox.getChildCount(); i++) {
            Button b = (Button) lineBox.getChildAt(i);
            boolean active = i == index;
            b.setSelected(active);
            b.setTextColor(getColor(active ? R.color.accent : R.color.text_dim));
            b.setTypeface(null, active ? Typeface.BOLD : Typeface.NORMAL);
        }
    }

    private static String stripHtml(String html) {
        if (html == null) {
            return "";
        }
        return html.replaceAll("<br\\s*/?>", "\n")
                .replaceAll("</p>", "\n")
                .replaceAll("<[^>]+>", "")
                .replace("&nbsp;", " ")
                .trim();
    }

    void focusEpisodePosition(int position) {
        if (episodesList == null || position < 0) {
            return;
        }
        RecyclerView.ViewHolder vh = episodesList.findViewHolderForAdapterPosition(position);
        if (vh != null) {
            vh.itemView.requestFocus();
            return;
        }
        episodesList.scrollToPosition(position);
        episodesList.post(() -> {
            if (isFinishing() || isDestroyed()) {
                return;
            }
            RecyclerView.ViewHolder target = episodesList.findViewHolderForAdapterPosition(position);
            if (target != null) {
                target.itemView.requestFocus();
            }
        });
    }

    int episodeSpanCount() {
        if (episodesList != null && episodesList.getLayoutManager() instanceof GridLayoutManager) {
            return Math.max(1, ((GridLayoutManager) episodesList.getLayoutManager()).getSpanCount());
        }
        return 6;
    }

    static class EpisodeAdapter extends RecyclerView.Adapter<EpisodeAdapter.VH> {
        private final DetailActivity host;
        private final List<String[]> episodes;
        private History.Entry resume;

        EpisodeAdapter(DetailActivity host, List<String[]> episodes, History.Entry resume) {
            this.host = host;
            this.episodes = episodes;
            this.resume = resume;
        }

        void setResume(History.Entry resume) {
            this.resume = resume;
            if (host.episodesList == null) {
                return;
            }
            for (int i = 0; i < host.episodesList.getChildCount(); i++) {
                View child = host.episodesList.getChildAt(i);
                int pos = host.episodesList.getChildAdapterPosition(child);
                RecyclerView.ViewHolder vh = host.episodesList.getChildViewHolder(child);
                if (pos == RecyclerView.NO_POSITION || pos >= episodes.size() || !(vh instanceof VH)) {
                    continue;
                }
                bindStyle((VH) vh, episodes.get(pos)[0]);
            }
        }

        private void bindStyle(VH holder, String epName) {
            boolean watched = resume != null && !resume.finished && epName.equals(resume.episodeName);
            holder.name.setTextColor(host.getColor(watched ? R.color.accent : R.color.text));
            holder.name.setTypeface(null, watched ? Typeface.BOLD : Typeface.NORMAL);
        }

        @NonNull
        @Override
        public VH onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            return new VH(LayoutInflater.from(parent.getContext()).inflate(R.layout.item_episode, parent, false));
        }

        @Override
        public void onBindViewHolder(@NonNull VH holder, int position) {
            String[] ep = episodes.get(position);
            holder.name.setText(ep[0]);
            bindStyle(holder, ep[0]);
            holder.itemView.setOnClickListener(v -> {
                Intent i = host.playIntent(ep[1], ep[0]);
                host.startActivity(i);
            });
            holder.itemView.setOnKeyListener((v, keyCode, event) -> {
                if (event.getAction() != KeyEvent.ACTION_DOWN) {
                    return false;
                }
                int count = getItemCount();
                int span = host.episodeSpanCount();
                int pos = holder.getBindingAdapterPosition();
                if (pos == RecyclerView.NO_POSITION || count <= 0) {
                    return false;
                }
                if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                    int nextPos = pos + span;
                    if (nextPos < count) {
                        host.focusEpisodePosition(nextPos);
                    } else {
                        int lastRowStart = ((count - 1) / span) * span;
                        if (pos < lastRowStart) {
                            host.focusEpisodePosition(count - 1);
                        }
                    }
                    return true;
                }
                if (keyCode == KeyEvent.KEYCODE_DPAD_UP && pos >= span) {
                    host.focusEpisodePosition(pos - span);
                    return true;
                }
                return false;
            });
        }

        @Override
        public int getItemCount() {
            return episodes.size();
        }

        static class VH extends RecyclerView.ViewHolder {
            final TextView name;

            VH(View v) {
                super(v);
                name = v.findViewById(R.id.episode);
            }
        }
    }
}
