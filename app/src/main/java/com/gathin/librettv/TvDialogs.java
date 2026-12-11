package com.gathin.librettv;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.util.DisplayMetrics;
import android.view.KeyEvent;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.TextView;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatDialog;
import androidx.core.widget.CompoundButtonCompat;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

/**
 * Unified TV-friendly dialog builder backed by {@link AppCompatDialog} and dark custom chrome so
 * every dialog across the app matches the main surface, button hierarchy, and gold D-pad focus
 * ring without falling back to stock system alert dialogs.
 */
final class TvDialogs {

    interface OnItemClick {
        void onClick(int index);
    }

    private TvDialogs() {
    }

    static Builder builder(Context context) {
        return new Builder(context);
    }

    /** Styles a dynamically constructed {@link EditText} to match {@code R.style.LibreTv_Input}. */
    static EditText styleInput(Context context, EditText input) {
        input.setBackgroundResource(R.drawable.bg_input);
        input.setTextColor(context.getColor(R.color.text));
        input.setHintTextColor(context.getColor(R.color.text_dim));
        input.setTextSize(14f);
        input.setMinHeight(dp(context, 42));
        input.setPadding(dp(context, 14), dp(context, 8), dp(context, 14), dp(context, 8));
        return input;
    }

    /** Styles a dynamically constructed {@link CheckBox} as a focusable dark settings row. */
    static CheckBox styleCheckBox(Context context, CheckBox box) {
        box.setBackgroundResource(R.drawable.bg_check_row);
        box.setTextColor(context.getColor(R.color.text));
        box.setTextSize(13f);
        box.setFocusable(true);
        box.setPadding(dp(context, 12), dp(context, 10), dp(context, 12), dp(context, 10));
        int[][] states = new int[][]{
                new int[]{android.R.attr.state_checked},
                new int[]{}
        };
        int[] colors = new int[]{
                context.getColor(R.color.accent),
                context.getColor(R.color.text_dim)
        };
        CompoundButtonCompat.setButtonTintList(box, new ColorStateList(states, colors));
        return box;
    }

    static int dp(Context context, int dp) {
        return Math.round(dp * context.getResources().getDisplayMetrics().density);
    }

    static final class Builder {
        private final Context context;
        private String title = "";
        private String subtitle = "";
        private View customView;
        private String[] items;
        private int selectedIndex = -1;
        private OnItemClick itemListener;
        private String positiveLabel;
        private Runnable positiveAction;
        private String negativeLabel;
        private Runnable negativeAction;
        private String neutralLabel;
        private boolean neutralDanger;
        private Runnable neutralAction;
        private int widthDp = 460;
        private boolean widthExplicit;
        private Runnable cancelListener;
        private Runnable dismissListener;

        private Builder(Context context) {
            this.context = context;
        }

        Builder title(String title) {
            this.title = title == null ? "" : title;
            return this;
        }

        Builder subtitle(String subtitle) {
            this.subtitle = subtitle == null ? "" : subtitle;
            return this;
        }

        Builder contentView(View view) {
            this.customView = view;
            if (!widthExplicit) {
                this.widthDp = 580;
            }
            return this;
        }

        Builder items(String[] labels, OnItemClick listener) {
            return items(labels, -1, listener);
        }

        Builder items(String[] labels, int selectedIndex, OnItemClick listener) {
            this.items = labels;
            this.selectedIndex = selectedIndex;
            this.itemListener = listener;
            return this;
        }

        Builder positive(String label, Runnable action) {
            this.positiveLabel = label;
            this.positiveAction = action;
            return this;
        }

        Builder negative(String label, Runnable action) {
            this.negativeLabel = label;
            this.negativeAction = action;
            return this;
        }

        Builder neutral(String label, boolean danger, Runnable action) {
            this.neutralLabel = label;
            this.neutralDanger = danger;
            this.neutralAction = action;
            return this;
        }

        Builder widthDp(int widthDp) {
            this.widthDp = widthDp;
            this.widthExplicit = true;
            return this;
        }

        Builder onCancel(Runnable listener) {
            this.cancelListener = listener;
            return this;
        }

        Builder onDismiss(Runnable listener) {
            this.dismissListener = listener;
            return this;
        }

        AppCompatDialog create() {
            final AppCompatDialog dialog = new AppCompatDialog(context, R.style.Theme_LibreTv_Dialog);
            dialog.supportRequestWindowFeature(Window.FEATURE_NO_TITLE);
            View root = LayoutInflater.from(context).inflate(R.layout.dialog_tv_shell, null);
            dialog.setContentView(root);

            DisplayMetrics dm = context.getResources().getDisplayMetrics();
            int maxWidth = Math.min(dp(context, widthDp), Math.round(dm.widthPixels * 0.88f));
            int screenCap = Math.round(dm.heightPixels * 0.56f);
            int chromeReserve = dm.heightPixels - dp(context, 225);
            int maxBodyHeight = Math.max(dp(context, 120), Math.min(screenCap, chromeReserve));

            TextView titleView = root.findViewById(R.id.dialog_title);
            TextView subtitleView = root.findViewById(R.id.dialog_subtitle);
            View headerView = root.findViewById(R.id.dialog_header);
            View headerDivider = root.findViewById(R.id.dialog_header_divider);
            MaxHeightFrameLayout body = root.findViewById(R.id.dialog_body);
            View footerDivider = root.findViewById(R.id.dialog_footer_divider);
            View actionsBar = root.findViewById(R.id.dialog_actions);
            Button neutralBtn = root.findViewById(R.id.dialog_btn_neutral);
            Button negativeBtn = root.findViewById(R.id.dialog_btn_negative);
            Button positiveBtn = root.findViewById(R.id.dialog_btn_positive);

            body.setMaxHeight(maxBodyHeight);

            boolean hasTitle = !title.isEmpty();
            boolean hasSubtitle = !subtitle.isEmpty();
            if (hasTitle) {
                titleView.setText(title);
                titleView.setVisibility(View.VISIBLE);
            } else {
                titleView.setVisibility(View.GONE);
            }
            if (hasSubtitle) {
                subtitleView.setText(subtitle);
                subtitleView.setVisibility(View.VISIBLE);
            } else {
                subtitleView.setVisibility(View.GONE);
            }
            headerView.setVisibility((hasTitle || hasSubtitle) ? View.VISIBLE : View.GONE);
            headerDivider.setVisibility((hasTitle || hasSubtitle) ? View.VISIBLE : View.GONE);

            RecyclerView listView = null;
            if (customView != null) {
                if (customView.getParent() instanceof ViewGroup) {
                    ((ViewGroup) customView.getParent()).removeView(customView);
                }
                body.addView(customView, new ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            } else if (items != null && items.length > 0) {
                listView = new RecyclerView(context);
                listView.setClipToPadding(false);
                listView.setOverScrollMode(View.OVER_SCROLL_IF_CONTENT_SCROLLS);
                listView.setItemAnimator(null);
                LinearLayoutManager lm = new LinearLayoutManager(context);
                listView.setLayoutManager(lm);
                listView.setAdapter(new OptionAdapter(listView, items, selectedIndex, index -> {
                    dialog.dismiss();
                    if (itemListener != null) {
                        itemListener.onClick(index);
                    }
                }));
                body.addView(listView, new ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                int focusTarget = (selectedIndex >= 0 && selectedIndex < items.length) ? selectedIndex : 0;
                lm.scrollToPositionWithOffset(focusTarget, dp(context, 48));
            }

            boolean hasAnyAction = false;
            if (neutralLabel != null && !neutralLabel.isEmpty()) {
                hasAnyAction = true;
                neutralBtn.setVisibility(View.VISIBLE);
                neutralBtn.setText(neutralLabel);
                if (neutralDanger) {
                    neutralBtn.setBackgroundResource(R.drawable.bg_btn_danger);
                    neutralBtn.setTextColor(context.getColor(R.color.bad));
                }
                neutralBtn.setOnClickListener(v -> {
                    dialog.dismiss();
                    if (neutralAction != null) {
                        neutralAction.run();
                    }
                });
            }
            if (negativeLabel != null && !negativeLabel.isEmpty()) {
                hasAnyAction = true;
                negativeBtn.setVisibility(View.VISIBLE);
                negativeBtn.setText(negativeLabel);
                negativeBtn.setOnClickListener(v -> {
                    dialog.dismiss();
                    if (negativeAction != null) {
                        negativeAction.run();
                    }
                });
            }
            if (positiveLabel != null && !positiveLabel.isEmpty()) {
                hasAnyAction = true;
                positiveBtn.setVisibility(View.VISIBLE);
                positiveBtn.setText(positiveLabel);
                positiveBtn.setOnClickListener(v -> {
                    dialog.dismiss();
                    if (positiveAction != null) {
                        positiveAction.run();
                    }
                });
            }
            footerDivider.setVisibility(hasAnyAction ? View.VISIBLE : View.GONE);
            actionsBar.setVisibility(hasAnyAction ? View.VISIBLE : View.GONE);

            if (cancelListener != null) {
                dialog.setOnCancelListener(d -> cancelListener.run());
            }
            if (dismissListener != null) {
                dialog.setOnDismissListener(d -> dismissListener.run());
            }

            Window w = dialog.getWindow();
            if (w != null) {
                w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
                w.setLayout(maxWidth, ViewGroup.LayoutParams.WRAP_CONTENT);
            }
            dialog.setOnShowListener(d -> {
                Window shownWindow = dialog.getWindow();
                if (shownWindow != null) {
                    shownWindow.setLayout(maxWidth, ViewGroup.LayoutParams.WRAP_CONTENT);
                }
            });

            final RecyclerView focusList = listView;
            final int focusPos = (items != null && selectedIndex >= 0 && selectedIndex < items.length)
                    ? selectedIndex
                    : 0;
            if (focusList != null) {
                focusList.post(() -> {
                    RecyclerView.ViewHolder vh = focusList.findViewHolderForAdapterPosition(focusPos);
                    if (vh != null) {
                        vh.itemView.requestFocus();
                    }
                });
            }

            return dialog;
        }

        AppCompatDialog show() {
            AppCompatDialog dialog = create();
            dialog.show();
            Window w = dialog.getWindow();
            if (w != null) {
                DisplayMetrics dm = context.getResources().getDisplayMetrics();
                int maxWidth = Math.min(dp(context, widthDp), Math.round(dm.widthPixels * 0.88f));
                w.setLayout(maxWidth, ViewGroup.LayoutParams.WRAP_CONTENT);
            }
            return dialog;
        }
    }

    private static final class OptionAdapter extends RecyclerView.Adapter<OptionAdapter.VH> {
        private final RecyclerView list;
        private final String[] labels;
        private final int selectedIndex;
        private final OnItemClick onClick;

        OptionAdapter(RecyclerView list, String[] labels, int selectedIndex, OnItemClick onClick) {
            this.list = list;
            this.labels = labels;
            this.selectedIndex = selectedIndex;
            this.onClick = onClick;
        }

        @NonNull
        @Override
        public VH onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            View v = LayoutInflater.from(parent.getContext())
                    .inflate(R.layout.item_dialog_option, parent, false);
            return new VH(v);
        }

        @Override
        public void onBindViewHolder(@NonNull VH holder, int position) {
            boolean selected = position == selectedIndex;
            Context ctx = holder.itemView.getContext();
            holder.itemView.setSelected(selected);
            holder.mark.setVisibility(selected ? View.VISIBLE : View.GONE);
            holder.label.setText(labels[position]);
            holder.label.setTextColor(ctx.getColor(selected ? R.color.accent : R.color.text));
            holder.label.setTypeface(null, selected ? Typeface.BOLD : Typeface.NORMAL);
            holder.itemView.setOnClickListener(v -> {
                int pos = holder.getBindingAdapterPosition();
                if (pos != RecyclerView.NO_POSITION && onClick != null) {
                    onClick.onClick(pos);
                }
            });
            holder.itemView.setOnKeyListener((v, keyCode, event) -> {
                if (event.getAction() != KeyEvent.ACTION_DOWN) {
                    return false;
                }
                int pos = holder.getBindingAdapterPosition();
                if (pos == RecyclerView.NO_POSITION) {
                    return false;
                }
                if (keyCode == KeyEvent.KEYCODE_DPAD_UP) {
                    if (pos > 0) {
                        focusOption(pos - 1);
                    }
                    return true;
                }
                if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                    if (pos + 1 < getItemCount()) {
                        focusOption(pos + 1);
                        return true;
                    }
                    return false;
                }
                return false;
            });
        }

        private void focusOption(int position) {
            if (list == null || position < 0 || position >= getItemCount()) {
                return;
            }
            RecyclerView.ViewHolder vh = list.findViewHolderForAdapterPosition(position);
            if (vh != null) {
                vh.itemView.requestFocus();
                return;
            }
            list.scrollToPosition(position);
            list.post(() -> {
                RecyclerView.ViewHolder target = list.findViewHolderForAdapterPosition(position);
                if (target != null) {
                    target.itemView.requestFocus();
                }
            });
        }

        @Override
        public int getItemCount() {
            return labels == null ? 0 : labels.length;
        }

        static final class VH extends RecyclerView.ViewHolder {
            final TextView mark;
            final TextView label;

            VH(View itemView) {
                super(itemView);
                mark = itemView.findViewById(R.id.option_mark);
                label = itemView.findViewById(R.id.option_label);
            }
        }
    }
}
