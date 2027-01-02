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
 * Android's message store and asks Android to send; Android saves what is sent. It never writes to
 * or deletes from that store, so nothing here can lose a text. No picture or group messages yet.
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
            handler.postDelayed(sync, 400);
        }
    };
    private final Runnable sync = this::sync;

    private final BroadcastReceiver sent = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (getResultCode() != Activity.RESULT_OK) {
                service.error("A text message was not sent. Check your signal and try again.");
            }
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
        prefs().edit().putBoolean("sms", true).remove("sms_last").apply();
        start();
    }

    void turnOff() {
        prefs().edit().putBoolean("sms", false).remove("sms_last").apply();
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
                service.store.set(key, "title", name(address));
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
                // No notification: the main SMS app already gives one.
                if (!first && !seen && !m.out && !key.equals(service.visibleChat)) {
                    Store.Chat chat = service.store.chat(key);
                    if (chat != null) service.store.set(key, "unread", chat.unread + 1);
                }
            }
        } catch (SecurityException e) {
            return;
        }
        prefs().edit().putLong("sms_last", newest).apply();
        service.changed();
    }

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
        try (Cursor c = service.getContentResolver().query(Telephony.Sms.CONTENT_URI,
                new String[]{"address"}, "thread_id=? AND address IS NOT NULL",
                new String[]{chat.id}, "date DESC")) {
            return c != null && c.moveToFirst() ? c.getString(0) : null;
        } catch (SecurityException e) {
            return null;
        }
    }

    private void textOnly() {
        service.error("SMS in Gable is text only for now.");
    }

    @Override public void sendPhoto(Store.Chat c, String path, int width, int height, String caption) { textOnly(); }
    @Override public void sendVideo(Store.Chat c, Video video, String caption) { textOnly(); }
    @Override public void sendMention(Store.Chat c, String text, List<String[]> people) { sendText(c, text); }
    @Override public void requestMembers(Store.Chat c) { }
    @Override public void vote(Store.Chat c, Store.Message poll, List<Integer> choices) { }
    @Override public void sendVoice(Store.Chat c, String path, int seconds) { textOnly(); }
    @Override public void react(Store.Chat c, Store.Message m, String emoji) { textOnly(); }
    @Override public void deleteForEveryone(Store.Chat c, Store.Message m) { textOnly(); }
    @Override public void editText(Store.Chat c, Store.Message m, String text) { textOnly(); }
    @Override public void sendReply(Store.Chat c, String text, Store.Message to) { sendText(c, text); }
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
    @Override public void requestContacts() { }
    @Override public void lookup(String phone) { }
    @Override public void setNetwork(String type) { }
}
