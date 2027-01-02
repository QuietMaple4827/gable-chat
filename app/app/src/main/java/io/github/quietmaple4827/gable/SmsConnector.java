package io.github.quietmaple4827.gable;

import android.Manifest;
import android.app.Activity;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.database.ContentObserver;
import android.database.Cursor;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.provider.ContactsContract;
import android.provider.Telephony;
import android.telephony.SmsManager;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Plain text messages, alongside the phone's own SMS app, which stays the default. Gable only reads
 * Android's message store and asks Android to send; Android saves what is sent. It never changes
 * or deletes a text there, so nothing here can lose one. Picture and group messages (MMS) are shown
 * as they arrive; sending them is off until switched on, as carriers may charge.
 */
final class SmsConnector implements Connector {
    static final String[] PERMISSIONS = {Manifest.permission.READ_SMS, Manifest.permission.SEND_SMS,
            Manifest.permission.READ_CONTACTS};
    private static final String SENT = "io.github.quietmaple4827.gable.SMS_SENT";

    private final ConnectorService service;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Map<String, String> names = new HashMap<>();
    private boolean watching;

    private final ContentObserver observer = new ContentObserver(handler) {
        @Override
        public void onChange(boolean self) {
            // One text changes the store several times; read it once.
            handler.removeCallbacks(sync);
            handler.postDelayed(sync, 800);
        }
    };
    private final Runnable sync = this::sync;

    private final BroadcastReceiver sent = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            String file = intent.getStringExtra("file");
            if (file == null) {
                if (getResultCode() != Activity.RESULT_OK) {
                    service.error("A text message was not sent. Check your signal and try again.");
                }
                return;
            }
            new java.io.File(MmsFiles.folder(context), file).delete();
            String key = intent.getStringExtra("chat");
            String mid = intent.getStringExtra("mid");
            if (getResultCode() != Activity.RESULT_OK) {
                service.error("A picture or group message was not sent. Check mobile data and signal.");
                record(key, mid, intent.getStringExtra("text"), "(not sent)",
                        intent.getStringExtra("photo"), intent.getLongExtra("at", 0));
                return;
            }
            record(key, mid, intent.getStringExtra("text"), "", intent.getStringExtra("photo"),
                    intent.getLongExtra("at", 0));
            // Where Android saves its own copy, that one replaces Gable's.
            long at = intent.getLongExtra("at", 0);
            handler.postDelayed(() -> dropIfSaved(key, mid, at), 3000);
        }
    };

    SmsConnector(ConnectorService service) {
        this.service = service;
        service.registerReceiver(sent, new IntentFilter(SENT), Context.RECEIVER_NOT_EXPORTED);
        if (ready()) start();
    }

    /** False for a build that doesn't ask for SMS at all, which then doesn't offer it. */
    static boolean built(Context context) {
        try {
            String[] asked = context.getPackageManager().getPackageInfo(context.getPackageName(),
                    PackageManager.GET_PERMISSIONS).requestedPermissions;
            return asked != null && Arrays.asList(asked).contains(Manifest.permission.READ_SMS);
        } catch (PackageManager.NameNotFoundException e) {
            return false;
        }
    }

    private SharedPreferences prefs() {
        return service.getSharedPreferences("app", Context.MODE_PRIVATE);
    }

    boolean on() { return prefs().getBoolean("sms", false); }

    private boolean allowed() {
        for (String p : PERMISSIONS) {
            if (service.checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) return false;
        }
        return true;
    }

    void turnOn() {
        if (!allowed()) return;
        prefs().edit().putBoolean("sms", true).remove("sms_last").remove("mms_last").apply();
        start();
    }

    void turnOff() {
        prefs().edit().putBoolean("sms", false).remove("sms_last").remove("mms_last")
                .remove("mms_waiting").apply();
        if (watching) service.getContentResolver().unregisterContentObserver(observer);
        watching = false;
        handler.removeCallbacks(sync);
        service.forget(tag());
    }

    void close() {
        if (watching) service.getContentResolver().unregisterContentObserver(observer);
        service.unregisterReceiver(sent);
        handler.removeCallbacks(sync);
    }

    private void start() {
        if (!watching) {
            service.getContentResolver().registerContentObserver(Telephony.Sms.CONTENT_URI, true,
                    observer);
            service.getContentResolver().registerContentObserver(Telephony.MmsSms.CONTENT_URI, true,
                    observer);
            watching = true;
        }
        sync();
    }

    /**
     * Copies new texts into Gable. The first time it takes the latest thousand; after that only
     * newer ones, so a message deleted from Gable doesn't come back.
     */
    private void sync() {
        if (!ready()) return;
        recipients.clear();
        syncTexts();
        syncPictures();
        adopt();
        service.changed();
    }

    private void syncTexts() {
        long last = prefs().getLong("sms_last", -1);
        boolean first = last < 0;
        long newest = Math.max(last, 0);
        String[] columns = {"_id", "thread_id", "address", "date", "type", "body"};
        // A few older rows too, to catch a sent message that has since failed.
        String where = first ? null : "_id>" + (last - 20);
        try (Cursor c = service.getContentResolver().query(Telephony.Sms.CONTENT_URI, columns, where,
                null, "_id DESC")) {
            if (c == null) return;
            int count = 0;
            while (c.moveToNext() && count++ < 1000) {
                long id = c.getLong(0);
                int type = c.getInt(4);
                String address = c.getString(2);
                if (type == Telephony.Sms.MESSAGE_TYPE_DRAFT || address == null) continue;
                String key = Store.key(tag(), c.getString(1));
                boolean seen = !first && id <= last;
                if (seen && !service.store.has(key, String.valueOf(id))) continue;
                newest = Math.max(newest, id);
                service.store.ensure(tag(), c.getString(1));
                describe(key, c.getString(1), address);
                Store.Message m = new Store.Message();
                m.mid = String.valueOf(id);
                m.date = c.getLong(3) / 1000;
                m.order = id;
                m.out = type != Telephony.Sms.MESSAGE_TYPE_INBOX;
                m.senderId = address;
                m.sender = "";
                m.text = c.isNull(5) ? "" : c.getString(5);
                if (type == Telephony.Sms.MESSAGE_TYPE_FAILED) m.text += "  (not sent)";
                service.store.put(key, m, 0);
                if (!first && !seen && !m.out) arrived(key, m);
            }
        } catch (SecurityException e) {
            return;
        }
        prefs().edit().putLong("sms_last", newest).apply();
    }

    private void arrived(String key, Store.Message m) {
        if (key.equals(service.visibleChat)) return;
        Store.Chat chat = service.store.chat(key);
        if (chat == null) return;
        service.store.set(key, "unread", chat.unread + 1);
        // Off unless asked for: the phone's own messages app already says so.
        if (prefs().getBoolean("sms_notify", false)) {
            service.incoming(key, m.text.isEmpty() ? "Picture message" : m.text, m.date);
        }
    }

    /** As syncTexts, for picture and group messages, which Android keeps apart. */
    private void syncPictures() {
        long last = prefs().getLong("mms_last", -1);
        boolean first = last < 0;
        long newest = Math.max(last, 0);
        java.util.Set<String> waiting = new java.util.HashSet<>(
                prefs().getStringSet("mms_waiting", new java.util.HashSet<>()));
        java.util.Set<String> still = new java.util.HashSet<>();
        String[] columns = {"_id", "thread_id", "date", "msg_box", "m_type"};
        try (Cursor c = service.getContentResolver().query(Telephony.Mms.CONTENT_URI, columns,
                first ? null : "_id>" + (last - 20), null, "_id DESC")) {
            if (c == null) return;
            int count = 0;
            while (c.moveToNext() && count++ < 500) {
                long id = c.getLong(0);
                String thread = c.getString(1);
                int box = c.getInt(3), type = c.getInt(4);
                // 128 sent, 132 downloaded, 130 announced but not downloaded. The rest are receipts.
                if (box == Telephony.Mms.MESSAGE_BOX_DRAFTS || type != 128 && type != 130 && type != 132) {
                    continue;
                }
                boolean notYet = type == 130;
                String key = Store.key(tag(), thread);
                String mid = (notYet ? "n" : "m") + id;
                boolean seen = !first && id <= last;
                if (notYet) still.add(key + "|" + mid);
                if (seen && !service.store.has(key, mid)) continue;
                newest = Math.max(newest, id);
                String from = address(id, 137);
                service.store.ensure(tag(), thread);
                describe(key, thread, from);
                Store.Message m = new Store.Message();
                m.mid = mid;
                m.date = c.getLong(2);
                m.order = id;
                m.out = box != Telephony.Mms.MESSAGE_BOX_INBOX;
                m.senderId = from == null ? "" : from;
                m.sender = !m.out && from != null && recipients(thread).size() > 1 ? name(from) : "";
                if (notYet) m.text = "[picture message: download it in your messages app]";
                else parts(id, m);
                if (box == Telephony.Mms.MESSAGE_BOX_FAILED) m.text += "  (not sent)";
                boolean had = service.store.has(key, mid);
                service.store.put(key, m, 0);
                if (!first && !had && !seen && !m.out) arrived(key, m);
            }
        } catch (SecurityException | IllegalArgumentException e) {
            return;
        }
        // Once downloaded, the announcement is replaced by the message itself.
        for (String one : waiting) {
            if (still.contains(one)) continue;
            String[] split = one.split("\\|");
            try (Cursor c = service.getContentResolver().query(Telephony.Mms.CONTENT_URI,
                    new String[]{"_id"}, "_id=? AND m_type=130",
                    new String[]{split[1].substring(1)}, null)) {
                if (c != null && c.moveToFirst()) still.add(one);
                else service.withdraw(split[0], split[1]);
            }
        }
        prefs().edit().putLong("mms_last", newest).putStringSet("mms_waiting", still).apply();
    }

    /** The words and the picture or video of one MMS. The picture stays in Android's store. */
    private void parts(long id, Store.Message m) {
        StringBuilder words = new StringBuilder();
        try (Cursor c = service.getContentResolver().query(Uri.parse("content://mms/part"),
                new String[]{"_id", "ct", "text"}, "mid=?", new String[]{String.valueOf(id)}, null)) {
            while (c != null && c.moveToNext()) {
                String type = c.getString(1) == null ? "" : c.getString(1);
                if (type.equals("application/smil")) continue;
                if (type.equals("text/plain")) {
                    if (c.getString(2) != null) words.append(c.getString(2));
                } else if (type.startsWith("image/") || type.startsWith("video/")) {
                    // Further pictures in the same message are left to the messages app.
                    if (m.photo == null) {
                        m.photo = "content://mms/part/" + c.getLong(0);
                        m.video = type.startsWith("video/");
                    } else {
                        words.append(" [more in your messages app]");
                    }
                } else {
                    words.append("[attachment: open your messages app]");
                }
            }
        }
        m.text = words.toString().trim();
    }

    /** The sender (137) of one MMS. */
    private String address(long id, int type) {
        try (Cursor c = service.getContentResolver().query(
                Uri.parse("content://mms/" + id + "/addr"), new String[]{"address"},
                "type=" + type, null, null)) {
            if (c != null && c.moveToFirst() && !"insert-address-token".equals(c.getString(0))) {
                return c.getString(0);
            }
        }
        return null;
    }

    private final Map<String, List<String>> recipients = new HashMap<>();

    /** Everyone else in a thread, as Android's own list has it. */
    private List<String> recipients(String thread) {
        List<String> known = recipients.get(thread);
        if (known != null) return known;
        if (thread.startsWith("new:")) return Arrays.asList(thread.substring(4).split(","));
        List<String> numbers = new ArrayList<>();
        int expected = 0;
        Uri threads = Uri.parse("content://mms-sms/conversations?simple=true");
        try (Cursor c = service.getContentResolver().query(threads,
                new String[]{"recipient_ids"}, "_id=?", new String[]{thread}, null)) {
            if (c != null && c.moveToFirst() && c.getString(0) != null) {
                String[] ids = c.getString(0).trim().split(" ");
                expected = ids.length;
                // Asking for one address by its number returns nothing to apps on some phones,
                // so read the list and look them up in it.
                Map<String, String> all = new HashMap<>();
                try (Cursor a = service.getContentResolver().query(
                        Uri.parse("content://mms-sms/canonical-addresses"), null, null, null, null)) {
                    while (a != null && a.moveToNext()) all.put(a.getString(0), a.getString(1));
                }
                for (String id : ids) {
                    if (all.get(id) != null) numbers.add(all.get(id));
                }
            }
        } catch (SecurityException | IllegalArgumentException ignored) {
        }
        // Never send a group message to only some of the group.
        if (numbers.size() < expected) numbers.clear();
        // A conversation with one person also shows their number on its texts.
        if (numbers.isEmpty() && expected <= 1) {
            try (Cursor c = service.getContentResolver().query(Telephony.Sms.CONTENT_URI,
                    new String[]{"address"}, "thread_id=? AND address IS NOT NULL",
                    new String[]{thread}, "date DESC")) {
                if (c != null && c.moveToFirst()) numbers.add(c.getString(0));
            } catch (SecurityException ignored) {
            }
        }
        recipients.put(thread, numbers);
        return numbers;
    }

    private void describe(String key, String thread, String address) {
        List<String> all = recipients(thread);
        if (all.size() > 1) {
            List<String> who = new ArrayList<>();
            for (String number : all) who.add(name(number));
            service.store.set(key, "title", android.text.TextUtils.join(", ", who));
            service.store.set(key, "is_group", 1);
        } else if (all.size() == 1) {
            service.store.set(key, "title", name(all.get(0)));
        } else if (address != null) {
            service.store.set(key, "title", name(address));
        }
    }

    /**
     * The chat for texting these numbers. Android lets only the messages app create a conversation,
     * so where there is none yet Gable holds it under "new:" until Android has one.
     */
    String chatWith(java.util.Set<String> numbers) {
        java.util.Set<String> clean = new java.util.TreeSet<>();
        for (String number : numbers) clean.add(number.replaceAll("[^0-9+]", ""));
        recipients.clear();
        String thread = thread(clean);
        if (thread == null) thread = "new:" + android.text.TextUtils.join(",", clean);
        String key = service.store.ensure(tag(), thread);
        describe(key, thread, null);
        return key;
    }

    /** Numbers as they can be compared: the phone book often leaves out the country code. */
    private static java.util.Set<String> ends(java.util.Collection<String> numbers) {
        java.util.Set<String> all = new java.util.HashSet<>();
        for (String number : numbers) {
            String digits = number.replaceAll("[^0-9]", "");
            all.add(digits.substring(Math.max(0, digits.length() - 9)));
        }
        return all;
    }

    /** Android's conversation with exactly these people, among the latest, or null. */
    private String thread(java.util.Collection<String> numbers) {
        java.util.Set<String> wanted = ends(numbers);
        try (Cursor c = service.getContentResolver().query(
                Uri.parse("content://mms-sms/conversations?simple=true"), new String[]{"_id"},
                null, null, "date DESC")) {
            for (int i = 0; c != null && i < 100 && c.moveToNext(); i++) {
                if (ends(recipients(c.getString(0))).equals(wanted)) return c.getString(0);
            }
        } catch (SecurityException | IllegalArgumentException ignored) {
        }
        return null;
    }

    /** Once Android has made a conversation Gable was holding, the two become one. */
    private void adopt() {
        for (Store.Chat chat : service.store.chats()) {
            if (!chat.service.equals(tag()) || !chat.id.startsWith("new:")) continue;
            String thread = thread(recipients(chat.id));
            if (thread == null) continue;
            String key = service.store.ensure(tag(), thread);
            describe(key, thread, null);
            service.store.merge(chat.key, key);
            if (chat.key.equals(service.visibleChat)) service.openChat(key);
        }
    }

    /** Whether you have switched on sending picture and group messages. */
    boolean pictures() {
        return prefs().getBoolean("mms", false);
    }

    private void sendMms(String chat, List<String> to, String text, String photo, byte[] jpeg) {
        String name = "m" + System.nanoTime() + ".pdu";
        java.io.File file = new java.io.File(MmsFiles.folder(service), name);
        try {
            file.getParentFile().mkdirs();
            java.nio.file.Files.write(file.toPath(), Mms.request(name.replace(".pdu", ""), to, text, jpeg));
        } catch (java.io.IOException e) {
            service.error("Could not prepare that message");
            return;
        }
        String mid = "s" + System.currentTimeMillis();
        long at = System.currentTimeMillis() / 1000;
        record(chat, mid, text, "(sending)", photo, at);
        PendingIntent result = PendingIntent.getBroadcast(service, name.hashCode(),
                new Intent(SENT).setPackage(service.getPackageName()).putExtra("file", name)
                        .putExtra("chat", chat).putExtra("text", text).putExtra("photo", photo)
                        .putExtra("mid", mid).putExtra("at", at),
                PendingIntent.FLAG_IMMUTABLE);
        service.getSystemService(SmsManager.class).sendMultimediaMessage(service,
                new Uri.Builder().scheme("content").authority(service.getPackageName() + ".mms")
                        .appendPath(name).build(), null, null, result);
    }

    /** The picture made small enough for the carrier to take. */
    private byte[] fit(String path) {
        int limit = service.getSystemService(SmsManager.class).getCarrierConfigValues()
                .getInt(SmsManager.MMS_CONFIG_MAX_MESSAGE_SIZE, 300 * 1024) - 10 * 1024;
        android.graphics.Bitmap picture = android.graphics.BitmapFactory.decodeFile(path);
        for (int side = 1600; picture != null && side >= 320; side = side * 3 / 4) {
            float scale = Math.min(1f, (float) side / Math.max(picture.getWidth(), picture.getHeight()));
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            android.graphics.Bitmap.createScaledBitmap(picture,
                    Math.max(1, Math.round(picture.getWidth() * scale)),
                    Math.max(1, Math.round(picture.getHeight() * scale)), true)
                    .compress(android.graphics.Bitmap.CompressFormat.JPEG, 80, out);
            if (out.size() <= limit) return out.toByteArray();
        }
        return null;
    }

    /** Gable's own record of a picture or group message, as some phones keep none. */
    private void record(String key, String mid, String words, String state, String photo, long at) {
        if (service.store.chat(key) == null) return;
        Store.Message m = new Store.Message();
        m.mid = mid;
        m.date = at;
        m.out = true;
        m.senderId = "";
        m.sender = "";
        m.text = ((words == null ? "" : words) + "  " + state).trim();
        m.photo = photo;
        service.store.put(key, m, 0);
        service.changed();
    }

    private void dropIfSaved(String key, String mid, long at) {
        Store.Chat chat = service.store.chat(key);
        if (chat == null) return;
        try (Cursor c = service.getContentResolver().query(Telephony.Mms.CONTENT_URI,
                new String[]{"_id"}, "thread_id=? AND m_type=128 AND date>?",
                new String[]{chat.id, String.valueOf(at - 5)}, null)) {
            if (c == null || c.getCount() == 0) return;
        } catch (SecurityException e) {
            return;
        }
        service.store.delete(key, mid);
        service.changed();
    }

    private static final String SWITCH_ON =
            "Picture and group messages are off. Turn them on in Settings.";

    /** The contact's name for a number, or the number itself. */
    private String name(String address) {
        String known = names.get(address);
        if (known != null) return known;
        String name = address;
        Uri lookup = Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI,
                Uri.encode(address));
        try (Cursor c = service.getContentResolver().query(lookup,
                new String[]{ContactsContract.PhoneLookup.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst() && c.getString(0) != null) name = c.getString(0);
        } catch (SecurityException | IllegalArgumentException ignored) {
        }
        names.put(address, name);
        return name;
    }

    @Override public String tag() { return "SMS"; }
    @Override public String name() { return "SMS"; }
    @Override public boolean ready() { return on() && allowed(); }

    @Override
    public void sendText(Store.Chat chat, String text) {
        List<String> everyone = recipients(chat.id);
        if (everyone.size() > 1) {
            if (pictures()) sendMms(chat.key, everyone, text, null, null);
            else service.error(SWITCH_ON);
            return;
        }
        String to = address(chat);
        // Banks and the like often send from a name, which can't be answered.
        if (to == null || !to.matches("\\+?[0-9 ()\\-]{3,}")) {
            service.error("This sender can't receive replies. Nothing was sent.");
            return;
        }
        SmsManager sms = service.getSystemService(SmsManager.class);
        ArrayList<String> parts = sms.divideMessage(text);
        ArrayList<PendingIntent> results = new ArrayList<>();
        for (int i = 0; i < parts.size(); i++) {
            results.add(PendingIntent.getBroadcast(service, i,
                    new Intent(SENT).setPackage(service.getPackageName()),
                    PendingIntent.FLAG_IMMUTABLE));
        }
        sms.sendMultipartTextMessage(to, null, parts, results, null);
    }

    /** The number a thread is with, or null. */
    String address(Store.Chat chat) {
        recipients.remove(chat.id);
        List<String> all = recipients(chat.id);
        if (!all.isEmpty()) return all.get(0);
        try (Cursor c = service.getContentResolver().query(Telephony.Sms.CONTENT_URI,
                new String[]{"address"}, "thread_id=? AND address IS NOT NULL",
                new String[]{chat.id}, "date DESC")) {
            return c != null && c.moveToFirst() ? c.getString(0) : null;
        } catch (SecurityException e) {
            return null;
        }
    }

    private void textOnly() {
        service.error("SMS can't do that. WhatsApp or Telegram can.");
    }

    @Override
    public void sendPhoto(Store.Chat c, String path, int width, int height, String caption) {
        if (!pictures()) {
            service.error(SWITCH_ON);
            return;
        }
        List<String> to = recipients(c.id);
        byte[] jpeg = fit(path);
        if (to.isEmpty()) {
            service.error("Could not tell who this text chat is with. Nothing was sent.");
        } else if (jpeg == null) {
            service.error("Could not shrink that picture enough. Nothing was sent.");
        } else {
            sendMms(c.key, to, caption, path, jpeg);
        }
    }
    @Override public void sendVideo(Store.Chat c, Video video, String caption) { textOnly(); }
    @Override public void sendMention(Store.Chat c, String text, List<String[]> people) { sendText(c, text); }
    @Override public void requestMembers(Store.Chat c) { }
    @Override public void vote(Store.Chat c, Store.Message poll, List<Integer> choices) { }
    @Override public void sendVoice(Store.Chat c, String path, int seconds) { textOnly(); }
    @Override public void react(Store.Chat c, Store.Message m, String emoji) { textOnly(); }
    @Override public void deleteForEveryone(Store.Chat c, Store.Message m) { textOnly(); }
    @Override public void editText(Store.Chat c, Store.Message m, String text) { textOnly(); }
    /** SMS has no real replies, so the words being answered go along as text. */
    @Override
    public void sendReply(Store.Chat c, String text, Store.Message to) {
        String said = to.text == null || to.text.isEmpty() ? "Picture" : to.text.replace('\n', ' ');
        if (said.length() > 60) said = said.substring(0, 60) + "\u2026";
        sendText(c, "> " + said + "\n" + text);
    }
    @Override public void loadHistory(String chatId) { }
    @Override public void setTimer(Store.Chat chat, int seconds) { }
    @Override public void block(Store.Chat chat, boolean on) { }

    /** The contact's own picture, from this phone. */
    @Override
    public void loadPicture(Store.Chat chat) {
        String number = address(chat);
        if (number == null) return;
        Uri lookup = Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI,
                Uri.encode(number));
        try (Cursor c = service.getContentResolver().query(lookup,
                new String[]{ContactsContract.PhoneLookup.CONTACT_ID}, null, null, null)) {
            if (c == null || !c.moveToFirst()) return;
            Uri contact = android.content.ContentUris.withAppendedId(
                    ContactsContract.Contacts.CONTENT_URI, c.getLong(0));
            try (java.io.InputStream in = ContactsContract.Contacts.openContactPhotoInputStream(
                    service.getContentResolver(), contact)) {
                if (in == null) return;
                java.nio.file.Files.copy(in, Avatars.file(service, chat.key).toPath(),
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                service.changed();
            }
        } catch (SecurityException | IllegalArgumentException | java.io.IOException ignored) {
        }
    }
    @Override public void deleteChat(Store.Chat chat, Store.Message last) { }
    @Override public void markRead(String chatId, List<Store.Message> messages, boolean tell) { }
    @Override
    public void requestContacts() {
        if (!ready()) return;
        String[] columns = {ContactsContract.CommonDataKinds.Phone.NUMBER,
                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME};
        try (Cursor c = service.getContentResolver().query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI, columns, null, null, null)) {
            while (c != null && c.moveToNext()) {
                if (c.getString(0) == null || c.getString(1) == null) continue;
                service.contact(tag(), c.getString(0), c.getString(1), c.getString(0));
            }
        } catch (SecurityException ignored) {
        }
    }
    @Override public void lookup(String phone) { }
    @Override public void setNetwork(String type) { }
}
