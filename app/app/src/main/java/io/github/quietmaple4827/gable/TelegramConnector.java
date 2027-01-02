package io.github.quietmaple4827.gable;

import android.os.Build;
import android.os.Handler;
import android.os.Looper;

import org.drinkless.tdlib.JsonClient;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Telegram through TDLib's JSON interface. Never log message text, numbers or codes. */
final class TelegramConnector implements Connector {
    private final ConnectorService service;
    private final Handler main = new Handler(Looper.getMainLooper());
    private int client;
    private static final class Photo {
        String chat, mid, saveName, extension = ".jpg";
        boolean avatar;
    }

    private final Map<Integer, Photo> wantedPhotos = new HashMap<>();
    private final Map<Long, String> users = new HashMap<>();
    private final Map<Long, String> phones = new HashMap<>();
    /** Channels are left out: showing them would require showing Telegram's ads. */
    private final Set<Long> channels = new HashSet<>();
    private String network = "networkTypeOther";

    String authState = "";
    /** The user's own reminder for the two-step password, and why the last login step failed. */
    String passwordHint = "", loginError = "";

    TelegramConnector(ConnectorService service) {
        this.service = service;
        JsonClient.execute("{\"@type\":\"setLogVerbosityLevel\",\"new_verbosity_level\":1}");
        client = JsonClient.createClientId();
        new Thread(() -> {
            while (true) {
                String result = JsonClient.receive(10);
                if (result != null) main.post(() -> handle(result));
            }
        }, "tdlib").start();
        send(obj("getOption", "name", "version"));
    }

    void logOut() {
        send(obj("logOut"));
    }

    static JSONObject obj(String type, Object... pairs) {
        try {
            JSONObject o = new JSONObject().put("@type", type);
            for (int i = 0; i < pairs.length; i += 2) o.put((String) pairs[i], pairs[i + 1]);
            return o;
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
    }

    private void send(JSONObject request) {
        JsonClient.send(client, request.toString());
    }

    public String tag() { return "TG"; }
    public String name() { return "Telegram"; }
    public boolean ready() { return authState.equals("authorizationStateReady"); }

    boolean checking;

    void submit(String value) {
        if (value.isEmpty()) {
            loginError = "the box was empty";
            service.changed();
            return;
        }
        checking = true;
        loginError = "";
        // The step only, never what was typed.
        service.log("TG sending " + authState.replace("authorizationStateWait", ""));
        service.changed();
        switch (authState) {
            case "authorizationStateWaitPhoneNumber":
                send(obj("setAuthenticationPhoneNumber", "phone_number", value));
                break;
            case "authorizationStateWaitCode":
                send(obj("checkAuthenticationCode", "code", value));
                break;
            case "authorizationStateWaitPassword":
                send(obj("checkAuthenticationPassword", "password", value));
                break;
            default:
        }
    }

    public void sendText(Store.Chat chat, String text) {
        send(obj("sendMessage", "chat_id", Long.parseLong(chat.id), "input_message_content",
                obj("inputMessageText", "text", obj("formattedText", "text", text))));
    }

    public void editText(Store.Chat chat, Store.Message message, String text) {
        send(obj("editMessageText", "chat_id", Long.parseLong(chat.id), "message_id", message.order,
                "input_message_content",
                obj("inputMessageText", "text", obj("formattedText", "text", text))));
    }

    @Override
    public void sendReply(Store.Chat chat, String text, Store.Message to) {
        send(obj("sendMessage", "chat_id", Long.parseLong(chat.id),
                "reply_to", obj("inputMessageReplyToMessage", "message_id", to.order),
                "input_message_content",
                obj("inputMessageText", "text", obj("formattedText", "text", text))));
    }

    public void sendPhoto(Store.Chat chat, String path, int width, int height, String caption) {
        send(obj("sendMessage", "chat_id", Long.parseLong(chat.id), "input_message_content",
                obj("inputMessagePhoto", "photo", obj("inputPhoto",
                        "photo", obj("inputFileLocal", "path", path),
                        "width", width, "height", height),
                        "caption", obj("formattedText", "text", caption))));
    }

    public void sendMention(Store.Chat chat, String text, java.util.List<String[]> people) {
        JSONArray entities = new JSONArray();
        for (String[] person : people) {
            String tag = "@" + person[1];
            // Telegram counts in UTF-16, as Java's strings do.
            int at = text.indexOf(tag);
            if (at >= 0) {
                entities.put(obj("textEntity", "offset", at, "length", tag.length(), "type",
                        obj("textEntityTypeMentionName", "user_id", Long.parseLong(person[0]))));
            }
        }
        send(obj("sendMessage", "chat_id", Long.parseLong(chat.id), "input_message_content",
                obj("inputMessageText", "text",
                        obj("formattedText", "text", text, "entities", entities))));
    }

    @Override
    public void requestMembers(Store.Chat chat) {
        send(obj("searchChatMembers", "chat_id", Long.parseLong(chat.id), "query", "", "limit", 100,
                "filter", null, "@extra", "members:" + chat.key));
    }

    @Override
    public void vote(Store.Chat chat, Store.Message poll, java.util.List<Integer> choices) {
        send(obj("setPollAnswer", "chat_id", Long.parseLong(chat.id), "message_id", poll.order,
                "option_ids", new JSONArray(choices)));
    }

    private static String pollExtra(JSONObject poll) throws JSONException {
        JSONArray options = poll.getJSONArray("options");
        JSONArray names = new JSONArray(), counts = new JSONArray(), mine = new JSONArray();
        for (int i = 0; i < options.length(); i++) {
            JSONObject option = options.getJSONObject(i);
            names.put(option.getJSONObject("text").getString("text"));
            counts.put(option.optInt("voter_count"));
            if (option.optBoolean("is_chosen")) mine.put(i);
        }
        return new JSONObject().put("poll", new JSONObject().put("options", names)
                .put("counts", counts).put("mine", mine)
                .put("many", poll.optBoolean("allows_multiple_answers"))).toString();
    }

    @Override
    public void sendVoice(Store.Chat chat, String path, int seconds) {
        send(obj("sendMessage", "chat_id", Long.parseLong(chat.id), "input_message_content",
                obj("inputMessageVoiceNote", "voice_note", obj("inputVoiceNote",
                        "voice_note", obj("inputFileLocal", "path", path), "duration", seconds))));
    }

    @Override
    public void sendVideo(Store.Chat chat, Video v, String caption) {
        JSONObject video = obj("inputVideo", "video", obj("inputFileLocal", "path", v.path),
                "duration", v.seconds, "width", v.width, "height", v.height,
                "supports_streaming", true);
        try {
            if (v.thumbWidth > 0) {
                video.put("thumbnail", obj("inputThumbnail", "thumbnail",
                        obj("inputFileLocal", "path", v.thumbPath),
                        "width", v.thumbWidth, "height", v.thumbHeight));
            }
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
        send(obj("sendMessage", "chat_id", Long.parseLong(chat.id), "input_message_content",
                obj("inputMessageVideo", "video", video,
                        "caption", obj("formattedText", "text", caption))));
    }

    public void react(Store.Chat chat, Store.Message m, String emoji) {
        long id = Long.parseLong(chat.id);
        if (emoji.isEmpty()) {
            send(obj("removeMessageReaction", "chat_id", id, "message_id", m.order,
                    "reaction_type", obj("reactionTypeEmoji", "emoji", m.myReaction)));
        } else {
            send(obj("addMessageReaction", "chat_id", id, "message_id", m.order,
                    "reaction_type", obj("reactionTypeEmoji", "emoji", emoji),
                    "update_recent_reactions", true));
        }
    }

    public void deleteForEveryone(Store.Chat chat, Store.Message m) {
        delete(chat, m, true);
    }

    /** Without everyone, the message goes from your own Telegram devices only. */
    void delete(Store.Chat chat, Store.Message m, boolean everyone) {
        send(obj("deleteMessages", "chat_id", Long.parseLong(chat.id),
                "message_ids", new JSONArray().put(m.order), "revoke", everyone));
    }

    /** Telegram reports the whole set of reactions each time, so replace what is stored. */
    private void reactions(String chat, String mid, JSONObject interaction) throws JSONException {
        service.store.clearReactions(chat, mid);
        JSONObject all = interaction == null ? null : interaction.optJSONObject("reactions");
        JSONArray list = all == null ? null : all.optJSONArray("reactions");
        for (int i = 0; list != null && i < list.length(); i++) {
            JSONObject r = list.getJSONObject(i);
            // Custom emoji can't be drawn here, so they show as a star.
            String emoji = r.getJSONObject("type").optString("emoji", "\u2b50");
            service.store.react(chat, mid, emoji, emoji, r.getInt("total_count"),
                    r.optBoolean("is_chosen"));
        }
    }

    /** Fetches an older video the user tapped. */
    void downloadVideo(String chatId, String mid) {
        send(obj("getMessage", "chat_id", Long.parseLong(chatId), "message_id", Long.parseLong(mid),
                "@extra", "video"));
    }

    public void loadHistory(String chatId) {
        history(chatId, 0, "history:first:" + chatId);
    }

    private void history(String chatId, long from, String extra) {
        send(obj("getChatHistory", "chat_id", Long.parseLong(chatId), "from_message_id", from,
                "offset", 0, "limit", 50, "only_local", false, "@extra", extra));
    }

    public void deleteChat(Store.Chat chat, Store.Message last) {
        send(obj("deleteChatHistory", "chat_id", Long.parseLong(chat.id),
                "remove_from_chat_list", true, "revoke", false, "@extra", "deleted:" + chat.key));
    }

    public void block(Store.Chat chat, boolean on) {
        // A one-to-one chat has the same number as the person.
        send(obj("setMessageSenderBlockList",
                "sender_id", obj("messageSenderUser", "user_id", Long.parseLong(chat.id)),
                "block_list", on ? obj("blockListMain") : null,
                "@extra", (on ? "block:" : "unblock:") + chat.key));
    }

    void createGroup(String title, java.util.List<String> ids) {
        org.json.JSONArray people = new org.json.JSONArray();
        for (String id : ids) people.put(Long.parseLong(id));
        send(obj("createNewBasicGroupChat", "user_ids", people, "title", title,
                "message_auto_delete_time", 0, "@extra", "newgroup"));
    }

    @Override
    public void setTimer(Store.Chat chat, int seconds) {
        // Telegram answers with updateChatMessageAutoDeleteTime.
        send(obj("setChatMessageAutoDeleteTime", "chat_id", Long.parseLong(chat.id),
                "message_auto_delete_time", seconds));
    }

    @Override
    public void loadPicture(Store.Chat chat) {
        send(obj("getChat", "chat_id", Long.parseLong(chat.id), "@extra", "avatar:" + chat.key));
    }

    @Override
    public void markRead(String chatId, List<Store.Message> messages, boolean tell) {
        // Telegram has no way to mark something read without its sender seeing that.
        if (!tell) return;
        JSONArray ids = new JSONArray();
        for (Store.Message m : messages) ids.put(m.order);
        send(obj("viewMessages", "chat_id", Long.parseLong(chatId), "message_ids", ids,
                "force_read", true));
    }

    public void requestContacts() {
        if (ready()) send(obj("getContacts", "@extra", "contacts"));
    }

    public void lookup(String phone) {
        if (ready()) {
            send(obj("searchUserByPhoneNumber", "phone_number", phone, "only_local", false,
                    "@extra", "lookup:" + phone));
        }
    }

    /** A person's number if Telegram shares it with you, or "". */
    String phone(String userId) {
        String known = phones.get(Long.parseLong(userId));
        return known == null ? "" : known;
    }

    /** Starts (or finds) the private chat with a contact, then opens it. */
    void startChat(String userId) {
        send(obj("createPrivateChat", "user_id", Long.parseLong(userId), "force", false,
                "@extra", "open"));
    }

    public void setNetwork(String type) {
        network = type;
        if (authState.equals("authorizationStateReady")) {
            send(obj("setNetworkType", "type", obj(network)));
        }
    }

    private void handle(String json) {
        try {
            JSONObject o = new JSONObject(json);
            if (o.optInt("@client_id") != client) return;
            String extra = o.optString("@extra");
            Store store = service.store;
            switch (o.getString("@type")) {
                case "updateAuthorizationState":
                    JSONObject auth = o.getJSONObject("authorization_state");
                    passwordHint = auth.optString("password_hint");
                    loginError = "";
                    checking = false;
                    onAuth(auth.getString("@type"));
                    break;
                case "updateOption":
                    // Telegram's clock, so delays stay right even if the phone's clock is off.
                    if (o.getString("name").equals("unix_time")) {
                        service.clockOffset = o.getJSONObject("value").getLong("value")
                                - System.currentTimeMillis() / 1000;
                    }
                    return;
                case "updateUser": {
                    JSONObject u = o.getJSONObject("user");
                    users.put(u.getLong("id"), fullName(u));
                    phones.put(u.getLong("id"), u.optString("phone_number"));
                    if (u.optBoolean("is_contact")) contact(u);
                    return;
                }
                case "updateChatMessageAutoDeleteTime":
                    store.set(chatKey(o.getLong("chat_id")), "expiry",
                            o.getInt("message_auto_delete_time"));
                    break;
                case "updateNewChat":
                    onNewChat(o.getJSONObject("chat"));
                    break;
                case "createdBasicGroupChat": {
                    JSONObject failed = o.optJSONObject("failed_to_add_members");
                    if (failed != null && failed.optJSONArray("failed_to_add_members") != null
                            && failed.getJSONArray("failed_to_add_members").length() > 0) {
                        service.error("Some people couldn't be added, often because of their "
                                + "privacy settings");
                    }
                    service.openChat(Store.key(tag(), String.valueOf(o.getLong("chat_id"))));
                    break;
                }
                case "chat":
                    if (extra.startsWith("avatar:")) {
                        wantAvatar(extra.substring("avatar:".length()), o.optJSONObject("photo"));
                    } else if (extra.equals("open")) {
                        onNewChat(o);
                        service.openChat(Store.key(tag(), String.valueOf(o.getLong("id"))));
                    }
                    break;
                case "updateChatLastMessage": {
                    // Loaded chats often get their latest message separately, not with the chat.
                    JSONObject last = o.optJSONObject("last_message");
                    if (last == null || channels.contains(o.getLong("chat_id"))) return;
                    add(last);
                    break;
                }
                case "ok":
                    if (extra.startsWith("deleted:")) {
                        service.deleteHere(extra.substring("deleted:".length()));
                    } else if (extra.startsWith("block:") || extra.startsWith("unblock:")) {
                        service.blocked(extra.substring(extra.indexOf(':') + 1),
                                extra.startsWith("block:"));
                    } else {
                        return;
                    }
                    break;
                case "updateChatAddedToList":
                case "updateChatRemovedFromList":
                    if (channels.contains(o.getLong("chat_id")) || !o.getJSONObject("chat_list")
                            .getString("@type").equals("chatListArchive")) return;
                    store.set(chatKey(o.getLong("chat_id")), "archived",
                            o.getString("@type").equals("updateChatAddedToList") ? 1 : 0);
                    break;
                case "updateMessageInteractionInfo":
                    if (channels.contains(o.getLong("chat_id"))) return;
                    reactions(chatKey(o.getLong("chat_id")), String.valueOf(o.getLong("message_id")),
                            o.optJSONObject("interaction_info"));
                    break;
                case "updateChatTitle":
                    if (!channels.contains(o.getLong("chat_id"))) {
                        store.set(chatKey(o.getLong("chat_id")), "title", o.getString("title"));
                    }
                    break;
                case "updateChatReadInbox":
                    if (!channels.contains(o.getLong("chat_id"))) {
                        store.set(chatKey(o.getLong("chat_id")), "unread", o.getInt("unread_count"));
                        if (o.getInt("unread_count") == 0) {
                            service.dismiss(chatKey(o.getLong("chat_id")));
                        }
                    }
                    break;
                case "updateChatNotificationSettings":
                    if (!channels.contains(o.getLong("chat_id"))) {
                        store.set(chatKey(o.getLong("chat_id")), "muted",
                                muted(o.getJSONObject("notification_settings")));
                    }
                    break;
                case "updateNewMessage":
                    onNewMessage(o.getJSONObject("message"));
                    break;
                case "updateMessageSendSucceeded": {
                    JSONObject m = o.getJSONObject("message");
                    if (channels.contains(m.getLong("chat_id"))) return;
                    store.delete(chatKey(m.getLong("chat_id")), String.valueOf(o.getLong("old_message_id")));
                    add(m);
                    fetchMedia(m, null);
                    break;
                }
                case "message":
                    if (!extra.equals("video")) return;
                    fetchMedia(o, saveName(o));
                    break;
                case "updateMessageSendFailed":
                    service.error("Telegram could not send: " + o.getJSONObject("error").optString("message"));
                    break;
                case "updateMessageContent":
                    if (o.getJSONObject("new_content").getString("@type").equals("messagePoll")) {
                        store.setExtra(chatKey(o.getLong("chat_id")), String.valueOf(o.getLong("message_id")),
                                pollExtra(o.getJSONObject("new_content").getJSONObject("poll")));
                    }
                    if (o.getJSONObject("new_content").getString("@type").equals("messageText")) {
                        store.setText(chatKey(o.getLong("chat_id")), String.valueOf(o.getLong("message_id")),
                                o.getJSONObject("new_content").getJSONObject("text").getString("text"));
                    }
                    break;
                case "updateDeleteMessages": {
                    // Deleted or expired for real, not just dropped from the library's cache.
                    if (!o.optBoolean("is_permanent") || o.optBoolean("from_cache")) return;
                    JSONArray ids = o.getJSONArray("message_ids");
                    for (int i = 0; i < ids.length(); i++) {
                        service.withdraw(chatKey(o.getLong("chat_id")), String.valueOf(ids.getLong(i)));
                    }
                    break;
                }
                case "updateFile":
                    onFile(o.getJSONObject("file"));
                    break;
                case "chatMembers": {
                    if (!extra.startsWith("members:")) break;
                    JSONArray found = o.getJSONArray("members");
                    java.util.List<String[]> people = new java.util.ArrayList<>();
                    for (int i = 0; i < found.length(); i++) {
                        long user = found.getJSONObject(i).getJSONObject("member_id").optLong("user_id");
                        String name = users.get(user);
                        if (name != null) people.add(new String[]{String.valueOf(user), name});
                    }
                    service.members(extra.substring("members:".length()), people);
                    break;
                }
                case "messages": {
                    JSONArray list = o.getJSONArray("messages");
                    long oldest = 0;
                    for (int i = 0; i < list.length(); i++) {
                        JSONObject m = list.optJSONObject(i);
                        if (m == null || channels.contains(m.getLong("chat_id"))) continue;
                        add(m);
                        // Older videos wait for a tap; they can be large.
                        if (!isType(m, "messageVideo")) fetchMedia(m, null);
                        oldest = m.getLong("id");
                    }
                    // The first answer is often just what is stored locally, so ask once more.
                    if (extra.startsWith("history:first:") && oldest != 0) {
                        history(extra.substring("history:first:".length()), oldest, "history:more");
                    }
                    break;
                }
                case "users":
                    if (extra.equals("contacts")) {
                        JSONArray ids = o.getJSONArray("user_ids");
                        for (int i = 0; i < ids.length(); i++) {
                            send(obj("getUser", "user_id", ids.getLong(i), "@extra", "contact"));
                        }
                    }
                    return;
                case "user":
                    if (extra.equals("contact") || extra.startsWith("lookup:")) {
                        if (extra.startsWith("lookup:") && o.optString("phone_number").isEmpty()) {
                            o.put("phone_number", extra.substring("lookup:".length()));
                        }
                        contact(o);
                    }
                    break;
                case "error":
                    // Telegram's error names hold no message text, numbers or codes.
                    service.log("TG error " + o.optInt("code") + " " + o.optString("message"));
                    if (!ready()) {
                        loginError = o.optString("message");
                        checking = false;
                    }
                    // 404 means "no more chats" or "no such person", which are not faults.
                    if (o.optInt("code") != 404 && !extra.startsWith("lookup:")) {
                        service.error("Telegram: " + o.optString("message"));
                    }
                    break;
                default:
                    return;
            }
            service.changed();
        } catch (JSONException e) {
            service.error("Telegram sent something unexpected");
        }
    }

    private static String fullName(JSONObject user) {
        return (user.optString("first_name") + " " + user.optString("last_name")).trim();
    }

    private void contact(JSONObject user) throws JSONException {
        String name = fullName(user);
        if (!name.isEmpty()) {
            service.contact(tag(), String.valueOf(user.getLong("id")), name, user.optString("phone_number"));
        }
    }

    private static int muted(JSONObject settings) {
        return !settings.optBoolean("use_default_mute_for") && settings.optInt("mute_for") > 0 ? 1 : 0;
    }

    private String chatKey(long chatId) {
        return service.store.ensure(tag(), String.valueOf(chatId));
    }

    private void onNewChat(JSONObject c) throws JSONException {
        long id = c.getLong("id");
        JSONObject type = c.getJSONObject("type");
        if (type.optBoolean("is_channel")) {
            channels.add(id);
            return;
        }
        String key = chatKey(id);
        Store store = service.store;
        store.set(key, "title", c.optString("title"));
        store.set(key, "expiry", c.optInt("message_auto_delete_time"));
        store.set(key, "is_group", type.getString("@type").equals("chatTypePrivate") ? 0 : 1);
        store.set(key, "unread", c.optInt("unread_count"));
        JSONArray lists = c.optJSONArray("chat_lists");
        boolean archived = false;
        for (int i = 0; lists != null && i < lists.length(); i++) {
            archived |= lists.getJSONObject(i).getString("@type").equals("chatListArchive");
        }
        store.set(key, "archived", archived ? 1 : 0);
        JSONObject settings = c.optJSONObject("notification_settings");
        if (settings != null) store.set(key, "muted", muted(settings));
        JSONObject last = c.optJSONObject("last_message");
        if (last != null) add(last);
    }

    private void onAuth(String state) {
        authState = state;
        service.log("TG " + state.replace("authorizationState", ""));
        if (state.equals("authorizationStateWaitTdlibParameters")) {
            File dir = new File(service.getFilesDir(), "telegram");
            send(obj("setTdlibParameters",
                    "database_directory", new File(dir, "db").getAbsolutePath(),
                    "files_directory", new File(dir, "files").getAbsolutePath(),
                    "use_file_database", true,
                    "use_chat_info_database", true,
                    "use_message_database", true,
                    "use_secret_chats", false,
                    "api_id", service.apiId(),
                    "api_hash", service.apiHash(),
                    "system_language_code", "en",
                    "device_model", Build.MODEL,
                    "application_version", "0.1"));
        } else if (state.equals("authorizationStateClosed")) {
            // Logged out: forget what was stored for that account and start afresh.
            service.forget(tag());
            wantedPhotos.clear();
            users.clear();
            channels.clear();
            client = JsonClient.createClientId();
            send(obj("getOption", "name", "version"));
        } else if (state.equals("authorizationStateReady")) {
            send(obj("setNetworkType", "type", obj(network)));
            send(obj("loadChats", "chat_list", obj("chatListMain"), "limit", 100));
        }
    }

    private void add(JSONObject m) throws JSONException {
        JSONObject content = m.getJSONObject("content");
        String type = content.getString("@type");
        Store.Message message = new Store.Message();
        message.mid = String.valueOf(m.getLong("id"));
        message.date = m.optLong("date");
        message.order = m.getLong("id");
        message.out = m.optBoolean("is_outgoing");
        if (type.equals("messagePoll")) {
            JSONObject poll = content.getJSONObject("poll");
            message.text = "Poll: " + poll.getJSONObject("question").getString("text");
            message.extra = pollExtra(poll);
        } else if (type.equals("messageText")) {
            message.text = content.getJSONObject("text").getString("text");
            JSONObject link = content.optJSONObject("link_preview");
            if (link != null && !link.optString("title").isEmpty()) {
                JSONObject about = link.optJSONObject("description");
                message.extra = new JSONObject().put("link", new JSONObject()
                        .put("title", link.getString("title"))
                        .put("about", about == null ? "" : about.optString("text"))).toString();
            }
        } else if (type.equals("messagePhoto")) {
            message.text = content.getJSONObject("caption").optString("text");
            message.photo = "";
        } else if (type.equals("messageVideo") || type.equals("messageAnimation")) {
            message.text = content.getJSONObject("caption").optString("text");
            message.photo = "";
            message.video = true;
        } else if (type.equals("messageCall")) {
            message.text = callText(content, message.out);
        } else if (type.equals("messageVoiceNote")) {
            message.text = content.getJSONObject("caption").optString("text");
            message.photo = "";
            message.voice = true;
        } else if (type.equals("messageContact")) {
            message.text = contactText(content);
        } else if (type.equals("messageContactRegistered")) {
            message.text = "Joined Telegram";
        } else {
            message.text = "[not supported yet]";
        }
        JSONObject sender = m.optJSONObject("sender_id");
        if (sender != null && sender.has("user_id")) {
            message.senderId = String.valueOf(sender.getLong("user_id"));
            message.sender = users.get(sender.getLong("user_id"));
        }
        String key = chatKey(m.getLong("chat_id"));
        // "" marks a photo not downloaded yet; don't overwrite one we already have.
        if ("".equals(message.photo) && service.store.has(key, message.mid)) message.photo = null;
        JSONObject reply = m.optJSONObject("reply_to");
        if (reply != null && reply.optString("@type").equals("messageReplyToMessage")) {
            JSONObject quote = reply.optJSONObject("quote");
            String quoted = quote != null ? quote.getJSONObject("text").getString("text")
                    : service.store.text(key, String.valueOf(reply.optLong("message_id")));
            message.reply = quoted.isEmpty() ? "Earlier message" : quoted;
            message.replyId = String.valueOf(reply.optLong("message_id"));
        }
        service.store.put(key, message, 0);
        reactions(key, message.mid, m.optJSONObject("interaction_info"));
    }

    private void onNewMessage(JSONObject m) throws JSONException {
        if (channels.contains(m.getLong("chat_id"))) return;
        add(m);
        boolean out = m.optBoolean("is_outgoing");
        JSONObject content = m.getJSONObject("content");
        boolean photo = isType(m, "messagePhoto"), gif = isType(m, "messageAnimation");
        boolean video = gif || isType(m, "messageVideo");
        boolean large = video && videoFile(content).optLong("expected_size") > 64L << 20;
        if (!large) fetchMedia(m, out ? null : saveName(m));
        if (out) return;
        String text = photo ? "Photo " + content.getJSONObject("caption").optString("text")
                : video ? (gif ? "GIF " : "Video ") + content.getJSONObject("caption").optString("text")
                : isType(m, "messageText") ? content.getJSONObject("text").getString("text")
                : isType(m, "messageCall") ? callText(content, false)
                : isType(m, "messageContact") ? contactText(content)
                : isType(m, "messageVoiceNote") ? "Voice message"
                : isType(m, "messagePoll") ? "Poll"
                : isType(m, "messageContactRegistered") ? "Joined Telegram" : "[not supported yet]";
        service.incoming(chatKey(m.getLong("chat_id")), text, m.optLong("date"));
    }

    private static String contactText(JSONObject content) throws JSONException {
        JSONObject c = content.getJSONObject("contact");
        String name = (c.optString("first_name") + " " + c.optString("last_name")).trim();
        String phone = c.optString("phone_number");
        if (!phone.isEmpty() && !phone.startsWith("+")) phone = "+" + phone;
        return "Contact: " + name + (phone.isEmpty() ? "" : "\n" + phone);
    }

    private static String callText(JSONObject content, boolean out) throws JSONException {
        String kind = content.optBoolean("is_video") ? "video call" : "voice call";
        String end = content.getJSONObject("discard_reason").getString("@type");
        boolean unanswered = end.equals("callDiscardReasonMissed")
                || end.equals("callDiscardReasonDeclined");
        if (!unanswered) return Character.toUpperCase(kind.charAt(0)) + kind.substring(1);
        return out ? "Unanswered " + kind : "Missed " + kind;
    }

    private static boolean isType(JSONObject message, String type) throws JSONException {
        return message.getJSONObject("content").getString("@type").equals(type);
    }

    private static JSONObject videoFile(JSONObject content) throws JSONException {
        String kind = content.has("animation") ? "animation" : "video";
        return media(content).getJSONObject(kind);
    }

    /** A video, or a GIF, which Telegram calls an animation. */
    private static JSONObject media(JSONObject content) throws JSONException {
        return content.getJSONObject(content.has("animation") ? "animation" : "video");
    }

    /** The gallery name, or null where the sender blocks saving or the media self-destructs. */
    private static String saveName(JSONObject m) throws JSONException {
        JSONObject content = m.getJSONObject("content");
        if (m.optBoolean("is_outgoing") || !m.optBoolean("can_be_saved", false)
                || content.optBoolean("is_secret") || !m.isNull("self_destruct_type")) return null;
        return "telegram-" + m.getLong("chat_id") + "-" + m.getLong("id");
    }

    /** Downloads a photo or video so it can be shown; saveName also puts it in the gallery. */
    private void fetchMedia(JSONObject m, String saveName) throws JSONException {
        JSONObject content = m.getJSONObject("content");
        boolean video = isType(m, "messageVideo") || isType(m, "messageAnimation");
        boolean voice = isType(m, "messageVoiceNote");
        if (!(video || voice || isType(m, "messagePhoto")) || content.optBoolean("is_secret")
                || !m.isNull("self_destruct_type")) return;
        Photo wanted = new Photo();
        JSONObject file;
        if (voice) {
            file = content.getJSONObject("voice_note").getJSONObject("voice");
            saveName = null;
        } else if (video) {
            file = videoFile(content);
            String mime = media(content).optString("mime_type");
            wanted.extension = mime.contains("webm") ? ".webm"
                    : mime.contains("quicktime") ? ".mov" : ".mp4";
        } else {
            JSONArray sizes = content.getJSONObject("photo").getJSONArray("sizes");
            if (sizes.length() == 0) return;
            JSONObject best = sizes.getJSONObject(0);
            for (int i = 1; i < sizes.length(); i++) {
                JSONObject s = sizes.getJSONObject(i);
                if (s.getInt("width") > best.getInt("width")) best = s;
            }
            file = best.getJSONObject("photo");
        }
        wanted.chat = chatKey(m.getLong("chat_id"));
        wanted.mid = String.valueOf(m.getLong("id"));
        wanted.saveName = saveName;
        wantedPhotos.put(file.getInt("id"), wanted);
        if (file.getJSONObject("local").optBoolean("is_downloading_completed")) {
            onFile(file);
        } else {
            send(obj("downloadFile", "file_id", file.getInt("id"), "priority", 1,
                    "offset", 0, "limit", 0, "synchronous", false));
        }
    }

    private void wantAvatar(String chatKey, JSONObject photo) throws JSONException {
        if (photo == null) return;
        JSONObject small = photo.getJSONObject("small");
        Photo wanted = new Photo();
        wanted.chat = chatKey;
        wanted.avatar = true;
        wantedPhotos.put(small.getInt("id"), wanted);
        if (small.getJSONObject("local").optBoolean("is_downloading_completed")) {
            onFile(small);
        } else {
            send(obj("downloadFile", "file_id", small.getInt("id"), "priority", 1, "offset", 0,
                    "limit", 0, "synchronous", false));
        }
    }

    private void onFile(JSONObject file) throws JSONException {
        JSONObject local = file.getJSONObject("local");
        if (!local.optBoolean("is_downloading_completed")) return;
        Photo wanted = wantedPhotos.remove(file.getInt("id"));
        if (wanted == null) return;
        String path = local.getString("path");
        if (wanted.avatar) {
            try {
                java.nio.file.Files.copy(new File(path).toPath(),
                        Avatars.file(service, wanted.chat).toPath(),
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                service.changed();
            } catch (java.io.IOException ignored) {
            }
            return;
        }
        if (wanted.saveName != null && ConnectorService.pref(service, "save_photos", true)) {
            String saved = service.savePhoto(new File(path), wanted.saveName + wanted.extension);
            if (saved != null) path = saved;
        }
        service.store.setPhoto(wanted.chat, wanted.mid, path);
    }
}
