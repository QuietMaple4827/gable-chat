package org.onebox.test;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.ContentValues;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.Uri;
import android.os.Binder;
import android.os.Handler;
import android.os.IBinder;
import android.os.PowerManager;
import android.provider.MediaStore;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintWriter;
import java.nio.file.Files;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Keeps the connections alive while the screen is off, and owns the stored messages. */
public class ConnectorService extends Service {
    final class LocalBinder extends Binder {
        ConnectorService service() { return ConnectorService.this; }
    }

    interface Listener {
        void changed();
        void openChat(String key);
    }

    private static final long DAY = 24L * 60 * 60 * 1000;

    Store store;
    TelegramConnector telegram;
    WhatsAppConnector whatsapp;
    Listener listener;
    /** The chat on screen right now, which needs no notification. */
    String visibleChat;
    long clockOffset;
    final Map<String, Contact> contacts = new LinkedHashMap<>();

    private final Handler handler = new Handler(android.os.Looper.getMainLooper());
    private ConnectivityManager.NetworkCallback networkCallback;
    private PowerManager.WakeLock wakeLock;
    private String lastNetwork = "";
    private boolean changePending;

    private final Runnable hourly = new Runnable() {
        public void run() {
            store.purge();
            remindAboutWhatsApp();
            changed();
            handler.postDelayed(this, 60 * 60 * 1000);
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel(
                "service", "Running in background", NotificationManager.IMPORTANCE_LOW));
        nm.createNotificationChannel(new NotificationChannel(
                "messages", "Messages", NotificationManager.IMPORTANCE_HIGH));
        nm.createNotificationChannel(new NotificationChannel(
                "reminders", "Reminders", NotificationManager.IMPORTANCE_DEFAULT));
        startForeground(1, new Notification.Builder(this, "service")
                        .setSmallIcon(R.drawable.ic_bubble)
                        .setContentTitle(getApplicationInfo().loadLabel(getPackageManager()) + " is connected")
                        .setContentIntent(openApp("chat", null))
                        .build(),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING);
        log("service started");
        // Without this the phone dozes, keepalives go out late and WhatsApp hangs up every minute.
        wakeLock = getSystemService(PowerManager.class)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "onebox:connection");
        wakeLock.acquire();

        store = new Store(this);
        if (!prefs("app").contains("wa_opened")) whatsAppOpened();
        if (apiId() != 0) connectTelegram();
        whatsapp = new WhatsAppConnector(this);

        networkCallback = new ConnectivityManager.NetworkCallback() {
            @Override
            public void onCapabilitiesChanged(Network n, NetworkCapabilities caps) {
                setNetwork(caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
                        ? "networkTypeMobile" : "networkTypeWiFi");
            }

            @Override
            public void onLost(Network n) {
                setNetwork("networkTypeNone");
            }
        };
        getSystemService(ConnectivityManager.class)
                .registerDefaultNetworkCallback(networkCallback, handler);
        handler.post(hourly);
    }

    private void setNetwork(String type) {
        if (type.equals(lastNetwork)) return;
        lastNetwork = type;
        log("network " + type);
        if (telegram != null) telegram.setNetwork(type);
        if (whatsapp != null) whatsapp.setNetwork(type);
    }

    private SharedPreferences prefs(String name) { return getSharedPreferences(name, MODE_PRIVATE); }
    int apiId() { return prefs("keys").getInt("api_id", 0); }
    String apiHash() { return prefs("keys").getString("api_hash", ""); }

    void saveTelegramKeys(int id, String hash) {
        prefs("keys").edit().putInt("api_id", id).putString("api_hash", hash).apply();
        connectTelegram();
        changed();
    }

    private void connectTelegram() {
        if (telegram == null) telegram = new TelegramConnector(this);
        if (!lastNetwork.isEmpty()) telegram.setNetwork(lastNetwork);
    }

    Connector connector(String tag) {
        return tag.equals("WA") ? whatsapp : telegram;
    }

    /** Refreshes the screen soon; many updates in a row become one refresh. */
    void changed() {
        if (changePending) return;
        changePending = true;
        handler.postDelayed(() -> {
            changePending = false;
            if (listener != null) listener.changed();
        }, 150);
    }

    void openChat(String key) {
        if (listener != null) listener.openChat(key);
    }

    void error(String message) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show();
    }

    /** Records that a service knows a person. Entries are merged by phone number. */
    void contact(String tag, String id, String name, String phone) {
        String digits = phone.replaceAll("[^0-9]", "");
        String key = digits.isEmpty() ? tag + ":" + id : digits;
        Contact c = contacts.get(key);
        if (c == null) {
            c = new Contact();
            c.phone = digits;
            contacts.put(key, c);
        }
        if (!name.isEmpty() && (c.name.isEmpty() || tag.equals("WA"))) c.name = name;
        c.ids.put(tag, id);
        changed();
    }

    void requestContacts() {
        if (telegram != null) telegram.requestContacts();
        whatsapp.requestContacts();
    }

    private PendingIntent openApp(String extra, String value) {
        Intent i = new Intent(this, MainActivity.class).putExtra(extra, value);
        return PendingIntent.getActivity(this, (extra + value).hashCode(), i,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    /** Takes a chat out of Gable because Meta's AI showed up, and says so. */
    void blockForAi(String key) {
        store.blockForAi(key);
        dismiss(key);
        Store.Chat chat = store.chat(key);
        String who = chat == null || chat.title.isEmpty() ? "a chat" : chat.title;
        remind(key.hashCode(), "Gable blocked a chat: Meta AI", "Meta AI or Muse showed up in " + who
                + ". Gable no longer takes its messages. WhatsApp still has them.", "settings");
    }

    /** Names the person, so you can decide what to do about them. */
    void aiUser(String chatKey, String who, String name, String phone, long date) {
        if (!store.addAiUser(who, chatKey, name, phone, date)) return;
        remind(("ai " + who + chatKey).hashCode(), name + " used Meta AI", aiPlace(chatKey, name)
                + ". Open Gable's Settings for their number.", "settings");
    }

    /** Where it happened: in your own chat with them, or in a group. */
    String aiPlace(String chatKey, String name) {
        Store.Chat chat = store.chat(chatKey);
        if (chat == null || !chat.group) return "In your chat with them";
        return "In the group " + (chat.title.isEmpty() ? "(no name)" : chat.title);
    }

    void incoming(String key, String text, long sentAt) {
        Store.Chat chat = store.chat(key);
        if (chat == null) return;
        // Delay only, never content.
        log(chat.service + " message, delay "
                + (System.currentTimeMillis() / 1000 + clockOffset - sentAt) + "s");
        if (key.equals(visibleChat) || chat.muted || chat.archived) return;
        getSystemService(NotificationManager.class).notify(key, 2,
                new Notification.Builder(this, "messages")
                        .setSmallIcon(R.drawable.ic_bubble)
                        .setColor(0xFFA84C25)
                        .setContentTitle(chat.title)
                        .setContentText(text)
                        .setCategory(Notification.CATEGORY_MESSAGE)
                        .setVisibility(Notification.VISIBILITY_PRIVATE)
                        .setContentIntent(openApp("chat", key))
                        .setAutoCancel(true)
                        .build());
    }

    /** Removes a chat from Gable only. */
    void deleteHere(String key) {
        store.clear(key, System.currentTimeMillis() / 1000 + clockOffset);
        dismiss(key);
        changed();
    }

    /** Drops everything stored for one service, after logging out of it. */
    void forget(String tag) {
        for (Store.Chat chat : store.chats()) {
            if (chat.service.equals(tag)) dismiss(chat.key);
        }
        store.forget(tag);
        for (Contact c : contacts.values()) c.ids.remove(tag);
        contacts.values().removeIf(c -> c.ids.isEmpty());
        changed();
    }

    void dismiss(String key) {
        getSystemService(NotificationManager.class).cancel(key, 2);
    }

    // WhatsApp logs linked devices out if the phone app goes unopened for 14 days.

    void whatsAppOpened() {
        prefs("app").edit().putLong("wa_opened", System.currentTimeMillis()).apply();
        getSystemService(NotificationManager.class).cancel(3);
    }

    /** Days left to open WhatsApp, going by the last time it was opened from here. */
    int whatsAppDaysLeft() {
        long opened = prefs("app").getLong("wa_opened", System.currentTimeMillis());
        return (int) Math.max(0, 14 - (System.currentTimeMillis() - opened) / DAY);
    }

    private void remindAboutWhatsApp() {
        // No nagging someone who only uses Telegram.
        if (whatsapp == null || !whatsapp.linked()) return;
        long last = prefs("app").getLong("wa_reminded", 0);
        if (whatsAppDaysLeft() > 4 || System.currentTimeMillis() - last < DAY) return;
        prefs("app").edit().putLong("wa_reminded", System.currentTimeMillis()).apply();
        remind("Open WhatsApp to stay linked",
                "About " + whatsAppDaysLeft() + " days left. Tap to open it.", "openwa");
    }

    void relinkNeeded() {
        remind("WhatsApp was unlinked", "Tap to link it again.", "settings");
    }

    void whatsAppStopped(String why) {
        remind(4, "Gable stopped WhatsApp", "Check official WhatsApp, then open Gable to try again. ("
                + why + ")", "settings");
    }

    private void remind(String title, String text, String action) {
        remind(3, title, text, action);
    }

    private void remind(int id, String title, String text, String action) {
        getSystemService(NotificationManager.class).notify(id,
                new Notification.Builder(this, "reminders")
                        .setSmallIcon(R.drawable.ic_bubble)
                        .setContentTitle(title)
                        .setContentText(text)
                        .setStyle(new Notification.BigTextStyle().bigText(text))
                        .setContentIntent(openApp(action, "1"))
                        .setAutoCancel(true)
                        .build());
    }

    /** Puts a received photo or video in Pictures/OneBox and returns its address, or null. */
    String savePhoto(File from, String name) {
        ContentValues v = new ContentValues();
        v.put(MediaStore.Images.Media.DISPLAY_NAME, name);
        boolean video = !name.endsWith(".jpg");
        v.put(MediaStore.Images.Media.MIME_TYPE, !video ? "image/jpeg"
                : name.endsWith(".webm") ? "video/webm"
                : name.endsWith(".mov") ? "video/quicktime" : "video/mp4");
        v.put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/OneBox");
        Uri uri = getContentResolver().insert(video
                ? MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                : MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v);
        if (uri == null) return null;
        try (OutputStream out = getContentResolver().openOutputStream(uri)) {
            Files.copy(from.toPath(), out);
            return uri.toString();
        } catch (IOException e) {
            getContentResolver().delete(uri, null, null);
            error("Could not save to the gallery");
            return null;
        }
    }

    void log(String line) {
        File file = new File(getExternalFilesDir(null), "test.log");
        if (file.length() > 200_000) file.delete();
        try (PrintWriter w = new PrintWriter(new FileOutputStream(file, true))) {
            w.println(new SimpleDateFormat("MM-dd HH:mm:ss", Locale.US).format(new Date()) + " " + line);
        } catch (IOException ignored) {
        }
    }

    @Override
    public void onDestroy() {
        handler.removeCallbacks(hourly);
        if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
        super.onDestroy();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        return START_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return new LocalBinder();
    }
}
