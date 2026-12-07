package com.pandaword;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.inputmethod.InputMethodManager;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.InputStream;
import java.net.URL;
import java.net.URLConnection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static com.pandaword.PandaApi.json;
import static com.pandaword.PandaApi.string;

public final class MainActivity extends Activity {
    private static final int MATCH = ViewGroup.LayoutParams.MATCH_PARENT;
    private static final int WRAP = ViewGroup.LayoutParams.WRAP_CONTENT;
    private static final String IMAGE_HOST = "https://lemoncity.oss-cn-shanghai.aliyuncs.com/";
    private static final String DEFAULT_AVATAR = IMAGE_HOST + "avatar/avater01.png";
    private static final String FAILURE = "操作失败，请重试";

    interface Work { void run() throws Exception; }
    interface Action { void accept(String value) throws Exception; }

    private final ExecutorService requests = Executors.newSingleThreadExecutor();
    private final ExecutorService images = Executors.newFixedThreadPool(2);
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Map<String, Bitmap> imageCache = new HashMap<>();
    private final Set<Integer> expanded = new LinkedHashSet<>();
    private final Set<Integer> selected = new LinkedHashSet<>();
    private final Map<String, JSONObject> palettes = new HashMap<>();
    private PandaApi api;
    private Study study;
    private SharedPreferences prefs;
    private JSONObject palette;
    private JSONArray groups = new JSONArray();
    private JSONArray words = new JSONArray();
    private FrameLayout screen;
    private LinearLayout root;
    private TextView banner;
    private TextView sendCode;
    private MediaPlayer player;
    private int tab, authMode;
    private boolean ready, busy, dark, revealed, editing, dictionaries, agreed;
    private boolean privacy, registrationPrivacy, vipPage;
    private String mobile = "", username = "", password = "", repeat = "", code = "";
    private String bookTitle = "", translation = "", notice = "";
    private long sendDeadline;
    private final Runnable clearNotice = () -> {
        notice = "";
        if (banner != null) banner.setVisibility(View.GONE);
    };
    private final Runnable countdown = new Runnable() {
        public void run() {
            int seconds = secondsLeft();
            if (sendCode != null) {
                sendCode.setText(seconds > 0 ? seconds + "秒后重试" : "发送验证码");
                enabled(sendCode, seconds == 0);
            }
            if (seconds > 0) main.postDelayed(this, 1000);
        }
    };

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        prefs = getSharedPreferences("settings", MODE_PRIVATE);
        dark = prefs.getBoolean("dark", false);
        api = new PandaApi(prefs);
        study = new Study(this, api);
        try (InputStream base = getAssets().open("base.json"); InputStream night = getAssets().open("dark.json")) {
            palettes.put("base", new JSONObject(PandaApi.readText(base)));
            palettes.put("dark", new JSONObject(PandaApi.readText(night)));
        } catch (Exception e) {
            throw new IllegalStateException("Missing appearance resources", e);
        }
        execute(() -> {
            try { api.init(); } finally { ready = true; }
            if (!api.token.isEmpty()) loadStudy(false);
        }, FAILURE, null);
    }

    private boolean loggedIn() { return !api.token.isEmpty(); }
    private int secondsLeft() {
        return (int) Math.max(0, (sendDeadline - android.os.SystemClock.elapsedRealtime() + 999) / 1000);
    }

    private void execute(Work work, String fallback, Runnable success) {
        if (busy) return;
        hideKeyboard();
        busy = true;
        render();
        requests.execute(() -> {
            Exception failure = null;
            try { work.run(); } catch (Exception e) { failure = e; }
            Exception result = failure;
            main.post(() -> {
                if (isDestroyed()) return;
                busy = false;
                if (!loggedIn()) resetAccountView();
                if (result == null && success != null) success.run();
                render();
                if (result != null) showNotice(displayError(result, fallback));
            });
        });
    }

    private void execute(Work work) { execute(work, FAILURE, null); }
    private String displayError(Exception failure, String fallback) {
        String message = failure.getMessage();
        return message != null && message.matches("(?s).*[\\u4e00-\\u9fff].*") ? message : fallback;
    }

    private void showNotice(String message) {
        main.removeCallbacks(clearNotice);
        notice = message;
        if (banner != null) {
            banner.setText(message);
            banner.setVisibility(View.VISIBLE);
        }
        main.postDelayed(clearNotice, 3000);
    }

    private void hideKeyboard() {
        View focused = getCurrentFocus();
        if (focused != null) getSystemService(InputMethodManager.class)
            .hideSoftInputFromWindow(focused.getWindowToken(), 0);
    }

    private void render() {
        palette = palettes.get(dark ? "dark" : "base");
        sendCode = null;
        boolean document = privacy || vipPage;
        int pageColor = color(loggedIn() && tab == 0 && !document ? "study_background" : "page_background");
        screen = new FrameLayout(this);
        screen.setBackgroundColor(pageColor);
        View navigationInset = new View(this);
        navigationInset.setBackgroundColor(color("navigation_background"));
        screen.addView(navigationInset, new FrameLayout.LayoutParams(MATCH, 0, Gravity.BOTTOM));
        root = column(0);
        screen.addView(root, new FrameLayout.LayoutParams(MATCH, MATCH));
        setContentView(screen);
        getWindow().getDecorView().setSystemUiVisibility(dark ? 0
            : View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
        getWindow().setStatusBarColor(pageColor);
        getWindow().setNavigationBarColor(loggedIn() && !document ? color("navigation_background") : pageColor);
        // Target 35 draws edge to edge. Reserve the safe area and let the navigation background fill it.
        if (android.os.Build.VERSION.SDK_INT >= 35) {
            screen.setOnApplyWindowInsetsListener((view, insets) -> {
                android.graphics.Insets bars = insets.getInsets(WindowInsets.Type.systemBars()
                    | WindowInsets.Type.displayCutout());
                int ime = insets.getInsets(WindowInsets.Type.ime()).bottom;
                root.setPadding(bars.left, bars.top, bars.right, Math.max(bars.bottom, ime));
                FrameLayout.LayoutParams overlay = (FrameLayout.LayoutParams) banner.getLayoutParams();
                overlay.topMargin = bars.top + dp(8);
                banner.setLayoutParams(overlay);
                FrameLayout.LayoutParams strip = (FrameLayout.LayoutParams) navigationInset.getLayoutParams();
                strip.height = loggedIn() && !document && ime == 0 ? bars.bottom : 0;
                navigationInset.setLayoutParams(strip);
                return insets;
            });
        }

        if (document) {
            documentView();
        } else {
            if (busy) addCentered(root, spinner(), 32, 32, 0);
            ScrollView scroll = new ScrollView(this) {
                @Override protected void onMeasure(int widthSpec, int heightSpec) {
                    int bottom = !loggedIn() && ready && !busy ? MeasureSpec.getSize(heightSpec) / 10 : 0;
                    if (getPaddingBottom() != bottom) setPadding(0, 0, 0, bottom);
                    super.onMeasure(widthSpec, heightSpec);
                }
            };
            scroll.setVerticalScrollBarEnabled(false);
            scroll.setFillViewport(true);
            root.addView(scroll, new LinearLayout.LayoutParams(MATCH, 0, 1));
            if (!ready || busy) {
                LinearLayout loading = column(0);
                loading.setGravity(Gravity.TOP | Gravity.CENTER_HORIZONTAL);
                FrameLayout box = new FrameLayout(this);
                box.addView(spinner(), new FrameLayout.LayoutParams(dp(32), dp(32), Gravity.CENTER));
                loading.addView(box, lp(MATCH, 400));
                scroll.addView(loading);
            } else if (!loggedIn()) {
                scroll.addView(authView(), new ScrollView.LayoutParams(MATCH, WRAP));
            } else if (tab == 0) {
                LinearLayout studyContent = studyView();
                scroll.addView(studyContent, new ScrollView.LayoutParams(MATCH, WRAP));
                if (study.current() != null && !revealed) scroll.setOnClickListener(v -> reveal());
            } else {
                scroll.addView(tab == 1 ? libraryView() : accountView(), new ScrollView.LayoutParams(MATCH, WRAP));
            }

            if (loggedIn()) {
                if (tab == 0 && study.loaded && study.current() != null) root.addView(studyActions());
                if (tab == 1 && bookTitle.isEmpty()) footer("自定义词书网址：http://47.97.107.100:8055", 11, 36, "text_caption");
                if (tab == 2) footer("官网：www.redfox18.com", 12, 26, "text_subtle");
                root.addView(navigation());
            }
        }

        banner = label(notice, 14, "text_primary");
        banner.setPadding(dp(14), dp(14), dp(14), dp(14));
        banner.setBackground(shape("notice_surface", 12));
        banner.setElevation(dp(4));
        banner.setVisibility(notice.isEmpty() ? View.GONE : View.VISIBLE);
        FrameLayout.LayoutParams alert = new FrameLayout.LayoutParams(MATCH, WRAP, Gravity.TOP);
        alert.setMargins(dp(16), dp(8), dp(16), 0);
        screen.addView(banner, alert);
        screen.requestApplyInsets();
    }

    private LinearLayout authView() {
        LinearLayout form = column(16);
        form.setGravity(Gravity.CENTER);
        form.setPadding(dp(40), dp(20), dp(40), dp(20));
        ImageView logo = remoteImage(IMAGE_HOST + "logo/firefox_word.png", 0);
        LinearLayout.LayoutParams logoSize = lp(66, 66);
        logoSize.bottomMargin = dp(16);
        form.addView(logo, logoSize);

        form.addView(input("请输入手机号", mobile, InputType.TYPE_CLASS_PHONE, value -> mobile = value), lp(MATCH, 48));
        if (authMode == 1) form.addView(input("请输入用户名", username, 1, value -> username = value), lp(MATCH, 48));
        int passwordType = InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD;
        form.addView(input("请输入密码", password, passwordType, value -> password = value), lp(MATCH, 48));
        if (authMode != 0) {
            form.addView(input("确认密码", repeat, passwordType, value -> repeat = value), lp(MATCH, 48));
            LinearLayout codeRow = row();
            codeRow.addView(input("验证码", code, 1, value -> code = value), weight(44));
            int seconds = secondsLeft();
            sendCode = button(seconds > 0 ? seconds + "秒后重试" : "发送验证码", 12,
                "teal_text", "teal_tint", 10, 14, v -> requestCode());
            LinearLayout.LayoutParams codeSize = lp(WRAP, 36);
            codeSize.leftMargin = dp(8);
            codeRow.addView(sendCode, codeSize);
            enabled(sendCode, seconds == 0);
            form.addView(codeRow, lp(MATCH, WRAP));
        }
        String action = authMode == 0 ? "登陆" : authMode == 1 ? "注册" : "修改密码";
        TextView submit = button(action, 16, "white", "button_login", 4, 0, v -> authenticate());
        LinearLayout.LayoutParams submitSize = lp(MATCH, 48);
        submitSize.topMargin = dp(16);
        form.addView(submit, submitSize);
        if (authMode == 0) {
            authLink(form, "立即注册", () -> { registrationPrivacy = true; privacy = true; render(); }, 14);
            authLink(form, "忘记密码", () -> { authMode = 2; render(); }, 14);
        } else {
            authLink(form, "已有账号去登陆", () -> { authMode = 0; render(); }, 0);
        }
        return form;
    }

    private void authLink(LinearLayout parent, String name, Runnable action, int top) {
        TextView link = label(name, 12, "text_secondary");
        link.setOnClickListener(v -> { hideKeyboard(); action.run(); });
        LinearLayout.LayoutParams size = lp(WRAP, WRAP);
        size.topMargin = dp(top);
        parent.addView(link, size);
    }

    private void authenticate() {
        int mode = authMode;
        execute(() -> {
            if (!mobile.matches("\\d{11}") || password.length() < 6) {
                throw new Exception("请输入11位手机号和至少6位密码");
            }
            if (mode != 0 && !password.equals(repeat)) throw new Exception("两次密码输入不一致");
            if (mode == 1 && username.trim().isEmpty()) throw new Exception("请输入用户名");
            if (mode != 0 && (code.isEmpty() || (mode == 1 && !agreed))) {
                throw new Exception("请同意隐私政策并输入验证码");
            }
            JSONObject payload = json("mobile", PandaApi.encrypt(mobile), "password", PandaApi.encrypt(password));
            if (mode != 0) payload.put("verificationCode", code);
            if (mode == 1) {
                payload.put("username", username);
                payload.put("roles", "editor");
                payload.put("avatar", DEFAULT_AVATAR);
            }
            if (mode == 0) {
                Object token = api.post("user/login", payload);
                if (!(token instanceof String) || ((String) token).isEmpty()) {
                    throw new Exception("登录未返回有效凭证");
                }
                api.saveToken((String) token);
                password = "";
                loadStudy(false);
            } else {
                api.post(mode == 1 ? "user/register" : "user/change/password", payload);
            }
        }, FAILURE, mode == 0 ? null : () -> {
            authMode = 0;
            showNotice("操作成功，请登录");
        });
    }

    private void requestCode() {
        if (secondsLeft() > 0) return;
        execute(() -> {
            if (!mobile.matches("\\d{11}")) throw new Exception("请输入11位手机号");
            api.post("user/sendCode", json("mobile", PandaApi.encrypt(mobile)));
        }, FAILURE, () -> {
            sendDeadline = android.os.SystemClock.elapsedRealtime() + 60000;
            main.removeCallbacks(countdown);
            main.post(countdown);
            showNotice("验证码已发送");
        });
    }

    private void loadStudy(boolean refresh) throws Exception {
        JSONArray prior = study.queue;
        try {
            if (study.load(refresh)) main.post(() -> showNotice("学习记录已同步"));
        } finally {
            if (prior != study.queue) resetWordView();
        }
    }

    private void resetWordView() {
        revealed = false;
        editing = false;
        dictionaries = false;
    }

    private void syncStudy() throws Exception {
        if (study.sync()) main.post(() -> showNotice("学习记录已同步"));
    }

    private void resetAccountView() {
        if (!study.loaded && tab == 0 && groups.length() == 0 && words.length() == 0
            && study.user.length() == 0) return;
        study.reset();
        tab = 0;
        bookTitle = "";
        groups = new JSONArray();
        words = new JSONArray();
        selected.clear();
        expanded.clear();
        resetWordView();
        releasePlayer();
    }

    private LinearLayout studyView() {
        LinearLayout panel = column(10);
        panel.setGravity(Gravity.CENTER_HORIZONTAL);
        pad(panel, 16);
        if (!study.loaded) {
            TextView retry = label("学习记录尚未加载，请点击重试", 16, "text_caption");
            pad(retry, 32);
            retry.setOnClickListener(v -> execute(() -> loadStudy(false)));
            panel.addView(retry);
            return panel;
        }
        JSONObject word = study.current();
        if (word == null) {
            ImageView completed = new ImageView(this);
            completed.setImageResource(R.drawable.mission_complete);
            addCentered(panel, completed, 180, 180, 80);
            panel.addView(label("任务完成", 24, "teal"));
            if (study.syncPending) {
                panel.addView(label("学习记录已保存在本机，等待上传", 14, "text_caption"));
                panel.addView(button("重试上传", 13, "teal_text", "teal_tint", 10, 14,
                    v -> execute(this::syncStudy, "上传失败，学习记录已保存在本机", null)), lp(WRAP, 36));
            }
            return panel;
        }
        JSONObject vocabulary = word.optJSONObject("vocabulary");
        TextView title = label(string(word, "word"), 26, "study_green");
        title.setTypeface(null, Typeface.BOLD);
        addCentered(panel, title, WRAP, WRAP, 8);
        LinearLayout sound = row();
        add(sound, label("美[" + string(vocabulary, "usPhonetic") + "]", 16, "text_secondary"), WRAP, WRAP, 0);
        ImageView speaker = icon(R.drawable.speaker, "study_green", "播放单词发音", v -> pronounce(word));
        speaker.setBackground(clickableShape("speaker_surface", 18));
        pad(speaker, 6);
        add(sound, speaker, 36, 36, 12);
        panel.addView(sound, lp(WRAP, 36));
        if (!revealed) {
            TextView hint = label("点击查看释义", 16, "text_muted");
            hint.setGravity(Gravity.CENTER);
            hint.setOnClickListener(v -> reveal());
            panel.setOnClickListener(v -> reveal());
            panel.addView(hint, lp(MATCH, 180));
            return panel;
        }

        LinearLayout personal = row();
        personal.addView(label("个人", 16, "teal"), weight(WRAP));
        LinearLayout tools = column(2);
        ImageView edit = icon(R.drawable.edit_definition, "teal", "编辑释义", v -> {
            translation = string(word, "translation");
            editing = !editing;
            render();
        });
        ImageView dictionary = icon(R.drawable.dictionary, "teal", "查词典", v -> {
            dictionaries = !dictionaries;
            render();
        });
        pad(edit, 4);
        pad(dictionary, 4);
        tools.addView(edit, lp(30, 26));
        tools.addView(dictionary, lp(30, 26));
        personal.addView(tools);
        panel.addView(personal, lp(MATCH, WRAP));
        String custom = string(word, "translation");
        if (!custom.isEmpty()) line(panel, custom, 16, "text_primary");
        JSONObject dictionaryData;
        try { dictionaryData = new JSONObject(string(vocabulary, "content")); }
        catch (Exception e) { dictionaryData = new JSONObject(); }
        JSONObject basic = dictionaryData.optJSONObject("basic");
        line(panel, "官方", 16, "teal");
        line(panel, joined(basic == null ? null : basic.optJSONArray("explains"), "\n"), 18, "text_primary");
        line(panel, "例句", 16, "teal");
        line(panel, string(vocabulary, "sentence").replaceAll("<[^>]+>", ""), 16, "text_primary");
        line(panel, "短语", 16, "teal");
        StringBuilder phrases = new StringBuilder();
        JSONArray web = dictionaryData.optJSONArray("web");
        if (web != null) {
            for (int i = 0; i < web.length(); i++) {
                JSONObject entry = web.optJSONObject(i);
                if (entry == null) continue;
                if (phrases.length() > 0) phrases.append('\n');
                phrases.append(string(entry, "key")).append('：').append(joined(entry.optJSONArray("value"), "；"));
            }
        }
        line(panel, phrases.toString(), 16, "text_primary");
        if (editing) {
            panel.addView(input("自定义释义", translation, InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE,
                value -> translation = value), lp(MATCH, 88));
            LinearLayout edits = row();
            add(edits, smallSecondary("取消", v -> { hideKeyboard(); editing = false; render(); }), WRAP, 36, 0);
            add(edits, button("确定", 14, "teal_text", "teal_tint", 10, 20, v ->
                execute(() -> study.saveTranslation(translation), FAILURE, () -> {
                    editing = false;
                    showNotice("释义已保存");
                })), WRAP, 36, 20);
            panel.addView(edits);
        }
        if (dictionaries) {
            LinearLayout links = row();
            dictionaryLink(links, "金山", "https://m.iciba.com/", word, 0);
            dictionaryLink(links, "欧路", "https://dict.eudic.net/mdicts/en/", word, 24);
            dictionaryLink(links, "有道", "https://m.youdao.com/dict?le=eng&q=", word, 24);
            panel.addView(links);
        }
        return panel;
    }

    private void dictionaryLink(LinearLayout row, String name, String base, JSONObject word, int gap) {
        TextView link = label(name, 16, "teal");
        link.setOnClickListener(v -> {
            dictionaries = false;
            render();
            try {
                startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(base + Uri.encode(string(word, "word")))));
            } catch (Exception e) { showNotice("无法打开词典"); }
        });
        add(row, link, WRAP, WRAP, gap);
    }

    private String joined(JSONArray values, String delimiter) {
        StringBuilder out = new StringBuilder();
        if (values != null) for (int i = 0; i < values.length(); i++) {
            if (i > 0) out.append(delimiter);
            out.append(values.optString(i, ""));
        }
        return out.toString();
    }

    private void reveal() {
        if (busy || revealed || study.current() == null) return;
        revealed = true;
        pronounce(study.current());
    }

    private void pronounce(JSONObject word) {
        execute(() -> {
            try {
                Object response = api.post("userWordRecord/soundMark",
                    json("soundMark", "AmericanEnglishMp3/" + word.getString("word") + "_us.mp3"));
                if (response instanceof String && !((String) response).isEmpty()) {
                    main.post(() -> { if (!isDestroyed() && loggedIn()) play((String) response); });
                }
            } catch (Exception ignored) {
                // A failed audio request leaves the word available for review.
            }
        });
    }

    private void play(String url) {
        releasePlayer();
        try {
            player = new MediaPlayer();
            player.setDataSource(url);
            player.setOnPreparedListener(p -> { if (p == player) p.start(); });
            player.setOnErrorListener((p, what, extra) -> {
                if (p == player) releasePlayer();
                return true;
            });
            player.prepareAsync();
        } catch (Exception e) { releasePlayer(); }
    }

    private void releasePlayer() {
        if (player != null) {
            player.release();
            player = null;
        }
    }

    private LinearLayout studyActions() {
        LinearLayout actions = row();
        actions.setPadding(dp(12), dp(6), dp(12), dp(10));
        gradeButton(actions, "认识", 1, "study_green", "surface", 0);
        gradeButton(actions, "模糊", -1, "warning_text", "warning_surface", 10);
        gradeButton(actions, "忘记", -99, "forget_text", "forget_surface", 10);
        return actions;
    }

    private void gradeButton(LinearLayout row, String title, int delta, String ink, String fill, int gap) {
        TextView action = button(title, 16, ink, fill, 8, 0, v -> execute(() -> {
            study.grade(delta);
            resetWordView();
            syncStudy();
        }, "学习记录处理失败，请重试", null));
        LinearLayout.LayoutParams size = weight(38);
        size.leftMargin = dp(gap);
        enabled(action, !busy);
        row.addView(action, size);
    }

    private void loadLibrary() throws Exception {
        Object data = api.post("library/pageList");
        groups = data == null ? new JSONArray() : (JSONArray) data;
        if (groups.length() == 0) main.post(() -> showNotice("暂无可用词库"));
    }

    private LinearLayout libraryView() {
        LinearLayout section = section(16);
        LinearLayout top = row();
        boolean inBook = !bookTitle.isEmpty();
        top.addView(label(inBook ? "单词列表" : "词库", 23, "text_primary"), weight(WRAP));
        top.addView(button(inBook ? "返回词库" : "刷新", 12, "teal", "teal_tint", 10, 14, v -> {
            bookTitle = "";
            execute(this::loadLibrary, "词库加载失败，请重试", null);
        }), lp(WRAP, 36));
        section.addView(top, lp(MATCH, WRAP));
        if (inBook) {
            TextView selectAll = smallSecondary("全选", null);
            section.addView(selectAll, lp(WRAP, 36));
            CheckBox[] boxes = new CheckBox[words.length()];
            TextView save = button("保存", 13, "teal_text", "teal_tint", 12, 24, v -> saveBook());
            save.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            enabled(save, !selected.isEmpty());
            for (int i = 0; i < words.length(); i++) {
                final int index = i;
                LinearLayout wordRow = row();
                CheckBox box = new CheckBox(this);
                box.setButtonTintList(new ColorStateList(
                    new int[][]{{android.R.attr.state_checked}, {}},
                    new int[]{color("button_primary"), color("text_caption")}));
                box.setContentDescription(string(words.optJSONObject(i), "word"));
                box.setChecked(selected.contains(i));
                box.setOnCheckedChangeListener((view, checked) -> {
                    if (checked) selected.add(index); else selected.remove(index);
                    enabled(save, !selected.isEmpty());
                });
                boxes[i] = box;
                wordRow.addView(box, lp(36, 36));
                wordRow.addView(label(string(words.optJSONObject(i), "word"), 20, "text_primary"));
                section.addView(wordRow, lp(MATCH, WRAP));
            }
            selectAll.setOnClickListener(v -> { for (CheckBox box : boxes) box.setChecked(true); });
            section.addView(save, lp(WRAP, 38));
            return section;
        }
        for (int i = 0; i < groups.length(); i++) {
            JSONObject group = groups.optJSONObject(i);
            if (group == null) continue;
            int id = group.optInt("id");
            JSONArray books = group.optJSONArray("subLibrary");
            LinearLayout card = row();
            pad(card, 16);
            card.setBackground(clickableShape("surface", 16));
            card.addView(tile("▤", 23, "teal", "teal_tint", 12), lp(42, 42));
            LinearLayout names = column(4);
            TextView title = label(string(group, "desc"), 17, "text_primary");
            title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            names.addView(title);
            names.addView(label((books == null ? 0 : books.length()) + " 本词书", 12, "text_caption"));
            LinearLayout.LayoutParams center = weight(WRAP);
            center.leftMargin = dp(12);
            center.rightMargin = dp(12);
            card.addView(names, center);
            TextView expand = label(expanded.contains(id) ? "−" : "+", 22, "teal");
            card.addView(expand);
            card.setOnClickListener(v -> {
                if (!expanded.remove(id)) expanded.add(id);
                expand.setText(expanded.contains(id) ? "−" : "+");
                View list = section.findViewWithTag("books-" + id);
                if (list != null) list.setVisibility(expanded.contains(id) ? View.VISIBLE : View.GONE);
            });
            section.addView(card, lp(MATCH, WRAP));
            if (books != null && books.length() > 0) {
                for (int j = 0; j < books.length(); j++) {
                    JSONObject book = books.optJSONObject(j);
                    if (book == null) continue;
                    // A shared column lets expanding a group preserve the surrounding scroll position.
                    LinearLayout list = section.findViewWithTag("books-" + id);
                    if (list == null) {
                        list = column(16);
                        list.setTag("books-" + id);
                        list.setVisibility(expanded.contains(id) ? View.VISIBLE : View.GONE);
                        section.addView(list, lp(MATCH, WRAP));
                    }
                    LinearLayout bookRow = row();
                    bookRow.setPadding(dp(20), dp(16), dp(20), dp(16));
                    bookRow.setBackground(clickableShape("surface", 12));
                    bookRow.addView(label(string(book, "name"), 16, "book_text"), weight(WRAP));
                    bookRow.addView(label("›", 20, "text_chevron"));
                    bookRow.setOnClickListener(v -> execute(() -> openBook(book), "词书加载失败，请重试", null));
                    list.addView(bookRow, lp(MATCH, WRAP));
                }
            }
        }
        return section;
    }

    private void openBook(JSONObject book) throws Exception {
        Object data = api.post("library/wordList", json("id", book.get("id"), "parentCode", book.opt("parentCode")));
        if (data == null || ((JSONArray) data).length() == 0) {
            main.post(() -> showNotice("该词书暂无单词"));
            return;
        }
        words = (JSONArray) data;
        selected.clear();
        for (int i = 0; i < words.length(); i++) if (words.getJSONObject(i).optBoolean("checked")) selected.add(i);
        bookTitle = book.getString("name");
    }

    private void saveBook() {
        if (selected.isEmpty()) return;
        execute(() -> {
            JSONArray chosen = new JSONArray();
            for (int index : selected) {
                JSONObject word = new JSONObject(words.getJSONObject(index).toString());
                word.put("checked", true);
                chosen.put(word);
            }
            Object response = api.post("library/saveCheckedWord", chosen);
            if (response instanceof Number) {
                int result = ((Number) response).intValue();
                if (result == -1) throw new Exception("已超过会员单词额度");
                if (result == -2) throw new Exception("已超过最大单词上限");
            }
            bookTitle = "";
            tab = 0;
            loadStudy(true);
        }, "添加单词失败，请重试", null);
    }

    private LinearLayout accountView() {
        LinearLayout section = section(10);
        TextView heading = label("我的", 23, "text_primary");
        heading.setTypeface(null, Typeface.BOLD);
        section.addView(heading, lp(MATCH, WRAP));

        LinearLayout profile = row();
        pad(profile, 16);
        profile.setBackground(shape("profile_surface", 20));
        String avatar = string(study.user, "avatar");
        profile.addView(remoteImage(avatar.isEmpty() ? DEFAULT_AVATAR : avatar, 26), lp(52, 52));
        LinearLayout identity = column(10);
        String name = string(study.user, "name");
        if (name.isEmpty()) name = string(study.user, "username");
        TextView nameView = label(name.isEmpty() ? "我的账号" : name, 19, "text_primary");
        nameView.setTypeface(null, Typeface.BOLD);
        identity.addView(nameView, lp(MATCH, WRAP));
        TextView badge = label(study.user.optInt("vip") == 0 ? "普通用户" : "VIP", 12, "teal");
        badge.setPadding(dp(10), dp(4), dp(10), dp(4));
        badge.setBackground(shape("vip_badge_surface", 12));
        identity.addView(badge, lp(WRAP, WRAP));
        LinearLayout.LayoutParams identitySize = weight(WRAP);
        identitySize.leftMargin = dp(18);
        profile.addView(identity, identitySize);
        LinearLayout.LayoutParams profileSize = lp(MATCH, WRAP);
        profileSize.bottomMargin = dp(8);
        section.addView(profile, profileSize);

        LinearLayout appearance = setting("黑夜模式", "☾", false);
        Switch toggle = new Switch(this);
        toggle.setContentDescription("黑夜模式");
        toggle.setChecked(dark);
        int[][] states = {{android.R.attr.state_checked}, {}};
        toggle.setThumbTintList(new ColorStateList(states, new int[]{Color.WHITE, Color.WHITE}));
        toggle.setTrackTintList(new ColorStateList(states, new int[]{color("button_primary"), color("text_chevron")}));
        toggle.setOnCheckedChangeListener((v, checked) -> {
            if (prefs.edit().putBoolean("dark", checked).commit()) {
                dark = checked;
                render();
            } else {
                render();
                showNotice("样式切换失败，请重试");
            }
        });
        appearance.addView(toggle, lp(WRAP, 36));
        section.addView(appearance, lp(MATCH, WRAP));
        settingLink(section, "用户意见", "✎", false, () -> accountForm(false));
        if (study.user.optInt("vip") == 8) settingLink(section, "设置 VIP", "☆", false, () -> accountForm(true));
        settingLink(section, "会员说明", "☆", false, () -> { vipPage = true; render(); });
        settingLink(section, "隐私政策", "◇", false, () -> { privacy = true; render(); });
        settingLink(section, "登出", "↗", false, () -> confirm("退出登录", "确定退出当前账号吗？", "确认登出", () -> {
            api.post("user/logout");
            api.saveToken("");
        }));
        settingLink(section, "注销用户", "−", true, () -> confirm("注销账号", "注销将删除账号，是否继续？", "确认注销", () -> {
            long id = study.user.optLong("userId");
            api.post("user/removal", json("id", id));
            api.saveToken("");
            study.removeAccount(id);
        }));
        return section;
    }

    private LinearLayout setting(String title, String glyph, boolean danger) {
        LinearLayout row = row();
        pad(row, 10);
        row.setBackground(clickableShape("surface", 14));
        row.addView(tile(glyph, "☾".equals(glyph) ? 16 : 13, danger ? "danger_text" : "teal",
            danger ? "danger_surface" : "teal_tint", 10), lp(36, 36));
        LinearLayout.LayoutParams size = weight(WRAP);
        size.leftMargin = dp(14);
        size.rightMargin = dp(14);
        row.addView(label(title, 16, danger ? "danger_text" : "text_primary"), size);
        return row;
    }

    private void settingLink(LinearLayout section, String title, String glyph, boolean danger, Runnable action) {
        LinearLayout row = setting(title, glyph, danger);
        row.addView(label("›", 22, "text_chevron"));
        row.setOnClickListener(v -> action.run());
        section.addView(row, lp(MATCH, WRAP));
    }

    private void confirm(String title, String message, String action, Work work) {
        AlertDialog dialog = new AlertDialog.Builder(this, dark
            ? android.R.style.Theme_Material_Dialog_Alert : android.R.style.Theme_Material_Light_Dialog_Alert)
            .setTitle(title).setMessage(message).setNegativeButton("取消", null)
            .setPositiveButton(action, (d, index) -> execute(work)).create();
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setTextColor(color("teal"));
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setTextColor(color("teal"));
    }

    private void accountForm(boolean forVip) {
        LinearLayout form = column(14);
        form.setGravity(Gravity.CENTER_HORIZONTAL);
        pad(form, 20);
        form.setBackground(shape("surface", 20));
        TextView title = label(forVip ? "设置 VIP" : "用户意见", 18, "text_primary");
        title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        form.addView(title, lp(WRAP, WRAP));
        EditText input = input(forVip ? "请输入用户名" : "请输入建议或反馈", "",
            InputType.TYPE_CLASS_TEXT | (forVip ? 0 : InputType.TYPE_TEXT_FLAG_MULTI_LINE), null);
        form.addView(input, lp(MATCH, forVip ? 44 : 112));
        TextView error = label("", 13, "error_text");
        error.setVisibility(View.GONE);
        form.addView(error, lp(MATCH, WRAP));
        AlertDialog dialog = new AlertDialog.Builder(this).setView(form).create();
        dialog.setCanceledOnTouchOutside(false);
        LinearLayout actions = row();
        TextView cancel = button("取消", 14, "button_secondary_text", "button_secondary_surface", 20, 0,
            v -> dialog.dismiss());
        actions.addView(cancel, weight(40));
        String action = forVip ? "确认设置" : "提交反馈";
        TextView submit = button(action, 14, "white", "button_primary", 20, 0, null);
        LinearLayout.LayoutParams right = weight(40);
        right.leftMargin = dp(10);
        actions.addView(submit, right);
        form.addView(actions, lp(MATCH, WRAP));
        submit.setOnClickListener(v -> {
            if (busy) return;
            String value = input.getText().toString().trim();
            if (value.isEmpty()) return;
            busy = true;
            dialog.setCancelable(false);
            error.setVisibility(View.GONE);
            input.setEnabled(false);
            enabled(cancel, false);
            enabled(submit, false);
            submit.setText("提交中…");
            requests.execute(() -> {
                String failure = null;
                try {
                    if (forVip) api.post("user/setting/vip", json("username", value));
                    else api.post("suggest/insert", json("userId", study.user.optLong("userId"), "content", value));
                } catch (Exception e) { failure = displayError(e, "提交失败，请重试"); }
                String result = failure;
                main.post(() -> {
                    if (isDestroyed()) return;
                    busy = false;
                    if (result == null || !loggedIn()) {
                        dialog.dismiss();
                        if (!loggedIn()) {
                            resetAccountView();
                            render();
                            showNotice("登录已过期，请重新登录");
                        } else showNotice(forVip ? value + " 设置 VIP 成功" : "感谢反馈");
                    } else {
                        error.setText(result);
                        error.setVisibility(View.VISIBLE);
                        dialog.setCancelable(true);
                        input.setEnabled(true);
                        enabled(cancel, true);
                        enabled(submit, true);
                        submit.setText(action);
                    }
                });
            });
        });
        enabled(submit, false);
        watch(input, value -> enabled(submit, !busy && !value.trim().isEmpty()));
        dialog.show();
        if (dialog.getWindow() != null) {
            dialog.getWindow().setBackgroundDrawableResource(android.R.color.transparent);
        }
    }

    private void documentView() {
        LinearLayout header = row();
        header.setPadding(dp(8), 0, 0, 0);
        ImageView arrow = icon(R.drawable.back, "back_icon", "返回", v -> closeDocument());
        pad(arrow, 6);
        header.addView(arrow, lp(52, 52));
        root.addView(header, lp(MATCH, 56));
        ScrollView scroll = new ScrollView(this);
        scroll.setVerticalScrollBarEnabled(false);
        root.addView(scroll, new LinearLayout.LayoutParams(MATCH, 0, 1));
        if (vipPage) {
            LinearLayout info = column(24);
            info.setGravity(Gravity.CENTER_HORIZONTAL);
            pad(info, 24);
            info.addView(label("支付宝二维码", 24, "text_primary"));
            ImageView qr = new ImageView(this);
            qr.setImageResource(R.drawable.vip_qrcode);
            qr.setScaleType(ImageView.ScaleType.FIT_CENTER);
            info.addView(qr, lp(280, 280));
            line(info, "请在支付备注中填写用户名，一个工作日左右开通。如未开通，请联系QQ客服：1760612965", 16, "text_primary");
            line(info, "单词年度VIP ¥88\n听力与单词年度双VIP ¥158", 16, "text_primary");
            line(info, "以上内容沿用原项目会员说明。", 16, "text_primary");
            scroll.addView(info, new ScrollView.LayoutParams(MATCH, WRAP));
        } else {
            String policy;
            try (InputStream stream = getAssets().open("privacy.txt")) {
                policy = PandaApi.readText(stream);
            } catch (Exception e) { policy = "无法读取隐私政策"; }
            TextView content = label(policy, 12, "text_primary");
            pad(content, 16);
            scroll.addView(content, new ScrollView.LayoutParams(MATCH, WRAP));
            if (registrationPrivacy) {
                LinearLayout choices = row();
                choices.setGravity(Gravity.CENTER);
                pad(choices, 16);
                add(choices, smallSecondary("拒绝", v -> closeDocument()), WRAP, 36, 0);
                add(choices, button("同意", 14, "teal_text", "teal_tint", 10, 20, v -> {
                    agreed = true;
                    authMode = 1;
                    closeDocument();
                }), WRAP, 36, 24);
                root.addView(choices, lp(MATCH, WRAP));
            }
        }
    }

    private void closeDocument() {
        privacy = false;
        registrationPrivacy = false;
        vipPage = false;
        render();
    }

    @Override public void onBackPressed() {
        if (privacy || vipPage) closeDocument();
        else super.onBackPressed();
    }

    private LinearLayout navigation() {
        LinearLayout nav = row();
        nav.setPadding(dp(12), dp(6), dp(12), dp(12));
        nav.setBackgroundColor(color("navigation_background"));
        int[] icons = {R.drawable.nav_study, R.drawable.nav_library, R.drawable.nav_account};
        String[] labels = {"单词", "词库", "我的"};
        for (int i = 0; i < icons.length; i++) {
            final int target = i;
            FrameLayout cell = new FrameLayout(this);
            cell.setBackground(clickableShape("transparent", 8));
            cell.addView(icon(icons[i], "teal", null, null), new FrameLayout.LayoutParams(dp(30), dp(30), Gravity.CENTER));
            if (i == 0 && study.loaded) {
                TextView badge = tile(Integer.toString(study.remaining()), 10, "teal_text", "teal_tint", 8);
                badge.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
                badge.setMinWidth(dp(16));
                badge.setPadding(dp(4), 0, dp(4), 0);
                badge.setTranslationX(dp(20));
                FrameLayout.LayoutParams stamp = new FrameLayout.LayoutParams(WRAP, dp(16), Gravity.TOP | Gravity.CENTER_HORIZONTAL);
                stamp.topMargin = dp(3);
                cell.addView(badge, stamp);
                cell.setContentDescription(labels[i] + "，剩余 " + study.remaining() + " 个单词");
            } else cell.setContentDescription(labels[i]);
            cell.setSelected(tab == i);
            cell.setOnClickListener(v -> {
                tab = target;
                if (target == 0) execute(() -> loadStudy(false));
                else if (target == 1) execute(this::loadLibrary, "词库加载失败，请重试", null);
                else execute(() -> study.user = (JSONObject) api.post("user/info"));
            });
            cell.setEnabled(!busy);
            LinearLayout.LayoutParams size = weight(38);
            if (i != 0) size.leftMargin = dp(10);
            nav.addView(cell, size);
        }
        return nav;
    }

    private void footer(String value, int size, int height, String ink) {
        TextView text = label(value, size, ink);
        text.setGravity(Gravity.CENTER);
        text.setBackgroundColor(color("section_background"));
        root.addView(text, lp(MATCH, height));
    }

    private ImageView remoteImage(String url, int radius) {
        ImageView image = new ImageView(this);
        image.setScaleType(radius > 0 ? ImageView.ScaleType.CENTER_CROP : ImageView.ScaleType.FIT_CENTER);
        if (radius > 0) {
            image.setBackground(shape("transparent", radius));
            image.setClipToOutline(true);
        }
        Bitmap cached = imageCache.get(url);
        if (cached != null) image.setImageBitmap(cached);
        else images.execute(() -> {
            try {
                URL address = new URL(url);
                if (!"https".equals(address.getProtocol()) && !"http".equals(address.getProtocol())) return;
                URLConnection connection = address.openConnection();
                connection.setConnectTimeout(8000);
                connection.setReadTimeout(8000);
                try (InputStream in = connection.getInputStream()) {
                    Bitmap bitmap = BitmapFactory.decodeStream(in);
                    if (bitmap != null) main.post(() -> {
                        if (imageCache.size() >= 12) imageCache.clear();
                        imageCache.put(url, bitmap);
                        image.setImageBitmap(bitmap);
                    });
                }
            } catch (Exception ignored) {
                // Keep the same image slot while the remote artwork is unavailable.
            }
        });
        return image;
    }

    private int dp(int units) { return Math.round(units * getResources().getDisplayMetrics().density); }
    private int dim(int units) { return units < 0 ? units : dp(units); }
    private int color(String key) {
        if ("white".equals(key)) return Color.WHITE;
        if ("transparent".equals(key)) return Color.TRANSPARENT;
        return Color.parseColor(palette.optString(key, "#339999"));
    }

    private LinearLayout.LayoutParams lp(int w, int h) {
        return new LinearLayout.LayoutParams(dim(w), dim(h));
    }

    private LinearLayout.LayoutParams weight(int height) {
        return new LinearLayout.LayoutParams(0, dim(height), 1);
    }

    private LinearLayout column(int spacing) {
        LinearLayout view = new LinearLayout(this) {
            @Override protected void onMeasure(int widthSpec, int heightSpec) {
                boolean previous = false;
                for (int i = 0; i < getChildCount(); i++) {
                    View child = getChildAt(i);
                    if (child.getVisibility() == GONE) continue;
                    LinearLayout.LayoutParams params = (LinearLayout.LayoutParams) child.getLayoutParams();
                    if (child.getTag(R.id.base_top_margin) == null) child.setTag(R.id.base_top_margin, params.topMargin);
                    params.topMargin = (Integer) child.getTag(R.id.base_top_margin) + (previous ? dp(spacing) : 0);
                    previous = true;
                }
                super.onMeasure(widthSpec, heightSpec);
            }
        };
        view.setOrientation(LinearLayout.VERTICAL);
        return view;
    }

    private LinearLayout row() {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        return row;
    }

    private LinearLayout section(int spacing) {
        LinearLayout section = column(spacing);
        pad(section, 20);
        section.setGravity(Gravity.TOP | Gravity.START);
        section.setBackgroundColor(color("section_background"));
        return section;
    }

    private void pad(View view, int value) {
        int px = dp(value);
        view.setPadding(px, px, px, px);
    }

    private void add(LinearLayout row, View child, int w, int h, int gap) {
        LinearLayout.LayoutParams size = lp(w, h);
        size.leftMargin = dp(gap);
        row.addView(child, size);
    }

    private void addCentered(LinearLayout parent, View child, int w, int h, int top) {
        LinearLayout.LayoutParams size = lp(w, h);
        size.gravity = Gravity.CENTER_HORIZONTAL;
        size.topMargin = dp(top);
        parent.addView(child, size);
    }

    private void line(LinearLayout panel, String value, int size, String ink) {
        panel.addView(label(value, size, ink), lp(MATCH, WRAP));
    }

    private TextView label(String value, int size, String ink) {
        TextView text = new TextView(this);
        text.setText(value);
        text.setTextSize(size);
        text.setTextColor(color(ink));
        text.setIncludeFontPadding(false);
        return text;
    }

    private TextView tile(String value, int size, String ink, String fill, int radius) {
        TextView view = label(value, size, ink);
        view.setGravity(Gravity.CENTER);
        view.setBackground(shape(fill, radius));
        return view;
    }

    private GradientDrawable shape(String fill, int radius) {
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(color(fill));
        bg.setCornerRadius(dp(radius));
        return bg;
    }

    private RippleDrawable clickableShape(String fill, int radius) {
        return new RippleDrawable(ColorStateList.valueOf(0x22339999), shape(fill, radius), shape("white", radius));
    }

    private TextView button(String value, int size, String ink, String fill, int radius, int pad, View.OnClickListener tap) {
        TextView button = label(value, size, ink);
        button.setGravity(Gravity.CENTER);
        button.setPadding(dp(pad), 0, dp(pad), 0);
        button.setBackground(clickableShape(fill, radius));
        button.setOnClickListener(tap);
        return button;
    }

    private TextView smallSecondary(String value, View.OnClickListener tap) {
        return button(value, 12, "button_secondary_text", "button_secondary_surface", 10, 18, tap);
    }

    private void enabled(View view, boolean active) {
        view.setEnabled(active);
        view.setAlpha(active ? 1f : .48f);
    }

    private ImageView icon(int drawable, String tint, String description, View.OnClickListener tap) {
        ImageView image = new ImageView(this);
        image.setImageResource(drawable);
        image.setColorFilter(color(tint));
        image.setContentDescription(description);
        image.setOnClickListener(tap);
        if (tap == null) {
            image.setClickable(false);
            image.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        }
        return image;
    }

    private EditText input(String hint, String value, int kind, java.util.function.Consumer<String> listener) {
        EditText input = new EditText(this);
        input.setTextSize(16);
        input.setTextColor(color("text_primary"));
        input.setHintTextColor(color("text_secondary"));
        input.setHint(hint);
        input.setInputType(kind);
        boolean multiline = (kind & InputType.TYPE_TEXT_FLAG_MULTI_LINE) != 0;
        if (multiline) input.setGravity(Gravity.TOP | Gravity.START);
        input.setBackground(shape("input_surface", 6));
        input.setPadding(dp(12), multiline ? dp(10) : 0, dp(12), 0);
        input.setText(value);
        if (listener != null) watch(input, listener);
        return input;
    }

    private void watch(EditText input, java.util.function.Consumer<String> listener) {
        input.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            public void onTextChanged(CharSequence s, int start, int before, int count) { listener.accept(s.toString()); }
            public void afterTextChanged(Editable s) {}
        });
    }

    private ProgressBar spinner() {
        ProgressBar progress = new ProgressBar(this);
        progress.setIndeterminateTintList(ColorStateList.valueOf(color("teal")));
        return progress;
    }

    @Override protected void onDestroy() {
        main.removeCallbacksAndMessages(null);
        releasePlayer();
        requests.shutdown();
        images.shutdown();
        super.onDestroy();
    }
}
