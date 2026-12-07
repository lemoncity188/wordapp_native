package com.pandaword;

import android.content.Context;
import android.util.AtomicFile;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.LinkedHashMap;
import java.util.Map;

import static com.pandaword.PandaApi.json;
import static com.pandaword.PandaApi.string;

final class Study {
    private static final int[] INTERVALS = {
        1, 1, 2, 4, 7, 15, 30, 45, 60, 90, 135, 180, 210, 270, 300, 365, 545, 730, 1095, 1460
    };

    private final File directory;
    private final PandaApi api;
    private String owner = "";
    JSONObject user = new JSONObject();
    JSONArray queue = new JSONArray();
    JSONArray reviews = new JSONArray();
    boolean loaded;
    boolean syncPending;

    Study(Context context, PandaApi api) {
        directory = context.getFilesDir();
        this.api = api;
    }

    int remaining() { return queue.length() - reviews.length(); }
    JSONObject current() { return queue.optJSONObject(reviews.length()); }

    boolean load(boolean refreshUnstarted) throws Exception {
        String loginKey = fingerprint(new JSONArray().put(server()).put(api.token).toString());
        JSONObject identity = read(file("study-identity.json"));
        if (identity != null && loginKey.equals(identity.optString("loginKey"))) {
            if (resume(identity.getJSONObject("user"), refreshUnstarted)) return sync();
        }

        loaded = false;
        Object result = api.post("user/info");
        if (!(result instanceof JSONObject) || ((JSONObject) result).optLong("userId") == 0) {
            throw new Exception("无法识别当前学习账号");
        }
        user = (JSONObject) result;
        write(file("study-identity.json"), json("loginKey", loginKey, "user", user));
        if (resume(user, refreshUnstarted)) return sync();

        JSONArray all = records(false);
        if (user.optInt("vip") == 0 && all.length() > 200) {
            throw new Exception("普通会员最多学习200个单词");
        }
        JSONArray due = new JSONArray();
        long now = System.currentTimeMillis();
        for (int i = 0; i < all.length(); i++) {
            JSONObject item = all.getJSONObject(i);
            int level = item.optInt("level");
            if (level >= 0 && level < INTERVALS.length
                && now - item.optLong("reviewTime") >= INTERVALS[level] * 86400000L) {
                due.put(item);
            }
        }
        JSONArray next = new JSONArray();
        if (due.length() > 0) {
            Object details = api.post("userWordRecord/load/adv", due);
            if (details != null) next = buildQueue((JSONArray) details, due);
        }
        owner = ownerKey(user.getLong("userId"));
        JSONArray empty = new JSONArray();
        if (next.length() > 0) write(checkpoint(), json("queue", next, "reviews", empty));
        else if (refreshUnstarted) remove(checkpoint());
        show(next, empty);
        return false;
    }

    private boolean resume(JSONObject account, boolean refreshUnstarted) throws Exception {
        String key = ownerKey(account.getLong("userId"));
        AtomicFile target = file("study-" + key + ".json");
        JSONObject saved = read(target);
        if (saved == null) {
            // Resume checkpoints from the earlier Android build when present.
            AtomicFile legacy = file("study-" + fingerprint(server() + ":" + account.getLong("userId")) + ".json");
            saved = read(legacy);
            if (saved != null) {
                JSONArray oldReviews = saved.getJSONArray("reviews");
                for (int i = 0; i < oldReviews.length(); i++) {
                    JSONObject review = oldReviews.getJSONObject(i);
                    if (review.has("id")) review.put("recordId", review.remove("id"));
                }
                write(target, saved);
                remove(legacy);
            }
        }
        if (saved == null) return false;
        JSONArray savedQueue = saved.optJSONArray("queue");
        JSONArray savedReviews = saved.optJSONArray("reviews");
        if (savedQueue == null || savedReviews == null || savedQueue.length() == 0
            || savedReviews.length() > savedQueue.length()) {
            throw new Exception("无法读取本地学习进度");
        }
        if (refreshUnstarted && savedReviews.length() == 0) return false;
        user = account;
        owner = key;
        show(savedQueue, savedReviews);
        return true;
    }

    private static JSONArray buildQueue(JSONArray details, JSONArray due) throws Exception {
        Map<String, JSONObject> records = new LinkedHashMap<>();
        for (int i = 0; i < due.length(); i++) {
            JSONObject record = due.getJSONObject(i);
            records.putIfAbsent(record.getString("word"), record);
        }
        JSONArray result = new JSONArray();
        for (int i = 0; i < details.length(); i++) {
            JSONObject detail = details.getJSONObject(i);
            JSONObject record = records.remove(detail.getString("word"));
            if (record == null) continue;
            detail.put("id", record.opt("id"));
            detail.put("level", record.opt("level"));
            if (!record.isNull("translation")) detail.put("translation", record.get("translation"));
            result.put(detail);
        }
        return result;
    }

    private void show(JSONArray nextQueue, JSONArray nextReviews) {
        queue = nextQueue;
        reviews = nextReviews;
        loaded = true;
        syncPending = reviews.length() > 0 && remaining() == 0;
    }

    void grade(int delta) throws Exception {
        JSONObject item = current();
        if (item == null) throw new Exception("当前批次已经背完");
        int level = delta == -99 ? 0 : Math.max(0, Math.min(12, item.optInt("level") + delta));
        JSONObject review = json("word", item.getString("word"), "recordId", item.opt("id"),
            "level", level, "reviewTime", System.currentTimeMillis());
        JSONArray next = new JSONArray(reviews.toString()).put(review);
        write(checkpoint(), json("queue", queue, "reviews", next));
        show(queue, next);
    }

    boolean sync() throws Exception {
        if (!syncPending) return false;
        JSONArray latest = records(true);
        Map<String, JSONObject> pending = new LinkedHashMap<>();
        for (int i = 0; i < reviews.length(); i++) {
            JSONObject review = reviews.getJSONObject(i);
            pending.put(review.getString("word"), review);
        }
        boolean changed = false;
        for (int i = 0; i < latest.length(); i++) {
            JSONObject record = latest.getJSONObject(i);
            String word = record.getString("word");
            JSONObject review = pending.get(word);
            if (review == null || (!review.isNull("recordId") && !record.isNull("id")
                && record.getLong("id") != review.getLong("recordId"))) continue;
            pending.remove(word);
            if (record.optLong("reviewTime") >= review.getLong("reviewTime")) continue;
            record.put("level", review.getInt("level"));
            record.put("reviewTime", review.getLong("reviewTime"));
            changed = true;
        }
        if (changed) saveRecords(latest);
        remove(checkpoint());
        syncPending = false;
        return true;
    }

    void saveTranslation(String value) throws Exception {
        JSONObject item = current();
        if (item == null) throw new Exception("当前批次尚未加载");
        JSONArray latest = records(false);
        for (int i = 0; i < latest.length(); i++) {
            JSONObject record = latest.getJSONObject(i);
            if (!item.getString("word").equals(record.getString("word"))) continue;
            record.put("translation", value);
            saveRecords(latest);
            JSONArray next = new JSONArray(queue.toString());
            next.getJSONObject(reviews.length()).put("translation", value);
            write(checkpoint(), json("queue", next, "reviews", reviews));
            queue = next;
            return;
        }
        throw new Exception("记录不存在，请刷新");
    }

    private JSONArray records(boolean requireComplete) throws Exception {
        JSONObject data = (JSONObject) api.post("userWordRecord/load");
        String raw = string(data, "recordComplete");
        if (requireComplete && raw.isEmpty()) throw new Exception("服务器学习记录暂时不可用");
        try {
            return new JSONArray(raw.isEmpty() ? "[]" : raw);
        } catch (Exception e) {
            throw new Exception("无法读取服务器学习记录", e);
        }
    }

    private void saveRecords(JSONArray records) throws Exception {
        api.post("userWordRecord/update", json("recordComplete", records.toString()));
    }

    void reset() {
        user = new JSONObject();
        queue = new JSONArray();
        reviews = new JSONArray();
        loaded = false;
        syncPending = false;
        owner = "";
    }

    void removeAccount(long id) {
        try {
            remove(file("study-" + ownerKey(id) + ".json"));
            remove(file("study-" + fingerprint(server() + ":" + id) + ".json"));
            remove(file("study-identity.json"));
        } catch (Exception e) {
            android.util.Log.w("PandaWord", "Could not remove local study progress after account deletion", e);
        }
    }

    private String server() { return api.baseUrl.replaceAll("/+$", ""); }
    private String ownerKey(long id) throws Exception {
        return fingerprint(new JSONArray().put(server()).put(id).toString());
    }
    private AtomicFile checkpoint() { return file("study-" + owner + ".json"); }
    private AtomicFile file(String name) { return new AtomicFile(new File(directory, name)); }

    private static JSONObject read(AtomicFile file) throws Exception {
        try (java.io.InputStream in = file.openRead()) {
            return new JSONObject(PandaApi.readText(in));
        } catch (FileNotFoundException e) {
            if (!file.getBaseFile().exists()) return null;
            throw new Exception("无法读取本地学习进度", e);
        } catch (IOException | org.json.JSONException e) {
            throw new Exception("无法读取本地学习进度", e);
        }
    }

    private static void write(AtomicFile file, JSONObject data) throws Exception {
        FileOutputStream out = null;
        try {
            out = file.startWrite();
            out.write(data.toString().getBytes(StandardCharsets.UTF_8));
            out.getFD().sync();
            file.finishWrite(out);
        } catch (IOException e) {
            if (out != null) file.failWrite(out);
            throw new Exception("本地学习进度写入不完整", e);
        }
    }

    private static void remove(AtomicFile file) throws Exception {
        file.delete();
        if (file.getBaseFile().exists()) throw new Exception("无法清理本地学习进度");
    }

    private static String fingerprint(String value) throws Exception {
        byte[] hash = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
        StringBuilder out = new StringBuilder();
        for (byte b : hash) out.append(String.format(java.util.Locale.ROOT, "%02x", b & 255));
        return out.toString();
    }
}
