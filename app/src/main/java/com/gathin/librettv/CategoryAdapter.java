package com.gathin.librettv;

import android.view.KeyEvent;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import java.util.ArrayList;
import java.util.List;

/** The category grid adapter. */
final class CategoryAdapter extends RecyclerView.Adapter<CategoryAdapter.VH> {

    interface Host {
        int childrenCount(Api.Category category);

        void onOpenCategory(Api.Category category);

        int gridUpTarget(int position);

        boolean onGridKey(RecyclerView.ViewHolder holder, int itemCount, int keyCode, KeyEvent event);
    }

    private final Host host;
    private List<Api.Category> items = new ArrayList<>();

    CategoryAdapter(Host host) {
        this.host = host;
    }

    void setItems(List<Api.Category> items) {
        this.items = items;
        notifyDataSetChanged();
    }

    @NonNull
    @Override
    public VH onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        return new VH(LayoutInflater.from(parent.getContext()).inflate(R.layout.item_category, parent, false));
    }

    @Override
    public void onBindViewHolder(@NonNull VH holder, int position) {
        Api.Category c = items.get(position);
        holder.name.setText(c.typeName);
        int kids = host.childrenCount(c);
        if (kids > 0) {
            holder.parent.setText(kids + " 个子类");
        } else if (c.parentName.isEmpty()) {
            holder.parent.setText("分类");
        } else {
            holder.parent.setText(c.parentName + " · 子类");
        }
        holder.itemView.setOnClickListener(v -> host.onOpenCategory(c));
        holder.itemView.setNextFocusUpId(host.gridUpTarget(position));
        holder.itemView.setOnKeyListener((v, keyCode, event) ->
                host.onGridKey(holder, getItemCount(), keyCode, event));
    }

    @Override
    public int getItemCount() {
        return items.size();
    }

    static class VH extends RecyclerView.ViewHolder {
        final TextView name;
        final TextView parent;

        VH(View v) {
            super(v);
            name = v.findViewById(R.id.cat_name);
            parent = v.findViewById(R.id.cat_parent);
        }
    }
}
