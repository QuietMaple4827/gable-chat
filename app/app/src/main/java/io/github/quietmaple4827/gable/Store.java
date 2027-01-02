package io.github.quietmaple4827.gable;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import java.util.ArrayList;
import java.util.List;

/** Chats and messages, kept in the app's private storage. Used on the main thread only. */
final class Store extends SQLiteOpenHelper {
    static final class Chat {
        String key, service, id, title, lastText;
        boolean group, muted, archived, pinned, quiet;
        long lastDate;
        int unread, expiry;
        /** Gable's own timer: how long it keeps this chat's messages, in seconds; 0 is for good. */
        int keep;
        /** WhatsApp's Advanced Chat Privacy: 0 unknown, 1 on, 2 off. */
        int privacy;
    }

    static final class Message {
        String mid, senderId, sender, text, photo;
        /** The quoted message's ID, where known. */
        String replyId;
        /** A poll or a link preview, as JSON; null for neither. */
        String extra;
        long date, order;
        boolean out, video, voice;
        /** What to show under the message, and the emoji you put there ("" if none). */
        String reactions = "", myReaction = "";
        /** The words of the message this one replies to, or "". */
        String reply = "";
    }

    Store(Context context) {
        super(context, "messages.db", null, 12);
    }

    @Override
    public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE chats(key TEXT PRIMARY KEY, service TEXT, id TEXT, title TEXT DEFAULT '',"
                + " is_group INTEGER DEFAULT 0, unread INTEGER DEFAULT 0, expiry INTEGER DEFAULT 0,"
                + " muted INTEGER DEFAULT 0, cleared INTEGER DEFAULT 0, archived INTEGER DEFAULT 0)");
        db.execSQL("CREATE TABLE messages(chat TEXT, mid TEXT, date INTEGER, seq INTEGER, out INTEGER,"
                + " sender_id TEXT, sender TEXT, text TEXT, photo TEXT, expires INTEGER DEFAULT 0, video INTEGER DEFAULT 0, reply TEXT,"
                + " PRIMARY KEY(chat, mid))");
        db.execSQL("CREATE INDEX by_date ON messages(chat, date, seq)");
        createReactions(db);
        addAiColumns(db);
        addOwnColumns(db);
        addBlocked(db);
        addKeep(db);
        addReplyId(db);
        addExtra(db);
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int from, int to) {
        if (from < 2) db.execSQL("ALTER TABLE chats ADD COLUMN cleared INTEGER DEFAULT 0");
        if (from < 3) db.execSQL("ALTER TABLE chats ADD COLUMN archived INTEGER DEFAULT 0");
        if (from < 4) db.execSQL("ALTER TABLE messages ADD COLUMN video INTEGER DEFAULT 0");
        if (from < 5) createReactions(db);
        if (from < 6) db.execSQL("ALTER TABLE messages ADD COLUMN reply TEXT");
        if (from < 7) addAiColumns(db);
        if (from < 8) addOwnColumns(db);
        if (from < 9) addBlocked(db);
        if (from < 10) addKeep(db);
        if (from < 11) addReplyId(db);
        if (from < 12) addExtra(db);
    }

    /** Set from Gable itself; "muted" belongs to the service and gets overwritten. */
    private static void addOwnColumns(SQLiteDatabase db) {
        db.execSQL("ALTER TABLE chats ADD COLUMN pinned INTEGER DEFAULT 0");
        db.execSQL("ALTER TABLE chats ADD COLUMN quiet INTEGER DEFAULT 0");
    }

    private static void addBlocked(SQLiteDatabase db) {
        db.execSQL("ALTER TABLE chats ADD COLUMN blocked INTEGER DEFAULT 0");
    }

    private static void addExtra(SQLiteDatabase db) {
        db.execSQL("ALTER TABLE messages ADD COLUMN extra TEXT");
        db.execSQL("ALTER TABLE chats ADD COLUMN privacy INTEGER DEFAULT 0");
        db.execSQL("CREATE TABLE votes(chat TEXT, mid TEXT, voter TEXT, choices TEXT,"
                + " PRIMARY KEY(chat, mid, voter))");
    }

    static org.json.JSONObject pollOf(String extra) {
        return part(extra, "poll");
    }

    static org.json.JSONObject part(String extra, String name) {
        try {
            return extra == null ? null : new org.json.JSONObject(extra).optJSONObject(name);
        } catch (org.json.JSONException e) {
            return null;
        }
    }

    void setExtra(String chat, String mid, String extra) {
        getWritableDatabase().execSQL("UPDATE messages SET extra=? WHERE chat=? AND mid=?",
                new Object[]{extra, chat, mid});
    }

    /** One person's choices on a WhatsApp poll, replacing any they made before. */
    void vote(String chat, String mid, String voter, String choices) {
        ContentValues v = new ContentValues();
        v.put("chat", chat);
        v.put("mid", mid);
        v.put("voter", voter);
        v.put("choices", choices);
        getWritableDatabase().insertWithOnConflict("votes", null, v, SQLiteDatabase.CONFLICT_REPLACE);
    }

    /** Each voter's choices on one poll, by voter; "me" is you. */
    java.util.Map<String, String> votes(String chat, String mid) {
        java.util.Map<String, String> all = new java.util.HashMap<>();
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT voter, choices FROM votes WHERE chat=? AND mid=?", new String[]{chat, mid})) {
            while (c.moveToNext()) all.put(c.getString(0), c.getString(1));
        }
        return all;
    }

    private static void addReplyId(SQLiteDatabase db) {
        db.execSQL("ALTER TABLE messages ADD COLUMN reply_id TEXT");
    }

    private static void addKeep(SQLiteDatabase db) {
        db.execSQL("ALTER TABLE chats ADD COLUMN keep INTEGER DEFAULT 0");
    }

    private static void createReactions(SQLiteDatabase db) {
        // One row per person (WhatsApp) or per emoji with its count (Telegram).
        db.execSQL("CREATE TABLE reactions(chat TEXT, mid TEXT, who TEXT, emoji TEXT, n INTEGER,"
                + " mine INTEGER, PRIMARY KEY(chat, mid, who))");
    }

    /** ai: blocked because Meta's AI showed up. The WhatsApp side keeps the list too. */
    private static void addAiColumns(SQLiteDatabase db) {
        db.execSQL("ALTER TABLE chats ADD COLUMN ai INTEGER DEFAULT 0");
        db.execSQL("CREATE TABLE ai_users(who TEXT, chat TEXT, name TEXT, phone TEXT, date INTEGER,"
                + " PRIMARY KEY(who, chat))");
    }

    /** Takes the chat out of the list and throws away what was stored of it. */
    void blockForAi(String chat) {
        SQLiteDatabase db = getWritableDatabase();
        db.execSQL("UPDATE chats SET ai=1, unread=0 WHERE key=?", new Object[]{chat});
        db.delete("messages", "chat=?", new String[]{chat});
        tidy();
    }

    /** Someone who called Meta's AI into a chat you are in. */
    static final class AiUser {
        String chat, name, phone;
        long date;
    }

    /** Records a use. True if this person hasn't been reported for this chat before. */
    boolean addAiUser(String who, String chat, String name, String phone, long date) {
        SQLiteDatabase db = getWritableDatabase();
        boolean known;
        try (Cursor c = db.rawQuery("SELECT 1 FROM ai_users WHERE who=? AND chat=?",
                new String[]{who, chat})) {
            known = c.moveToFirst();
        }
        db.execSQL("INSERT OR REPLACE INTO ai_users(who, chat, name, phone, date) VALUES(?,?,?,?,"
                + "MAX(?, IFNULL((SELECT date FROM ai_users WHERE who=? AND chat=?), 0)))",
                new Object[]{who, chat, name, phone, date, who, chat});
        return !known;
    }

    List<AiUser> aiUsers() {
        List<AiUser> list = new ArrayList<>();
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT chat, name, phone, date FROM ai_users ORDER BY date DESC", null)) {
            while (c.moveToNext()) {
                AiUser u = new AiUser();
                u.chat = c.getString(0);
                u.name = c.getString(1);
                u.phone = c.getString(2);
                u.date = c.getLong(3);
                list.add(u);
            }
        }
        return list;
    }

    boolean hiddenForAi(String chat) {
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT 1 FROM chats WHERE key=? AND ai=1", new String[]{chat})) {
            return c.moveToFirst();
        }
    }

    void showAfterAi(String chat) {
        getWritableDatabase().execSQL("UPDATE chats SET ai=0 WHERE key=?", new Object[]{chat});
    }

    List<Chat> aiHidden() {
        List<Chat> list = new ArrayList<>();
        try (Cursor c = getReadableDatabase().rawQuery(
                CHATS + " WHERE c.ai=1 ORDER BY c.title", null)) {
            while (c.moveToNext()) list.add(read(c));
        }
        return list;
    }

    /** Sets one person's reaction; an empty emoji takes it off. */
    void react(String chat, String mid, String who, String emoji, int n, boolean mine) {
        SQLiteDatabase db = getWritableDatabase();
        db.delete("reactions", "chat=? AND mid=? AND who=?", new String[]{chat, mid, who});
        if (emoji.isEmpty()) return;
        db.execSQL("INSERT INTO reactions(chat, mid, who, emoji, n, mine) VALUES(?,?,?,?,?,?)",
                new Object[]{chat, mid, who, emoji, n, mine ? 1 : 0});
    }

    void clearReactions(String chat, String mid) {
        getWritableDatabase().delete("reactions", "chat=? AND mid=?", new String[]{chat, mid});
    }

    /** Drops reactions whose message has gone. */
    private void tidy() {
        getWritableDatabase().execSQL("DELETE FROM reactions WHERE NOT EXISTS (SELECT 1 FROM messages"
                + " WHERE messages.chat=reactions.chat AND messages.mid=reactions.mid)");
        getWritableDatabase().execSQL("DELETE FROM votes WHERE NOT EXISTS (SELECT 1 FROM messages"
                + " WHERE messages.chat=votes.chat AND messages.mid=votes.mid)");
    }

    private void addReactions(String chat, Message m) {
        StringBuilder shown = new StringBuilder();
        try (Cursor c = getReadableDatabase().rawQuery("SELECT emoji, SUM(n), MAX(mine) FROM reactions"
                + " WHERE chat=? AND mid=? GROUP BY emoji ORDER BY SUM(n) DESC", new String[]{chat, m.mid})) {
            while (c.moveToNext()) {
                if (shown.length() > 0) shown.append("  ");
                shown.append(c.getString(0));
                if (c.getInt(1) > 1) shown.append(' ').append(c.getInt(1));
                if (c.getInt(2) != 0) m.myReaction = c.getString(0);
            }
        }
        m.reactions = shown.toString();
    }

    static String key(String service, String id) {
        return service + ":" + id;
    }

    /** Creates the chat if needed. */
    String ensure(String service, String id) {
        String key = key(service, id);
        getWritableDatabase().execSQL("INSERT OR IGNORE INTO chats(key, service, id) VALUES(?,?,?)",
                new Object[]{key, service, id});
        return key;
    }

    void set(String chat, String column, Object value) {
        getWritableDatabase().execSQL("UPDATE chats SET " + column + "=? WHERE key=?",
                new Object[]{value, chat});
    }

    boolean has(String chat, String mid) {
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT 1 FROM messages WHERE chat=? AND mid=?", new String[]{chat, mid})) {
            return c.moveToFirst();
        }
    }

    /** Whether the person behind these addresses may change or remove a stored message. */
    boolean mayChange(String chat, String mid, String by, boolean mine, boolean admin) {
        try (Cursor c = getReadableDatabase().rawQuery("SELECT m.out, m.sender_id, c.is_group"
                + " FROM messages m JOIN chats c ON c.key=m.chat WHERE m.chat=? AND m.mid=?",
                new String[]{chat, mid})) {
            if (!c.moveToFirst()) return false;
            if (admin) return true;
            boolean out = c.getInt(0) != 0;
            if (mine || out) return mine && out;
            // One to one, anyone who isn't you is the other person.
            if (c.getInt(2) == 0) return true;
            return java.util.Arrays.asList(by.split(" ")).contains(c.getString(1));
        }
    }

    /** True if a different person's message already has this ID, which must not replace it. */
    private boolean takenByAnother(String chat, Message m) {
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT out, sender_id FROM messages WHERE chat=? AND mid=?", new String[]{chat, m.mid})) {
            if (!c.moveToFirst()) return false;
            if ((c.getInt(0) != 0) != m.out) return true;
            String was = c.getString(1);
            return !m.out && was != null && !was.isEmpty() && m.senderId != null
                    && !was.equals(m.senderId);
        }
    }

    /** Adds or updates a message, keeping a photo already saved for it. */
    void put(String chat, Message m, long expires) {
        // Don't bring back what was deleted when a service sends old messages again.
        if (m.date <= cleared(chat)) return;
        if (takenByAnother(chat, m)) return;
        // Nor what Gable's own timer has already removed.
        long keep = keep(chat);
        if (keep > 0 && m.date < System.currentTimeMillis() / 1000 - keep) return;
        ContentValues v = new ContentValues();
        v.put("date", m.date);
        v.put("seq", m.order);
        v.put("out", m.out ? 1 : 0);
        v.put("sender_id", m.senderId);
        v.put("sender", m.sender);
        v.put("text", m.text);
        v.put("expires", expires);
        // The video column holds 2 for a voice note.
        v.put("video", m.voice ? 2 : m.video ? 1 : 0);
        if (!m.reply.isEmpty()) v.put("reply", m.reply);
        if (m.replyId != null && !m.replyId.isEmpty()) v.put("reply_id", m.replyId);
        if (m.photo != null) v.put("photo", m.photo);
        if (m.extra != null) v.put("extra", m.extra);
        SQLiteDatabase db = getWritableDatabase();
        if (db.update("messages", v, "chat=? AND mid=?", new String[]{chat, m.mid}) == 0) {
            v.put("chat", chat);
            v.put("mid", m.mid);
            db.insert("messages", null, v);
        }
    }

    /** Deletes a message that was taken back. True if that left nothing unread in the chat. */
    boolean withdraw(String chat, String mid) {
        SQLiteDatabase db = getWritableDatabase();
        boolean none = false;
        try (Cursor c = db.rawQuery("SELECT c.unread, (SELECT COUNT(*) FROM messages a WHERE a.chat=b.chat"
                + " AND a.out=0 AND (a.date>b.date OR (a.date=b.date AND a.seq>b.seq)))"
                + " FROM messages b JOIN chats c ON c.key=b.chat WHERE b.chat=? AND b.mid=? AND b.out=0",
                new String[]{chat, mid})) {
            // It was unread if fewer messages came after it than are unread.
            if (c.moveToFirst() && c.getInt(1) < c.getInt(0)) {
                set(chat, "unread", c.getInt(0) - 1);
                none = c.getInt(0) == 1;
            }
        }
        delete(chat, mid);
        return none;
    }

    /** A stored message's words, or "" if it isn't here. */
    String text(String chat, String mid) {
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT text FROM messages WHERE chat=? AND mid=?", new String[]{chat, mid})) {
            return c.moveToFirst() && !c.isNull(0) ? c.getString(0) : "";
        }
    }

    void setText(String chat, String mid, String text) {
        getWritableDatabase().execSQL("UPDATE messages SET text=? WHERE chat=? AND mid=?",
                new Object[]{text, chat, mid});
    }

    void setPhoto(String chat, String mid, String photo) {
        getWritableDatabase().execSQL("UPDATE messages SET photo=? WHERE chat=? AND mid=?",
                new Object[]{photo, chat, mid});
    }

    void delete(String chat, String mid) {
        getWritableDatabase().delete("messages", "chat=? AND mid=?", new String[]{chat, mid});
        tidy();
    }

    private long cleared(String chat) {
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT cleared FROM chats WHERE key=?", new String[]{chat})) {
            return c.moveToFirst() ? c.getLong(0) : 0;
        }
    }

    /** Deletes a chat's messages here. It comes back if something newer arrives. */
    void clear(String chat, long now) {
        long upTo = now;
        for (Message m : messages(chat)) upTo = Math.max(upTo, m.date);
        SQLiteDatabase db = getWritableDatabase();
        db.delete("messages", "chat=?", new String[]{chat});
        db.execSQL("UPDATE chats SET cleared=?, unread=0 WHERE key=?", new Object[]{upTo, chat});
        tidy();
    }

    /** Moves one chat's messages into another and drops the first. */
    void merge(String from, String to) {
        SQLiteDatabase db = getWritableDatabase();
        db.execSQL("UPDATE OR IGNORE messages SET chat=? WHERE chat=?", new Object[]{to, from});
        db.delete("messages", "chat=?", new String[]{from});
        db.delete("chats", "key=?", new String[]{from});
    }

    void forget(String service) {
        SQLiteDatabase db = getWritableDatabase();
        db.delete("messages", "chat IN (SELECT key FROM chats WHERE service=?)", new String[]{service});
        db.delete("chats", "service=?", new String[]{service});
        if (service.equals("WA")) db.delete("ai_users", null, null);
        tidy();
    }

    /** Removes what has expired, by the service's timer or Gable's. True if anything went. */
    boolean purge() {
        String now = String.valueOf(System.currentTimeMillis() / 1000);
        SQLiteDatabase db = getWritableDatabase();
        int gone = db.delete("messages", "expires>0 AND expires<?", new String[]{now});
        gone += db.delete("messages", "date < CAST(? AS INTEGER) - (SELECT keep FROM chats"
                + " WHERE chats.key=messages.chat AND keep>0)", new String[]{now});
        if (gone > 0) tidy();
        return gone > 0;
    }

    private long keep(String chat) {
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT keep FROM chats WHERE key=?", new String[]{chat})) {
            return c.moveToFirst() ? c.getLong(0) : 0;
        }
    }

    private static final String CHATS = "SELECT c.key, c.service, c.id, c.title, c.is_group, c.unread,"
            + " c.expiry, c.muted, m.date,"
            + " CASE WHEN m.photo IS NOT NULL AND m.text='' THEN CASE m.video WHEN 2 THEN 'Voice message' WHEN 1 THEN 'Video' ELSE 'Photo' END ELSE m.text END, m.sender, m.out, c.archived, c.pinned, c.quiet, c.keep, c.privacy"
            + " FROM chats c LEFT JOIN messages m ON m.rowid ="
            + " (SELECT rowid FROM messages WHERE chat=c.key ORDER BY date DESC, seq DESC LIMIT 1)";

    private static Chat read(Cursor c) {
        Chat chat = new Chat();
        chat.key = c.getString(0);
        chat.service = c.getString(1);
        chat.id = c.getString(2);
        chat.title = c.getString(3);
        chat.group = c.getInt(4) != 0;
        chat.unread = c.getInt(5);
        chat.expiry = c.getInt(6);
        chat.muted = c.getInt(7) != 0;
        chat.archived = c.getInt(12) != 0;
        chat.pinned = c.getInt(13) != 0;
        chat.quiet = c.getInt(14) != 0;
        chat.keep = c.getInt(15);
        chat.privacy = c.getInt(16);
        chat.lastDate = c.getLong(8);
        String text = c.getString(9);
        if (text == null) text = "";
        String sender = c.getString(10);
        if (c.getInt(11) != 0) text = "You: " + text;
        else if (chat.group && sender != null && !sender.isEmpty()) text = sender + ": " + text;
        chat.lastText = c.isNull(8) ? "" : text;
        return chat;
    }

    List<Chat> chats() {
        List<Chat> list = new ArrayList<>();
        try (Cursor c = getReadableDatabase().rawQuery(
                CHATS + " WHERE c.ai=0 AND c.blocked=0 AND c.title<>'' AND (m.date IS NOT NULL OR c.keep>0 OR (c.is_group=1 AND c.cleared=0))"
                        + " ORDER BY c.pinned DESC, m.date DESC, c.title", null)) {
            while (c.moveToNext()) list.add(read(c));
        }
        return list;
    }

    /** People blocked from Gable. */
    List<Chat> blocked() {
        List<Chat> list = new ArrayList<>();
        try (Cursor c = getReadableDatabase().rawQuery(
                CHATS + " WHERE c.blocked=1 ORDER BY c.title", null)) {
            while (c.moveToNext()) list.add(read(c));
        }
        return list;
    }

    boolean isBlocked(String chat) {
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT 1 FROM chats WHERE key=? AND blocked=1", new String[]{chat})) {
            return c.moveToFirst();
        }
    }

    /** Every photo and video address a message still points to. */
    java.util.Set<String> photos() {
        java.util.Set<String> all = new java.util.HashSet<>();
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT photo FROM messages WHERE photo IS NOT NULL", null)) {
            while (c.moveToNext()) all.add(c.getString(0));
        }
        return all;
    }

    Chat chat(String key) {
        try (Cursor c = getReadableDatabase().rawQuery(CHATS + " WHERE c.key=?", new String[]{key})) {
            return c.moveToFirst() ? read(c) : null;
        }
    }

    /** The latest messages of a chat, oldest first. */
    List<Message> messages(String chat) {
        List<Message> list = new ArrayList<>();
        try (Cursor c = getReadableDatabase().rawQuery("SELECT * FROM (SELECT mid, date, seq, out,"
                + " sender_id, sender, text, photo, video, reply, reply_id, extra FROM messages WHERE chat=?"
                + " ORDER BY date DESC, seq DESC LIMIT 300) ORDER BY date, seq", new String[]{chat})) {
            while (c.moveToNext()) {
                Message m = new Message();
                m.mid = c.getString(0);
                m.date = c.getLong(1);
                m.order = c.getLong(2);
                m.out = c.getInt(3) != 0;
                m.senderId = c.getString(4);
                m.sender = c.getString(5);
                m.text = c.getString(6);
                m.photo = c.getString(7);
                m.video = c.getInt(8) == 1;
                m.voice = c.getInt(8) == 2;
                m.reply = c.isNull(9) ? "" : c.getString(9);
                m.replyId = c.getString(10);
                m.extra = c.getString(11);
                addReactions(chat, m);
                list.add(m);
            }
        }
        return list;
    }
}
