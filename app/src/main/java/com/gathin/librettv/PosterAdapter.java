package com.gathin.librettv;

import android.text.TextUtils;
import android.view.KeyEvent;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import java.util.ArrayList;
import java.util.List;

/** The main poster grid adapter. */
final class PosterAdapter extends RecyclerView.Adapter<PosterAdapter.VH> {

    interface Host {
        History.Entry getHistoryEntry(String key);

        void onOpenDetail(Api.Movie movie);

        int gridUpTarget(int position);

        boolean onGridKey(RecyclerView.ViewHolder holder, int itemCount, int keyCode, KeyEvent event);
    }

    private final Host host;
    private List<Api.Movie> items = new ArrayList<>();
    private RecyclerView grid;

    PosterAdapter(Host host) {
        this.host = host;
    }

    void setItems(List<Api.Movie> items) {
        this.items = items == null ? new ArrayList<>() : new ArrayList<>(items);
        notifyDataSetChanged();
    }

    void appendItems(List<Api.Movie> more) {
        if (more == null || more.isEmpty()) {
            return;
        }
        int start = items.size();
        items.addAll(more);
        notifyItemRangeInserted(start, more.size());
    }

    /**
     * Incrementally merges concurrent source search results without detaching focused cards:
     * updates visible subtitles/badges in place and inserts only newly appended tail entries.
     */
    void syncMerged(List<Api.Movie> next) {
        if (next == null) {
            setItems(new ArrayList<>());
            return;
        }
        int oldSize = items.size();
        if (oldSize == 0 || next.size() < oldSize || !samePrefix(items, next)) {
            setItems(next);
            return;
        }
        this.items = new ArrayList<>(next);
        if (grid != null) {
            for (int i = 0; i < grid.getChildCount(); i++) {
                View child = grid.getChildAt(i);
                int pos = grid.getChildAdapterPosition(child);
                RecyclerView.ViewHolder vh = grid.getChildViewHolder(child);
                if (pos == RecyclerView.NO_POSITION || pos >= oldSize || !(vh instanceof VH)) {
                    continue;
                }
                Api.Movie m = items.get(pos);
                bindSubtitle((VH) vh, m);
                bindBadge((VH) vh, m);
            }
        }
        if (next.size() > oldSize) {
            notifyItemRangeInserted(oldSize, next.size() - oldSize);
        }
    }

    private static boolean samePrefix(List<Api.Movie> prev, List<Api.Movie> next) {
        for (int i = 0; i < prev.size(); i++) {
            Api.Movie a = prev.get(i);
            Api.Movie b = next.get(i);
            if (!TextUtils.equals(a.sourceKey, b.sourceKey) || !TextUtils.equals(a.id, b.id)) {
                return false;
            }
        }
        return true;
    }

    /**
     * Redraws the cards so a freshly filed position shows up on the badge. Only the visible
     * cards are rebound: a full notifyDataSetChanged would drop the D-pad focus.
     */
    void refreshBadges() {
        if (grid == null) {
            return;
        }
        for (int i = 0; i < grid.getChildCount(); i++) {
            View child = grid.getChildAt(i);
            int pos = grid.getChildAdapterPosition(child);
            RecyclerView.ViewHolder vh = grid.getChildViewHolder(child);
            if (pos == RecyclerView.NO_POSITION || pos >= items.size() || !(vh instanceof VH)) {
                continue;
            }
            bindBadge((VH) vh, items.get(pos));
        }
    }

    private void bindBadge(VH holder, Api.Movie m) {
        History.Entry seen = host.getHistoryEntry(History.keyOf(m.sourceKey, m.id));
        if (seen != null) {
            holder.badge.setVisibility(View.VISIBLE);
            holder.badge.setText(seen.finished ? "▶ 重看" : "▶ 续播");
        } else {
            holder.badge.setVisibility(View.GONE);
        }
    }

    @NonNull
    @Override
    public VH onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        if (parent instanceof RecyclerView) {
            grid = (RecyclerView) parent;
        }
        return new VH(LayoutInflater.from(parent.getContext()).inflate(R.layout.item_poster, parent, false));
    }

    @Override
    public void onBindViewHolder(@NonNull VH holder, int position) {
        Api.Movie m = items.get(position);
        holder.title.setText(m.name);
        bindSubtitle(holder, m);
        Sources.Source s = Sources.byKey(m.sourceKey);
        ImageLoader.load(holder.poster, m.pic, s == null ? null : s.origin() + "/");
        bindBadge(holder, m);
        holder.itemView.setOnClickListener(v -> host.onOpenDetail(m));
        holder.itemView.setNextFocusUpId(host.gridUpTarget(position));
        holder.itemView.setOnKeyListener((v, keyCode, event) ->
                host.onGridKey(holder, getItemCount(), keyCode, event));
    }

    private static void bindSubtitle(VH holder, Api.Movie m) {
        StringBuilder sub = new StringBuilder();
        if (!TextUtils.isEmpty(m.year)) {
            sub.append(m.year);
        }
        if (!TextUtils.isEmpty(m.type)) {
            if (sub.length() > 0) {
                sub.append(" · ");
            }
            sub.append(m.type);
        }
        if (m.mirrors.size() > 1) {
            if (sub.length() > 0) {
                sub.append(" · ");
            }
            sub.append(m.mirrors.size()).append(" 个源");
        }
        if (sub.length() > 0) {
            sub.append(" · ");
        }
        sub.append(m.sourceName);
        if (!TextUtils.isEmpty(m.remarks)) {
            sub.append(" · ").append(m.remarks);
        }
        holder.subtitle.setText(sub.toString());
    }

    @Override
    public int getItemCount() {
        return items.size();
    }

    static class VH extends RecyclerView.ViewHolder {
        final ImageView poster;
        final TextView title;
        final TextView subtitle;
        final TextView badge;

        VH(View v) {
            super(v);
            poster = v.findViewById(R.id.poster);
            title = v.findViewById(R.id.title);
            subtitle = v.findViewById(R.id.subtitle);
            badge = v.findViewById(R.id.badge);
        }
    }
}
