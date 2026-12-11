package com.gathin.librettv;

import android.text.TextUtils;
import android.view.KeyEvent;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import java.util.ArrayList;
import java.util.List;

/** Grid/list adapter for live TV channels with an inline favorite toggle button. */
final class LiveChannelAdapter extends RecyclerView.Adapter<LiveChannelAdapter.VH> {

    interface Host {
        boolean isLiveFavorite(String url);

        void onToggleFavorite(LiveSources.Channel channel);

        void onPlayChannel(List<LiveSources.Channel> visibleItems, int position);

        int gridUpTarget(int position);

        boolean onGridKey(RecyclerView.ViewHolder holder, int itemCount, int keyCode, KeyEvent event);
    }

    private final Host host;
    private List<LiveSources.Channel> items = new ArrayList<>();

    LiveChannelAdapter(Host host) {
        this.host = host;
    }

    void setItems(List<LiveSources.Channel> items) {
        this.items = items == null ? new ArrayList<>() : new ArrayList<>(items);
        notifyDataSetChanged();
    }

    @NonNull
    @Override
    public VH onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        return new VH(LayoutInflater.from(parent.getContext()).inflate(R.layout.item_live_channel, parent, false));
    }

    @Override
    public void onBindViewHolder(@NonNull VH holder, int position) {
        LiveSources.Channel c = items.get(position);
        holder.channelName.setText(c.name);
        holder.channelGroup.setText(buildSubtitle(c));
        bindFavoriteButton(holder.favBtn, host.isLiveFavorite(c.url));

        holder.itemView.setOnClickListener(v -> {
            int pos = holder.getBindingAdapterPosition();
            if (pos != RecyclerView.NO_POSITION && pos < items.size()) {
                host.onPlayChannel(items, pos);
            }
        });

        holder.favBtn.setOnClickListener(v -> {
            host.onToggleFavorite(c);
            bindFavoriteButton(holder.favBtn, host.isLiveFavorite(c.url));
        });

        int upTarget = host.gridUpTarget(position);
        holder.itemView.setNextFocusUpId(upTarget);
        holder.itemView.setNextFocusRightId(R.id.fav_btn);
        holder.favBtn.setNextFocusUpId(upTarget);

        holder.itemView.setOnKeyListener((v, keyCode, event) -> {
            if (event.getAction() == KeyEvent.ACTION_DOWN && keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
                holder.favBtn.requestFocus();
                return true;
            }
            return host.onGridKey(holder, getItemCount(), keyCode, event);
        });

        holder.favBtn.setOnKeyListener((v, keyCode, event) -> {
            if (event.getAction() == KeyEvent.ACTION_DOWN && keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
                holder.itemView.requestFocus();
                return true;
            }
            return host.onGridKey(holder, getItemCount(), keyCode, event);
        });
    }

    private static String buildSubtitle(LiveSources.Channel c) {
        String group = c.group == null ? "" : c.group.trim();
        String source = c.sourceName == null ? "" : c.sourceName.trim();
        if (!TextUtils.isEmpty(group) && !TextUtils.isEmpty(source)) {
            return group + " · " + source;
        }
        return !TextUtils.isEmpty(group) ? group : source;
    }

    private static void bindFavoriteButton(TextView favBtn, boolean fav) {
        favBtn.setText(fav ? "★" : "☆");
        favBtn.setTextColor(favBtn.getContext().getColor(fav ? R.color.focus_ring : R.color.text_dim));
    }

    @Override
    public int getItemCount() {
        return items.size();
    }

    static class VH extends RecyclerView.ViewHolder {
        final TextView channelName;
        final TextView channelGroup;
        final TextView favBtn;

        VH(View v) {
            super(v);
            channelName = v.findViewById(R.id.channel_name);
            channelGroup = v.findViewById(R.id.channel_group);
            favBtn = v.findViewById(R.id.fav_btn);
        }
    }
}
