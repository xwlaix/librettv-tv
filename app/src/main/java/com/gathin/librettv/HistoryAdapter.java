package com.gathin.librettv;

import android.view.KeyEvent;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.ProgressBar;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import java.util.ArrayList;
import java.util.List;

/** The watched history grid adapter. */
final class HistoryAdapter extends RecyclerView.Adapter<HistoryAdapter.VH> {

    interface Host {
        void onResumeHistory(History.Entry entry);

        int gridUpTarget(int position);

        boolean onGridKey(RecyclerView.ViewHolder holder, int itemCount, int keyCode, KeyEvent event);
    }

    private final Host host;
    private List<History.Entry> items = new ArrayList<>();

    HistoryAdapter(Host host) {
        this.host = host;
    }

    void setItems(List<History.Entry> items) {
        this.items = items;
        notifyDataSetChanged();
    }

    @NonNull
    @Override
    public VH onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        return new VH(LayoutInflater.from(parent.getContext()).inflate(R.layout.item_history, parent, false));
    }

    @Override
    public void onBindViewHolder(@NonNull VH holder, int position) {
        History.Entry e = items.get(position);
        holder.title.setText(e.name);
        StringBuilder sub = new StringBuilder();
        if (!e.episodeName.isEmpty()) {
            sub.append(e.episodeName);
        }
        if (e.sourceName != null && !e.sourceName.isEmpty()) {
            if (sub.length() > 0) {
                sub.append(" · ");
            }
            sub.append(e.sourceName);
        }
        holder.subtitle.setText(sub.toString());
        if (e.finished) {
            holder.progress.setProgress(100);
            holder.time.setText("已看完 · 重新观看");
        } else {
            holder.progress.setProgress(e.progressPercent());
            holder.time.setText(History.formatMs(e.positionMs)
                    + (e.durationMs > 0 ? " / " + History.formatMs(e.durationMs) : ""));
        }
        Sources.Source s = Sources.byKey(e.sourceKey);
        ImageLoader.load(holder.poster, e.pic, s == null ? null : s.origin() + "/");
        holder.itemView.setOnClickListener(v -> host.onResumeHistory(e));
        holder.itemView.setNextFocusUpId(host.gridUpTarget(position));
        holder.itemView.setOnKeyListener((v, keyCode, event) ->
                host.onGridKey(holder, getItemCount(), keyCode, event));
    }

    @Override
    public int getItemCount() {
        return items.size();
    }

    static class VH extends RecyclerView.ViewHolder {
        final ImageView poster;
        final TextView title;
        final TextView subtitle;
        final TextView time;
        final ProgressBar progress;

        VH(View v) {
            super(v);
            poster = v.findViewById(R.id.poster);
            title = v.findViewById(R.id.title);
            subtitle = v.findViewById(R.id.subtitle);
            time = v.findViewById(R.id.time);
            progress = v.findViewById(R.id.progress);
        }
    }
}
