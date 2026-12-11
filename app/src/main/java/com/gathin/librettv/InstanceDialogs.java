package com.gathin.librettv;

import android.app.Activity;
import android.graphics.Typeface;
import android.text.InputType;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** Login and LibreTV instance configuration dialogs. */
final class InstanceDialogs {

    interface Host {
        void setStatusText(String text);

        void onLoginResult(boolean ok);

        void onSettingsSaved(boolean reloginStarted, boolean ok);

        void onSourcesCacheReapplied();

        void onLogoutCleared();

        void onSyncRequested();

        void onLoginDialogDismissed();
    }

    private InstanceDialogs() {
    }

    static void showLogin(Activity activity, Host host) {
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(activity, 2), dp(activity, 2), dp(activity, 2), dp(activity, 2));

        TextView label = new TextView(activity);
        label.setText("访问密码");
        label.setTextSize(12f);
        label.setTextColor(activity.getColor(R.color.text_dim));
        LinearLayout.LayoutParams labelLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        labelLp.bottomMargin = dp(activity, 6);
        box.addView(label, labelLp);

        final EditText input = TvDialogs.styleInput(activity, new EditText(activity));
        input.setSingleLine(true);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        input.setHint("输入 LibreTV 实例访问密码");
        box.addView(input, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TvDialogs.builder(activity)
                .title("登录 LibreTV 实例")
                .subtitle("实例 " + Server.activeBase()
                        + "：登录后由 NAS 代抓采集站（电视连不上的源也能用）；取消则电视直连采集站")
                .contentView(box)
                .widthDp(480)
                .positive("登录", () -> {
                    final String pwd = input.getText().toString();
                    host.setStatusText("正在登录实例…");
                    AppExecutors.network().execute(() -> {
                        final boolean ok = Server.login(pwd);
                        AppExecutors.postMain(() -> {
                            host.onLoginDialogDismissed();
                            if (activity.isFinishing() || activity.isDestroyed()) {
                                return;
                            }
                            host.onLoginResult(ok);
                        });
                    });
                })
                .negative("取消", host::onLoginDialogDismissed)
                .onCancel(host::onLoginDialogDismissed)
                .show();
        input.post(input::requestFocus);
    }

    static void showSettings(Activity activity, Host host) {
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(activity, 2);
        box.setPadding(pad, pad, pad, pad);

        // Four fields plus five switches are taller than a phone screen and close to the limit on
        // a TV, so the form scrolls instead of hiding the switches under the button bar.
        ScrollView scroll = new ScrollView(activity);
        scroll.setClipToPadding(false);
        scroll.addView(box, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        sectionHeader(activity, box, "连接与代理选项", false);
        // The switches come first: they are what gets changed, and on a short screen the addresses
        // below would otherwise push them out of sight.
        final CheckBox proxy = check(activity, box, "采集请求经实例代理（电视连不上的源由 NAS 代抓）", Server.viaProxy());
        final CheckBox play = check(activity, box, "播放直连失败时改走实例代理", Server.playFallback());
        final CheckBox playAlways = check(activity, box, "播放始终经实例代理（电视连不上播放 CDN 时用，占 NAS 带宽）", Server.playAlways());
        final CheckBox merge = check(activity, box, "同时保留内置 " + Sources.builtinSize() + " 个源", Server.mergeBuiltin());
        final CheckBox trust = check(activity, box, "信任实例证书（实例用自签证书时打开）", Server.trustCert());

        sectionHeader(activity, box, "实例地址与自定义直播源", true);
        final EditText lists = field(activity, box, "源清单地址（推荐「局域网二合一,公网主清单」，英文逗号分隔）", Server.sourcesUrlsRaw(), false, false);
        final EditText url = field(activity, box, "实例外网地址（代理与登录用）", Server.url(), false, false);
        final EditText alt = field(activity, box, "实例局域网地址（填了就优先走它）", Server.altUrl(), false, false);
        final EditText pwd = field(activity, box, "访问密码（留空保持当前密码）", "", true, false);
        pwd.setHint(!Server.password().isEmpty() ? "已保存密码，留空保持不变" : "输入访问密码（可留空）");
        final EditText liveUrls = field(activity, box, "自定义 M3U 直播源（逗号或换行分隔，支持 名称,URL）",
                Server.customLiveUrlsRaw(), false, true);

        TvDialogs.builder(activity)
                .title("LibreTV 实例")
                .subtitle("统一配置代理策略、服务端地址与自定义 M3U/TXT 直播源")
                .contentView(scroll)
                .widthDp(600)
                .positive("保存并同步", () -> {
                    Server.setSourcesUrls(lists.getText().toString());
                    Server.setUrls(url.getText().toString(), alt.getText().toString());
                    Server.setCustomLiveUrls(liveUrls.getText().toString());
                    Server.setViaProxy(proxy.isChecked());
                    Server.setPlayFallback(play.isChecked());
                    Server.setPlayAlways(playAlways.isChecked());
                    Server.setMergeBuiltin(merge.isChecked());
                    Server.setTrustCert(trust.isChecked());
                    // Re-apply the cached list right away: the merge switch changes what is shown
                    // even when the instance cannot be reached.
                    Sources.apply(Sources.decode(Prefs.store(activity).get(Server.K_REMOTE, "")),
                            Server.mergeBuiltin());
                    Prefs.sync(activity);
                    Prefs.loadLiveSources(activity);
                    host.onSourcesCacheReapplied();
                    String p = pwd.getText().toString();
                    if (!p.isEmpty()) {
                        AppExecutors.network().execute(() -> {
                            final boolean ok = Server.login(p);
                            AppExecutors.postMain(() -> {
                                if (activity.isFinishing() || activity.isDestroyed()) {
                                    return;
                                }
                                host.onSettingsSaved(true, ok);
                                if (ok) {
                                    host.onSyncRequested();
                                }
                            });
                        });
                    } else {
                        host.onSyncRequested();
                    }
                })
                .neutral("清除登录", true, () -> {
                    Server.logout();
                    host.onLogoutCleared();
                })
                .negative("取消", null)
                .show();
    }

    private static void sectionHeader(Activity activity, LinearLayout box, String title, boolean topGap) {
        TextView h = new TextView(activity);
        h.setText(title);
        h.setTextSize(12f);
        h.setTypeface(null, Typeface.BOLD);
        h.setTextColor(activity.getColor(R.color.accent));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = topGap ? dp(activity, 10) : 0;
        lp.bottomMargin = dp(activity, 8);
        box.addView(h, lp);
    }

    private static EditText field(Activity activity, LinearLayout box, String label, String value,
                                  boolean password, boolean multiline) {
        TextView caption = new TextView(activity);
        caption.setText(label);
        caption.setTextSize(12f);
        caption.setTextColor(activity.getColor(R.color.text_dim));
        LinearLayout.LayoutParams capLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        capLp.bottomMargin = dp(activity, 4);
        box.addView(caption, capLp);

        EditText input = TvDialogs.styleInput(activity, new EditText(activity));
        input.setText(value);
        input.setSingleLine(!multiline);
        if (multiline) {
            input.setMaxLines(4);
            input.setMinHeight(dp(activity, 76));
            input.setGravity(Gravity.TOP | Gravity.START);
        }
        if (password) {
            input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        }
        LinearLayout.LayoutParams inLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        inLp.bottomMargin = dp(activity, 10);
        box.addView(input, inLp);
        return input;
    }

    private static CheckBox check(Activity activity, LinearLayout box, String label, boolean checked) {
        CheckBox c = TvDialogs.styleCheckBox(activity, new CheckBox(activity));
        c.setText(label);
        c.setChecked(checked);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(activity, 6);
        box.addView(c, lp);
        return c;
    }

    private static int dp(Activity activity, int px) {
        return (int) (px * activity.getResources().getDisplayMetrics().density);
    }
}
