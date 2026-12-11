package com.gathin.librettv;

import android.content.Context;
import android.view.KeyEvent;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The collector list inside the slide-over drawer. A row shows the site's contents, while the
 * switch on its right turns the collector on or off.
 */
final class SourceAdapter extends RecyclerView.Adapter<RecyclerView.ViewHolder> {

    interface Callbacks {
        boolean isDoubanActive();

        boolean isLiveActive();

        boolean isHistoryActive();

        boolean isCategoriesActive();

        boolean isAllSourcesActive();

        boolean isSourceSelected(Sources.Source s);

        void onToggle(Sources.Source s, boolean on);

        void onSelect(Sources.Source s);

        void onOpenDouban();

        void onOpenLive();

        void onOpenHistory();

        void onOpenCategories();

        void onOpenScanHelper();

        void onSync();

        void onSettings();

        void onCloseDrawer();
    }

    private static final int TYPE_SOURCE = 0;
    private static final int TYPE_HEADER = 1;
    private static final int TYPE_ALL = 2;
    private static final int TYPE_HISTORY = 3;
    private static final int TYPE_CATEGORY = 4;
    private static final int TYPE_SYNC = 5;
    private static final int TYPE_SETTINGS = 6;
    private static final int TYPE_DOUBAN = 7;
    private static final int TYPE_LIVE = 8;
    private static final int TYPE_SCAN = 9;
    private static final int TYPE_MIRROR_TOGGLE = 10;
    private static final Object ALL_ROW = new Object();
    private static final Object HISTORY_ROW = new Object();
    private static final Object CATEGORY_ROW = new Object();
    private static final Object SYNC_ROW = new Object();
    private static final Object SETTINGS_ROW = new Object();
    private static final Object DOUBAN_ROW = new Object();
    private static final Object LIVE_ROW = new Object();
    private static final Object SCAN_ROW = new Object();
    private static final Object MIRROR_TOGGLE_ROW = new Object();

    private final Context context;
    private final Callbacks callbacks;
    private final List<Object> items = new ArrayList<>();
    private final Map<String, Integer> mirrorCounts = new HashMap<>();
    private RecyclerView list;
    private boolean mirrorsExpanded = false;
    private int mirrorCount = 0;

    SourceAdapter(Context context, Callbacks callbacks) {
        this.context = context;
        this.callbacks = callbacks;
        build();
    }

    void attach(RecyclerView list) {
        this.list = list;
    }

    private void build() {
        items.clear();
        mirrorCounts.clear();
        mirrorCount = 0;

        items.add(DOUBAN_ROW);
        items.add(LIVE_ROW);
        items.add(HISTORY_ROW);
        items.add(CATEGORY_ROW);
        items.add(SCAN_ROW);
        items.add(SYNC_ROW);
        items.add(SETTINGS_ROW);
        items.add(ALL_ROW);

        List<Sources.Source> primaryNormal = new ArrayList<>();
        List<Sources.Source> mirrorNormal = new ArrayList<>();
        Set<String> primaryKeys = new HashSet<>();
        for (Sources.Source s : Sources.NORMAL) {
            if (!s.isMirror()) {
                primaryNormal.add(s);
                primaryKeys.add(s.key);
            }
        }
        for (Sources.Source s : Sources.NORMAL) {
            if (s.isMirror()) {
                mirrorNormal.add(s);
                String ref = s.mirrorOf;
                if (primaryKeys.contains(ref)) {
                    incrementMirrorCount(ref);
                } else {
                    for (Sources.Source p : primaryNormal) {
                        if (p.name.equalsIgnoreCase(ref) || p.key.equalsIgnoreCase(ref)) {
                            incrementMirrorCount(p.key);
                            break;
                        }
                    }
                }
            }
        }
        mirrorCount = mirrorNormal.size();
        items.addAll(primaryNormal);
        if (mirrorCount > 0) {
            items.add(MIRROR_TOGGLE_ROW);
            if (mirrorsExpanded) {
                items.addAll(mirrorNormal);
            }
        } else {
            mirrorsExpanded = false;
        }
        if (!Sources.ADULT.isEmpty()) {
            items.add("成人站（默认关闭）");
            items.addAll(Sources.ADULT);
        }
    }

    private void incrementMirrorCount(String key) {
        Integer cur = mirrorCounts.get(key);
        mirrorCounts.put(key, cur == null ? 1 : cur + 1);
    }

    void refresh() {
        build();
        notifyDataSetChanged();
    }

    /**
     * Redraws the rows that are on screen. A full notifyDataSetChanged would detach the
     * focused row and throw the D-pad back to the result grid.
     */
    void rebind() {
        if (list == null) {
            notifyDataSetChanged();
            return;
        }
        for (int i = 0; i < list.getChildCount(); i++) {
            RecyclerView.ViewHolder vh = list.getChildViewHolder(list.getChildAt(i));
            int pos = vh.getBindingAdapterPosition();
            if (pos != RecyclerView.NO_POSITION) {
                onBindViewHolder(vh, pos);
            }
        }
    }

    @Override
    public int getItemViewType(int position) {
        Object item = items.get(position);
        if (item == DOUBAN_ROW) {
            return TYPE_DOUBAN;
        }
        if (item == LIVE_ROW) {
            return TYPE_LIVE;
        }
        if (item == SCAN_ROW) {
            return TYPE_SCAN;
        }
        if (item == ALL_ROW) {
            return TYPE_ALL;
        }
        if (item == MIRROR_TOGGLE_ROW) {
            return TYPE_MIRROR_TOGGLE;
        }
        if (item == HISTORY_ROW) {
            return TYPE_HISTORY;
        }
        if (item == CATEGORY_ROW) {
            return TYPE_CATEGORY;
        }
        if (item == SYNC_ROW) {
            return TYPE_SYNC;
        }
        if (item == SETTINGS_ROW) {
            return TYPE_SETTINGS;
        }
        return item instanceof String ? TYPE_HEADER : TYPE_SOURCE;
    }

    @NonNull
    @Override
    public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        LayoutInflater inflater = LayoutInflater.from(parent.getContext());
        return new SourceVH(inflater.inflate(R.layout.item_source, parent, false));
    }

    @Override
    public void onBindViewHolder(@NonNull RecyclerView.ViewHolder holder, int position) {
        final SourceVH vh = (SourceVH) holder;
        Object item = items.get(position);
        if (item instanceof String) {
            vh.itemView.setAlpha(1.0f);
            vh.name.setText((String) item);
            vh.name.setTextColor(context.getColor(R.color.text_dim));
            vh.mark.setText("");
            vh.badge.setVisibility(View.GONE);
            vh.state.setVisibility(View.GONE);
            vh.itemView.setFocusable(false);
            vh.itemView.setClickable(false);
            vh.itemView.setNextFocusRightId(View.NO_ID);
            vh.itemView.setBackgroundResource(R.drawable.bg_source);
            vh.itemView.setOnClickListener(null);
            vh.itemView.setOnKeyListener(null);
            vh.state.setOnKeyListener(null);
            return;
        }
        vh.itemView.setFocusable(true);
        vh.itemView.setClickable(true);
        attachDrawerKeyListeners(vh);
        if (item == DOUBAN_ROW) {
            bindActionRow(vh, "豆瓣热门", "🔥", callbacks.isDoubanActive(), callbacks::onOpenDouban);
            return;
        }
        if (item == LIVE_ROW) {
            bindActionRow(vh, "电视直播", "📺", callbacks.isLiveActive(), callbacks::onOpenLive);
            return;
        }
        if (item == HISTORY_ROW) {
            bindActionRow(vh, "继续观看", "▶", callbacks.isHistoryActive(), callbacks::onOpenHistory);
            return;
        }
        if (item == CATEGORY_ROW) {
            bindActionRow(vh, "影视分类", "▦", callbacks.isCategoriesActive(), callbacks::onOpenCategories);
            return;
        }
        if (item == SCAN_ROW) {
            bindActionRow(vh, "手机扫码（搜片/配源）", "📱", false, callbacks::onOpenScanHelper);
            return;
        }
        if (item == SYNC_ROW) {
            bindActionRow(vh, "同步数据源", "↻", false, callbacks::onSync);
            return;
        }
        if (item == SETTINGS_ROW) {
            bindActionRow(vh, "实例设置", "⚙", false, callbacks::onSettings);
            return;
        }
        if (item == ALL_ROW) {
            bindActionRow(vh, "全部采集站（合并）", "全", callbacks.isAllSourcesActive(),
                    () -> callbacks.onSelect(null));
            return;
        }
        if (item == MIRROR_TOGGLE_ROW) {
            String label = (mirrorsExpanded ? "收起备用镜像 (" : "展开备用镜像 (") + mirrorCount + ")";
            bindActionRow(vh, label, mirrorsExpanded ? "▾" : "▸", false, () -> {
                mirrorsExpanded = !mirrorsExpanded;
                refresh();
                int togglePos = items.indexOf(MIRROR_TOGGLE_ROW);
                if (togglePos >= 0 && list != null) {
                    list.post(() -> {
                        RecyclerView.ViewHolder target = list.findViewHolderForAdapterPosition(togglePos);
                        if (target != null) {
                            target.itemView.requestFocus();
                        }
                    });
                }
            });
            return;
        }

        final Sources.Source s = (Sources.Source) item;
        vh.name.setText(s.isMirror() ? "↳ " + s.name : s.name);
        boolean on = Prefs.isEnabled(context, s);
        vh.mark.setText(on ? "✓" : "—");
        vh.mark.setTextColor(context.getColor(on ? R.color.ok : R.color.text_dim));
        vh.state.setVisibility(View.VISIBLE);
        vh.state.setText(on ? "开" : "关");
        vh.itemView.setNextFocusRightId(R.id.state);

        StringBuilder badgeSb = new StringBuilder();
        if (!s.qualityLabel.isEmpty()) {
            badgeSb.append(s.qualityLabel);
        }
        Integer mCount = mirrorCounts.get(s.key);
        if (mCount != null && mCount > 0) {
            if (badgeSb.length() > 0) {
                badgeSb.append(" · ");
            }
            badgeSb.append('+').append(mCount).append("镜像");
        }
        if (s.isUnhealthy()) {
            if (badgeSb.length() > 0) {
                badgeSb.append(" · ");
            }
            badgeSb.append("异常");
        }
        if (badgeSb.length() > 0) {
            vh.badge.setText(badgeSb.toString());
            vh.badge.setVisibility(View.VISIBLE);
            boolean highlightQuality = !s.isUnhealthy()
                    && ("4K".equals(s.qualityLabel) || "1080P".equals(s.qualityLabel));
            vh.badge.setTextColor(context.getColor(highlightQuality ? R.color.accent : R.color.text_dim));
        } else {
            vh.badge.setVisibility(View.GONE);
        }

        boolean sel = callbacks.isSourceSelected(s);
        vh.itemView.setAlpha(s.isUnhealthy() ? 0.5f : 1.0f);
        vh.name.setTextColor(context.getColor(
                sel ? R.color.accent : (s.isUnhealthy() ? R.color.text_dim : R.color.text)));
        vh.itemView.setBackgroundResource(sel ? R.drawable.bg_source_sel : R.drawable.bg_source);

        vh.state.setOnClickListener(v -> {
            boolean now = !Prefs.isEnabled(context, s);
            Prefs.setEnabled(context, s, now);
            vh.mark.setText(now ? "✓" : "—");
            vh.mark.setTextColor(context.getColor(now ? R.color.ok : R.color.text_dim));
            vh.state.setText(now ? "开" : "关");
            callbacks.onToggle(s, now);
        });
        vh.itemView.setOnClickListener(view -> callbacks.onSelect(s));
    }

    private void bindActionRow(SourceVH vh, String label, String mark, boolean active, Runnable action) {
        vh.itemView.setAlpha(1.0f);
        vh.name.setText(label);
        vh.mark.setText(mark);
        vh.mark.setTextColor(context.getColor(R.color.accent));
        vh.badge.setVisibility(View.GONE);
        vh.state.setVisibility(View.GONE);
        vh.state.setOnClickListener(null);
        vh.itemView.setNextFocusRightId(View.NO_ID);
        vh.itemView.setBackgroundResource(active ? R.drawable.bg_source_sel : R.drawable.bg_source);
        vh.name.setTextColor(context.getColor(active ? R.color.accent : R.color.text));
        vh.itemView.setOnClickListener(v -> action.run());
    }

    private void attachDrawerKeyListeners(final SourceVH vh) {
        vh.itemView.setOnKeyListener((v, keyCode, event) -> {
            if (event.getAction() != KeyEvent.ACTION_DOWN) {
                return false;
            }
            if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
                callbacks.onCloseDrawer();
                return true;
            }
            if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
                if (vh.state.getVisibility() == View.VISIBLE) {
                    vh.state.requestFocus();
                }
                return true;
            }
            if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                return handleDrawerDown(vh.getBindingAdapterPosition());
            }
            return false;
        });
        vh.state.setOnKeyListener((v, keyCode, event) -> {
            if (event.getAction() != KeyEvent.ACTION_DOWN) {
                return false;
            }
            if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
                vh.itemView.requestFocus();
                return true;
            }
            if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
                return true;
            }
            if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                return handleDrawerDown(vh.getBindingAdapterPosition());
            }
            return false;
        });
    }

    private boolean handleDrawerDown(int pos) {
        if (pos == RecyclerView.NO_POSITION || pos >= items.size() - 1) {
            return true;
        }
        int nextPos = pos + 1;
        if (items.get(nextPos) instanceof String) {
            int skipPos = nextPos + 1;
            if (skipPos < items.size() && list != null) {
                RecyclerView.ViewHolder nextVh = list.findViewHolderForAdapterPosition(skipPos);
                if (nextVh != null) {
                    nextVh.itemView.requestFocus();
                } else {
                    list.scrollToPosition(skipPos);
                    list.post(() -> {
                        RecyclerView.ViewHolder target = list.findViewHolderForAdapterPosition(skipPos);
                        if (target != null) {
                            target.itemView.requestFocus();
                        }
                    });
                }
            }
            return true;
        }
        return false;
    }

    @Override
    public int getItemCount() {
        return items.size();
    }

    static class SourceVH extends RecyclerView.ViewHolder {
        final TextView mark;
        final TextView name;
        final TextView badge;
        final TextView state;

        SourceVH(View v) {
            super(v);
            mark = v.findViewById(R.id.mark);
            name = v.findViewById(R.id.name);
            badge = v.findViewById(R.id.badge);
            state = v.findViewById(R.id.state);
        }
    }
}
