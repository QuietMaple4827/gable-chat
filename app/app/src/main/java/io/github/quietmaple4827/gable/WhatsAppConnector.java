package io.github.quietmaple4827.gable;

import android.os.Handler;
import android.os.Looper;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import io.github.quietmaple4827.gable.wa.Wa;

import java.io.File;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** WhatsApp through whatsmeow (see the wa/ folder). Never log message text, numbers or codes. */
final class WhatsAppConnector implements Connector {
    private final ConnectorService service;
    private final Handler main = new Handler(Looper.getMainLooper());

    String state = "starting";
    String code = "";

    WhatsAppConnector(ConnectorService service) {
        this.service = service;
        File dir = new File(service.getFilesDir(), "whatsapp");
        dir.mkdirs();
        try {
            Wa.start(dir.getAbsolutePath(), json -> main.post(() -> handle(json)));
        } catch (Exception e) {
            state = "failed to start";
            service.log("WA failed to start: " + e.getMessage());
        }
    }

    public String tag() { return "WA"; }
    public String name() { return "WhatsApp"; }
    /** Why WhatsApp is stopped, or "". */
    String stopReason = "";

    void resume() { Wa.resume(); }

    void allowAi(String chatId) { Wa.allowAI(chatId); }

    boolean linked() { return !state.equals("unlinked") && !state.equals("loggedout"); }
    public boolean ready() { return state.equals("connected"); }

    public void sendText(Store.Chat chat, String text) {
        Wa.sendText(chat.id, text, chat.expiry);
    }

    public void sendPhoto(Store.Chat chat, String path, int width, int height, String caption) {
        Wa.sendPhoto(chat.id, path, width, height, chat.expiry, caption);
    }

    public void sendMention(Store.Chat chat, String text, List<String[]> people) {
        StringBuilder who = new StringBuilder();
        for (String[] person : people) {
            String id = person[0];
            text = text.replace("@" + person[1], "@" + id.substring(0, id.indexOf('@')));
            who.append(id).append(' ');
        }
        Wa.sendMention(chat.id, text, who.toString(), chat.expiry);
    }

    @Override
    public void requestMembers(Store.Chat chat) {
        Wa.members(chat.id);
    }

    @Override
    public void vote(Store.Chat chat, Store.Message poll, List<Integer> choices) {
        org.json.JSONArray names = Store.pollOf(poll.extra).optJSONArray("options");
        StringBuilder chosen = new StringBuilder();
        for (int i : choices) {
            if (chosen.length() > 0) chosen.append('\n');
            chosen.append(names.optString(i));
        }
        Wa.vote(chat.id, poll.mid, poll.senderId, poll.out, chosen.toString());
    }

    @Override
    public void sendVoice(Store.Chat chat, String path, int seconds) {
        Wa.sendVoice(chat.id, path, seconds, chat.expiry);
    }

    @Override
    public void sendVideo(Store.Chat chat, Video v, String caption) {
        Wa.sendVideo(chat.id, v.path, v.thumbPath, v.width, v.height, v.seconds, chat.expiry, caption);
    }

    public void react(Store.Chat chat, Store.Message m, String emoji) {
        Wa.react(chat.id, m.out || m.senderId == null ? "" : m.senderId, m.mid, emoji);
    }

    public void deleteForEveryone(Store.Chat chat, Store.Message m) {
        Wa.revoke(chat.id, m.mid);
    }

    public void sendReply(Store.Chat chat, String text, Store.Message to) {
        Wa.sendReply(chat.id, text, to.mid, to.out || to.senderId == null ? "" : to.senderId,
                to.text == null || to.text.isEmpty() ? "[photo or video]" : to.text, chat.expiry);
    }

    public void loadHistory(String chatId) { }

    public void deleteChat(Store.Chat chat, Store.Message last) {
        Wa.deleteChat(chat.id, last == null ? "" : last.mid, last != null && last.out,
                last == null ? 0 : last.date);
    }

    public void editText(Store.Chat chat, Store.Message message, String text) {
        Wa.edit(chat.id, message.mid, text, chat.expiry);
    }

    @Override
    public void block(Store.Chat chat, boolean on) {
        Wa.block(chat.id, on);
    }

    /** Whether an edit or deletion comes from someone entitled to make it. */
    private boolean allowed(Store store, JSONObject o) throws JSONException {
        // No "by" means Gable did it itself, just now.
        return !o.has("by") || store.mayChange(Store.key(tag(), o.getString("id")), o.getString("mid"),
                o.getString("by"), o.getBoolean("mine"), o.getBoolean("admin"));
    }

    @Override
    public void setTimer(Store.Chat chat, int seconds) {
        Wa.setTimer(chat.id, seconds);
    }

    @Override
    public void loadPicture(Store.Chat chat) {
        Wa.picture(chat.id, Avatars.file(service, chat.key).getPath());
    }

    @Override
    public void markRead(String chatId, List<Store.Message> messages, boolean tell) {
        Map<String, StringBuilder> bySender = new LinkedHashMap<>();
        for (Store.Message m : messages) {
            String sender = m.senderId == null ? "" : m.senderId;
            StringBuilder ids = bySender.computeIfAbsent(sender, k -> new StringBuilder());
            if (ids.length() > 0) ids.append(',');
            ids.append(m.mid);
        }
        bySender.forEach((sender, ids) -> Wa.markRead(chatId, sender, ids.toString(), tell));
    }

    public void requestContacts() { Wa.contacts(); }
    public void lookup(String phone) { Wa.checkNumber(phone); }
    public void setNetwork(String type) { Wa.setNetwork(type); }
    void pair(String phone) { Wa.pair(phone); }
    void unlink() { Wa.unlink(); }

    private void syncArchived() {
        int total = 0, archived = 0;
        for (Store.Chat chat : service.store.chats()) {
            if (!chat.service.equals(tag())) continue;
            boolean on = Wa.archived(chat.id);
            service.store.set(chat.key, "archived", on ? 1 : 0);
            total++;
            if (on) archived++;
        }
        service.log("WA archived " + archived + " of " + total + " chats");
    }

    private void handle(String json) {
        try {
            JSONObject o = new JSONObject(json);
            Store store = service.store;
            switch (o.getString("t")) {
                case "state": {
                    state = o.getString("state");
                    if (!state.equals("unlinked")) code = "";
                    String detail = o.optString("detail");
                    // Just linked, so WhatsApp was open a moment ago.
                    if (detail.equals("linked")) service.whatsAppOpened();
                    service.log("WA " + state + (detail.isEmpty() ? "" : ": " + detail));
                    if (state.equals("connected")) syncArchived();
                    stopReason = state.equals("stopped") ? detail : "";
                    if (state.equals("stopped")) service.whatsAppStopped(detail);
                    if (state.equals("loggedout")) service.relinkNeeded();
                    break;
                }
                case "note":
                    service.log("WA " + o.getString("text"));
                    return;
                case "paircode":
                    code = o.getString("code");
                    break;
                case "chat": {
                    String key = store.ensure(tag(), o.getString("id"));
                    store.set(key, "title", o.getString("name"));
                    if (o.has("group")) store.set(key, "is_group", o.getBoolean("group") ? 1 : 0);
                    if (o.has("expiry")) store.set(key, "expiry", o.getInt("expiry"));
                    if (o.has("muted")) store.set(key, "muted", o.getBoolean("muted") ? 1 : 0);
                    store.set(key, "archived", Wa.archived(o.getString("id")) ? 1 : 0);
                    break;
                }
                case "aiuser":
                    service.aiUser(store.ensure(tag(), o.getString("id")), o.getString("who"),
                            o.getString("name"), o.getString("phone"), o.getLong("ts"));
                    break;
                case "ai":
                    service.blockForAi(store.ensure(tag(), o.getString("id")));
                    break;
                case "msg":
                    onMessage(o);
                    break;
                case "read":
                    store.set(Store.key(tag(), o.getString("id")), "unread", 0);
                    service.dismiss(Store.key(tag(), o.getString("id")));
                    break;
                case "synced":
                    syncArchived();
                    break;
                case "archived":
                    store.set(store.ensure(tag(), o.getString("id")), "archived",
                            o.getBoolean("archived") ? 1 : 0);
                    break;
                case "vote":
                    store.vote(Store.key(tag(), o.getString("id")), o.getString("mid"),
                            o.getString("voter"), o.getString("choices"));
                    break;
                case "privacy":
                    store.set(store.ensure(tag(), o.getString("id")), "privacy",
                            o.getBoolean("on") ? 1 : 2);
                    break;
                case "members": {
                    org.json.JSONArray list = o.getJSONArray("list");
                    List<String[]> people = new java.util.ArrayList<>();
                    for (int i = 0; i < list.length(); i++) {
                        JSONObject p = list.getJSONObject(i);
                        people.add(new String[]{p.getString("id"), p.getString("name")});
                    }
                    service.members(Store.key(tag(), o.getString("id")), people);
                    break;
                }
                case "reaction":
                    store.react(Store.key(tag(), o.getString("id")), o.getString("mid"),
                            o.getString("sender"), o.getString("emoji"), 1, o.getBoolean("mine"));
                    break;
                case "removed":
                    service.forget(tag());
                    break;
                case "blocked":
                    service.blocked(Store.key(tag(), o.getString("id")), o.getBoolean("on"));
                    break;
                case "deleted":
                    service.deleteHere(Store.key(tag(), o.getString("id")));
                    break;
                case "revoke":
                    if (allowed(store, o)) {
                        service.withdraw(Store.key(tag(), o.getString("id")), o.getString("mid"));
                    }
                    break;
                case "edit":
                    // An admin may delete someone's message, never reword it.
                    if (allowed(store, o)) {
                        store.setText(Store.key(tag(), o.getString("id")), o.getString("mid"), o.getString("text"));
                    }
                    break;
                case "avatar":
                    service.changed();
                    break;
                case "expiry":
                    store.set(Store.key(tag(), o.getString("id")), "expiry", o.getInt("seconds"));
                    break;
                case "photo": {
                    File file = new File(o.getString("path"));
                    if (o.getBoolean("save") || o.optBoolean("voice")) {
                        String saved = !o.optBoolean("voice") && ConnectorService.pref(service, "save_photos", true)
                                ? service.savePhoto(file, o.getString("name"))
                                : service.keepPhoto(file, o.getString("name"));
                        if (saved != null) {
                            store.setPhoto(Store.key(tag(), o.getString("id")), o.getString("mid"), saved);
                        }
                    }
                    file.delete();
                    break;
                }
                case "contacts": {
                    JSONArray list = o.getJSONArray("list");
                    for (int i = 0; i < list.length(); i++) {
                        JSONObject c = list.getJSONObject(i);
                        service.contact(tag(), c.getString("id"), c.getString("name"), c.getString("phone"));
                    }
                    break;
                }
                case "onwa":
                    service.contact(tag(), o.getString("id"), "", o.getString("phone"));
                    break;
                case "error":
                    service.error(o.getString("text"));
                    break;
                default:
                    return;
            }
            service.changed();
        } catch (JSONException e) {
            service.error("WhatsApp sent something unexpected");
        }
    }

    private void onMessage(JSONObject o) throws JSONException {
        Store store = service.store;
        String key = store.ensure(tag(), o.getString("id"));
        if (!o.optString("name").isEmpty()) store.set(key, "title", o.getString("name"));
        store.set(key, "is_group", o.getBoolean("group") ? 1 : 0);
        store.set(key, "expiry", o.getInt("expiry"));
        store.set(key, "muted", o.getBoolean("muted") ? 1 : 0);
        store.set(key, "archived", Wa.archived(o.getString("id")) ? 1 : 0);

        Store.Message m = new Store.Message();
        m.mid = o.getString("mid");
        m.date = o.getLong("ts");
        m.out = o.getBoolean("out");
        m.senderId = o.optString("sender");
        m.sender = o.optString("senderName");
        m.text = o.getString("text");
        m.reply = o.optString("reply");
        m.replyId = o.optString("replyId");
        JSONObject extra = o.optJSONObject("extra");
        if (extra != null) m.extra = extra.toString();
        boolean seen = store.has(key, m.mid);
        m.video = o.optBoolean("video");
        m.voice = o.optBoolean("voice");
        if (o.getBoolean("photo") || m.video || m.voice) {
            m.photo = o.optString("local");
            if (m.photo.isEmpty() && seen) m.photo = null;
        }
        long expiry = o.getInt("expiry");
        store.put(key, m, expiry > 0 ? m.date + expiry : 0);
        if (m.out) {
            store.set(key, "unread", 0);
        } else if (o.getBoolean("live") && !seen) {
            Store.Chat chat = store.chat(key);
            store.set(key, "unread", chat.unread + 1);
            service.incoming(key, m.voice ? "Voice message" : m.video ? "Video " + m.text : o.getBoolean("photo") ? "Photo " + m.text : m.text, m.date);
        }
    }
}
