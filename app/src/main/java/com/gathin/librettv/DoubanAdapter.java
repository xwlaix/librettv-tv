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

/** Grid adapter for Douban trending recommendation cards. */
final class DoubanAdapter extends RecyclerView.Adapter<DoubanAdapter.VH> {

    interface Host {
        void onOpenDoubanItem(DoubanApi.Item item);

        int gridUpTarget(int position);

        boolean onGridKey(RecyclerView.ViewHolder holder, int itemCount, int keyCode, KeyEvent event);
    }

    private final Host host;
    private List<DoubanApi.Item> items = new ArrayList<>();

    DoubanAdapter(Host host) {
        this.host = host;
    }

    void setItems(List<DoubanApi.Item> items) {
        this.items = items == null ? new ArrayList<>() : new ArrayList<>(items);
        notifyDataSetChanged();
    }

    void appendItems(List<DoubanApi.Item> more) {
        if (more == null || more.isEmpty()) {
            return;
        }
        int start = items.size();
        items.addAll(more);
        notifyItemRangeInserted(start, more.size());
    }

    @NonNull
    @Override
    public VH onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        return new VH(LayoutInflater.from(parent.getContext()).inflate(R.layout.item_douban, parent, false));
    }

    @Override
    public void onBindViewHolder(@NonNull VH holder, int position) {
        DoubanApi.Item item = items.get(position);
        holder.title.setText(item.title);

        String rateText = item.rate == null ? "" : item.rate.trim();
        if (!TextUtils.isEmpty(rateText) && !"0".equals(rateText)) {
            holder.rate.setVisibility(View.VISIBLE);
            holder.rate.setText("★ " + rateText);
        } else {
            holder.rate.setVisibility(View.GONE);
        }

        if (item.isNew) {
            holder.badge.setVisibility(View.VISIBLE);
            holder.badge.setText("新");
        } else {
            holder.badge.setVisibility(View.GONE);
        }

        String ep = item.episodesInfo == null ? "" : item.episodesInfo.trim();
        holder.subtitle.setText(TextUtils.isEmpty(ep) ? "豆瓣推荐" : ep);

        ImageLoader.load(holder.poster, item.cover, DoubanApi.REFERER);
        holder.itemView.setOnClickListener(v -> host.onOpenDoubanItem(item));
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
        final TextView rate;
        final TextView badge;
        final TextView title;
        final TextView subtitle;

        VH(View v) {
            super(v);
            poster = v.findViewById(R.id.poster);
            rate = v.findViewById(R.id.rate);
            badge = v.findViewById(R.id.badge);
            title = v.findViewById(R.id.title);
            subtitle = v.findViewById(R.id.subtitle);
        }
    }
}
