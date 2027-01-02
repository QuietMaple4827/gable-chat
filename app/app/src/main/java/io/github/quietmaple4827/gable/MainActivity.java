package io.github.quietmaple4827.gable;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ComponentName;
import android.content.Intent;
import android.content.ServiceConnection;
import android.graphics.Bitmap;
import android.graphics.ImageDecoder;
import android.net.Uri;
import android.os.Bundle;
import android.os.IBinder;
import android.os.PowerManager;
import android.provider.MediaStore;
import android.provider.Settings;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.text.format.DateFormat;
import android.util.LruCache;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.ViewConfiguration;
import android.window.OnBackInvokedCallback;
import android.window.OnBackInvokedDispatcher;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.widget.AbsListView;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.function.Function;

/** The screens: chat list, chat, new chat and settings. */
public class MainActivity extends Activity implements ConnectorService.Listener {
    private static final class Rows<T> extends BaseAdapter implements AbsListView.OnScrollListener {
        List<T> items = new ArrayList<>();
        private final Function<T, View> view;
        private boolean moving, waiting;

        Rows(Function<T, View> view) { this.view = view; }

        /** Redraws now, or once the list stops moving: redrawing would cut a scroll short. */
        void show(List<T> next) {
            if (moving) {
                pending = next;
                waiting = true;
                return;
            }
            items = next;
            notifyDataSetChanged();
        }

        private List<T> pending;

        @Override
        public void onScrollStateChanged(AbsListView list, int state) {
            moving = state != SCROLL_STATE_IDLE;
            if (!moving && waiting) {
                waiting = false;
                show(pending);
            }
        }

        @Override
        public void onScroll(AbsListView list, int first, int visible, int total) { }

        public int getCount() { return items.size(); }
        public T getItem(int i) { return items.get(i); }
        public long getItemId(int i) { return i; }
        public View getView(int i, View old, ViewGroup parent) { return view.apply(items.get(i)); }
    }

    private final LruCache<String, Bitmap> pictures = new LruCache<>(60);
    private Look look;
    private ConnectorService service;
    private FrameLayout root;
    private boolean resumed;

    private String page = "chats";
    private String built = "";
    private String chatKey;
    private String search = "";
    private Contact picked;
    /** While making a group: which service it is on, and who has been ticked (their IDs there). */
    private String groupService;
    private final java.util.Set<String> members = new java.util.LinkedHashSet<>();
    /** The message being replied to, and the bar above the box that shows it. */
    private Store.Message replyTo;
    private TextView replyBar;
    private EditText replyBox;
    private boolean longPressed;
    private Store.Message editing;
    /** The screen that covers everything until you unlock, or null. */
    private android.app.Dialog lockScreen;
    private boolean asking;
    private static boolean unlocked;
    private static long leftAt;
    private String callChat;
    private boolean callVideo;
    private boolean waOpen, tgOpen;
    private TextView waRow, tgRow, smsRow;

    private Rows<Store.Chat> chatRows;
    private Rows<Store.Message> messageRows;
    private Rows<Contact> contactRows;
    private ListView messageList;
    private Uri cameraShot;
    /** People named in the message being written: {id, name}. */
    private final List<String[]> mentions = new ArrayList<>();
    private Button micButton;
    private android.media.MediaRecorder recorder;
    private File recording;
    private String recordingChat, playingId;
    private long recordingSince;
    private android.media.MediaPlayer voicePlayer;
    private LinearLayout banner, sheet;
    private TextView waStatus, tgStatus;

    private final ServiceConnection connection = new ServiceConnection() {
        public void onServiceConnected(ComponentName n, IBinder b) {
            service = ((ConnectorService.LocalBinder) b).service();
            service.listener = MainActivity.this;
            built = "";
            handle(getIntent());
        }

        public void onServiceDisconnected(ComponentName n) {
            service = null;
        }
    };

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        look = new Look(this);
        root = new FrameLayout(this);
        root.setBackgroundColor(look.bg);
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            android.graphics.Insets i = insets.getInsets(
                    WindowInsets.Type.systemBars() | WindowInsets.Type.ime());
            v.setPadding(i.left, i.top, i.right, i.bottom);
            return WindowInsets.CONSUMED;
        });
        setContentView(root);
        secure(getWindow());
        int bars = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
        getWindow().getInsetsController().setSystemBarsAppearance(look.dark ? 0 : bars, bars);
        requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 1);
        startForegroundService(new Intent(this, ConnectorService.class));
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (service != null) handle(intent);
    }

    /** Follows a tapped notification, then draws. */
    private void handle(Intent intent) {
        // After any lock screen is up, so that nothing shows over it.
        if (isShare(intent)) root.post(this::takeShare);
        String chat = intent.getStringExtra("chat");
        if (chat != null) {
            open(chat);
        } else if (intent.hasExtra("settings")) {
            go("settings");
        } else {
            if (intent.hasExtra("openwa")) openWhatsApp();
            render();
        }
        intent.removeExtra("chat");
        intent.removeExtra("settings");
        intent.removeExtra("openwa");
    }

    @Override
    protected void onDestroy() {
        if (lockScreen != null) lockScreen.dismiss();
        lockScreen = null;
        super.onDestroy();
    }

    @Override
    protected void onStart() {
        super.onStart();
        bindService(new Intent(this, ConnectorService.class), connection, BIND_AUTO_CREATE);
        secure(getWindow());
        if (!setting("lock", false)) return;
        // A short trip to the photo picker or a call doesn't lock again.
        if (!unlocked || android.os.SystemClock.elapsedRealtime() - leftAt > 30_000) lock();
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        if (service != null) render();
    }

    @Override
    protected void onPause() {
        resumed = false;
        if (service != null) service.visibleChat = null;
        super.onPause();
    }

    @Override
    protected void onStop() {
        stopRecording(false);
        stopPlaying();
        if (service != null) service.listener = null;
        unbindService(connection);
        if (lockScreen == null) leftAt = android.os.SystemClock.elapsedRealtime();
        super.onStop();
    }

    private boolean fromArchive;
    private final OnBackInvokedCallback back = () -> {
        if (picked != null || groupService != null) {
            picked = null;
            groupService = null;
            render();
        } else {
            go(page.equals("chat") && fromArchive ? "archived" : "chats");
        }
    };
    private boolean catchingBack;

    /** On the chat list, Back leaves the app as usual; elsewhere it returns to the list. */
    private void watchBack() {
        boolean wanted = !page.equals("chats");
        if (wanted == catchingBack) return;
        catchingBack = wanted;
        if (wanted) {
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                    OnBackInvokedDispatcher.PRIORITY_DEFAULT, back);
        } else {
            getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback(back);
        }
    }

    private void go(String to) {
        stopRecording(false);
        stopPlaying();
        page = to;
        picked = null;
        settingsScroll = null;
        groupService = null;
        replyTo = null;
        editing = null;
        if (!to.equals("chat")) chatKey = null;
        if (service != null) service.visibleChat = null;
        render();
    }

    private void open(String key) {
        Store.Chat chat = service.store.chat(key);
        if (chat == null || service.store.hiddenForAi(key)) {
            go("chats");
            return;
        }
        fromArchive = page.equals("archived") || page.equals("chat") && fromArchive;
        chatKey = key;
        page = "chat";
        picked = null;
        replyTo = null;
        editing = null;
        built = "";
        Connector c = service.connector(chat.service);
        if (c != null) c.loadHistory(chat.id);
        render();
    }

    @Override
    public void changed() {
        render();
    }

    @Override
    public void openChat(String key) {
        open(key);
    }

    /** Builds a screen once, then only refreshes its contents, so typing is never wiped. */
    private void render() {
        if (service == null) return;
        watchBack();
        String want = page.equals("chat") ? "chat " + chatKey
                : page.equals("settings") ? "settings " + tgState() + " " + service.whatsapp.linked()
                : page;
        if (!want.equals(built)) {
            built = want;
            root.removeAllViews();
            switch (page) {
                case "chat": buildChat(); break;
                case "new": buildNew(); break;
                case "archived": buildArchived(); break;
                case "settings": buildSettings(); break;
                default: buildChats();
            }
        }
        switch (page) {
            case "chat": fillChat(); break;
            case "new": fillNew(); break;
            case "archived": fillArchived(); break;
            case "settings": fillSettings(); break;
            default: fillChats();
        }
    }

    // Small layout helpers.

    private LinearLayout column() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    private LinearLayout row(int padH, int padV) {
        LinearLayout l = new LinearLayout(this);
        l.setGravity(Gravity.CENTER_VERTICAL);
        l.setPadding(look.dp(padH), look.dp(padV), look.dp(padH), look.dp(padV));
        return l;
    }

    private static LinearLayout.LayoutParams wide() {
        return new LinearLayout.LayoutParams(-1, -2);
    }

    private static LinearLayout.LayoutParams grow() {
        return new LinearLayout.LayoutParams(0, -2, 1);
    }

    private LinearLayout.LayoutParams gap(LinearLayout.LayoutParams p, int left, int top) {
        p.setMargins(look.dp(left), look.dp(top), 0, 0);
        return p;
    }

    private LinearLayout.LayoutParams inset() {
        LinearLayout.LayoutParams p = wide();
        p.setMargins(look.dp(12), 0, look.dp(12), 0);
        return p;
    }

    private View archiveIcon() {
        archiveButton = new FrameLayout(this);
        ImageView box = new ImageView(this);
        box.setImageResource(R.drawable.ic_archive);
        box.setColorFilter(look.text);
        archiveButton.addView(box, new FrameLayout.LayoutParams(look.dp(24), look.dp(24), Gravity.CENTER));
        archiveCount = look.label("", 10, look.on, true);
        archiveCount.setGravity(Gravity.CENTER);
        archiveCount.setMinWidth(look.dp(16));
        archiveCount.setPadding(look.dp(4), 0, look.dp(4), 0);
        archiveCount.setBackground(look.shape(look.accent, 8));
        archiveCount.setVisibility(View.GONE);
        archiveButton.addView(archiveCount, new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.END));
        archiveButton.setLayoutParams(new LinearLayout.LayoutParams(look.dp(44), look.dp(48)));
        archiveButton.setOnClickListener(v -> go("archived"));
        archiveButton.setVisibility(View.GONE);
        return archiveButton;
    }

    private View iconButton(String glyph, String description, int sp, Runnable action) {
        TextView t = look.label(glyph, sp, look.text, false);
        t.setGravity(Gravity.CENTER);
        t.setContentDescription(description);
        t.setMinWidth(look.dp(48));
        t.setMinHeight(look.dp(48));
        t.setOnClickListener(v -> action.run());
        return t;
    }

    private ListView listView(BaseAdapter adapter) {
        ListView list = new ListView(this);
        list.setDivider(null);
        list.setAdapter(adapter);
        if (adapter instanceof Rows) list.setOnScrollListener((Rows<?>) adapter);
        return list;
    }

    private void ruled(ListView list) {
        list.setDivider(new android.graphics.drawable.ColorDrawable(look.line));
        list.setDividerHeight(look.dp(1));
    }

    private LinearLayout header(String title, int sp, boolean back) {
        LinearLayout h = row(8, 8);
        if (back) h.addView(iconButton("\u2039", "Back", 32, () -> this.back.onBackInvoked()));
        TextView t = look.heading(title, sp + 4, look.text);
        t.setPadding(look.dp(back ? 4 : 12), 0, 0, 0);
        h.addView(t, grow());
        return h;
    }

    private void onType(EditText field, Runnable after) {
        field.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
            public void onTextChanged(CharSequence s, int a, int b, int c) { }
            public void afterTextChanged(Editable s) {
                search = s.toString().trim().toLowerCase();
                after.run();
            }
        });
    }

    private static int plainText() {
        return InputType.TYPE_CLASS_TEXT;
    }

    private String when(long seconds) {
        if (seconds == 0) return "";
        Date date = new Date(seconds * 1000);
        boolean today = DateFormat.format("yyyyMMdd", date).toString()
                .contentEquals(DateFormat.format("yyyyMMdd", new Date()));
        if (today) return DateFormat.getTimeFormat(this).format(date);
        return DateFormat.format("d MMM", date).toString();
    }

    // Chat list.

    private FrameLayout archiveButton;
    private TextView archiveCount;

    private void buildChats() {
        search = "";
        LinearLayout screen = column();
        LinearLayout head = header("", 1, false);
        head.removeViewAt(0);
        head.addView(logo(), gap(new LinearLayout.LayoutParams(look.dp(40), look.dp(40)), 8, 0));
        LinearLayout brand = column();
        brand.addView(look.heading("Gable Chat", 24, look.text));
        head.addView(brand, gap(grow(), 10, 0));
        EditText find = look.field("Search chats", plainText());
        find.setVisibility(View.GONE);
        head.addView(iconButton("\u2315", "Search", 28, () -> {
            boolean show = find.getVisibility() == View.GONE;
            find.setVisibility(show ? View.VISIBLE : View.GONE);
            android.view.inputmethod.InputMethodManager keys =
                    getSystemService(android.view.inputmethod.InputMethodManager.class);
            if (show) {
                find.requestFocus();
                // Posted, because the box has only just become visible.
                find.post(() -> keys.showSoftInput(find, 0));
            } else {
                find.setText("");
                keys.hideSoftInputFromWindow(find.getWindowToken(), 0);
            }
        }));
        head.addView(archiveIcon());
        head.addView(iconButton("\u22ee", "Settings", 24, () -> go("settings")));
        screen.addView(head);
        screen.addView(find, inset());
        onType(find, this::fillChats);
        banner = column();
        screen.addView(banner);
        chatRows = new Rows<>(this::chatRow);
        View rule = new View(this);
        rule.setBackgroundColor(look.edge);
        screen.addView(rule, new LinearLayout.LayoutParams(-1, look.dp(2)));
        ListView list = listView(chatRows);
        ruled(list);
        // So the last chat can scroll clear of the + button.
        list.setPadding(0, 0, 0, look.dp(72));
        list.setClipToPadding(false);
        list.setOnItemClickListener((p, v, i, id) -> open(chatRows.getItem(i).key));
        list.setOnItemLongClickListener((p, v, i, id) -> {
            chatMenu(chatRows.getItem(i));
            return true;
        });
        swipeToDelete(list);
        screen.addView(list, new LinearLayout.LayoutParams(-1, 0, 1));
        root.addView(screen);

        TextView add = look.label("+", 30, look.on, false);
        add.setGravity(Gravity.CENTER);
        add.setContentDescription("New chat");
        add.setBackground(look.box(look.accent, 0, 30, 30, 8, 8));
        add.setOnClickListener(v -> {
            service.requestContacts();
            go("new");
        });
        FrameLayout.LayoutParams corner = new FrameLayout.LayoutParams(
                look.dp(60), look.dp(60), Gravity.BOTTOM | Gravity.END);
        corner.setMargins(0, 0, look.dp(20), look.dp(24));
        root.addView(add, corner);
    }

    private void addBanner(String message, String action, Runnable run) {
        LinearLayout b = row(14, 6);
        b.setBackground(look.shape(look.soft, 10));
        b.addView(look.label(message, 13, look.text, false), grow());
        TextView a = look.label(action, 13, look.accent, true);
        a.setGravity(Gravity.CENTER);
        a.setMinHeight(look.dp(44));
        a.setMinWidth(look.dp(48));
        b.addView(a);
        b.setOnClickListener(v -> run.run());
        LinearLayout.LayoutParams p = gap(wide(), 16, 6);
        p.rightMargin = look.dp(16);
        banner.addView(b, p);
    }

    private void fillChats() {
        banner.removeAllViews();
        if (!service.whatsapp.linked()) {
            addBanner("WhatsApp is not linked", "Link", () -> go("settings"));
        } else if (service.whatsAppDaysLeft() <= 4) {
            addBanner("Open WhatsApp in " + service.whatsAppDaysLeft() + " days to stay linked",
                    "Open", this::openWhatsApp);
        }
        if (service.telegram == null || !service.telegram.ready()) {
            addBanner("Telegram is not connected", "Settings", () -> go("settings"));
        }
        if (!setting("tip_seen", false)) {
            addBanner("Swipe a message right to reply. Press and hold it for more.", "Got it", () -> {
                set("tip_seen", true);
                render();
            });
        }
        if (setting("tip_seen", false) && !setting("quiet_seen", false)) {
            addBanner("Getting every notification twice?", "Fix", () -> {
                set("quiet_seen", true);
                quietOthers();
                render();
            });
        }
        List<Store.Chat> list = service.store.chats();
        if (search.isEmpty()) {
            long archived = list.stream().filter(c -> c.archived).count();
            // The number is how many archived chats have something new.
            long fresh = list.stream().filter(c -> c.archived && c.unread > 0).count();
            archiveButton.setVisibility(archived > 0 ? View.VISIBLE : View.GONE);
            archiveCount.setVisibility(fresh > 0 ? View.VISIBLE : View.GONE);
            archiveCount.setText(fresh > 99 ? "99+" : String.valueOf(fresh));
            archiveButton.setContentDescription(fresh > 0
                    ? "Archived chats, " + fresh + " with new messages" : "Archived chats");
            list.removeIf(c -> c.archived);
        } else {
            // Searching looks everywhere, archived chats included.
            list.removeIf(c -> !c.title.toLowerCase().contains(search));
        }
        chatRows.show(list);
    }

    private void buildArchived() {
        LinearLayout screen = column();
        screen.addView(header("Archived", 24, true));
        chatRows = new Rows<>(this::chatRow);
        ListView list = listView(chatRows);
        list.setOnItemClickListener((p, v, i, id) -> open(chatRows.getItem(i).key));
        list.setOnItemLongClickListener((p, v, i, id) -> {
            chatMenu(chatRows.getItem(i));
            return true;
        });
        swipeToDelete(list);
        screen.addView(list, new LinearLayout.LayoutParams(-1, 0, 1));
        root.addView(screen);
    }

    private void fillArchived() {
        List<Store.Chat> list = service.store.chats();
        list.removeIf(c -> !c.archived);
        chatRows.show(list);
    }

    /** The avatar with a small mark for the service: round green or square blue. */
    private View chatRow(Store.Chat c) {
        LinearLayout r = row(20, 10);
        r.addView(stamp(c, 48));
        LinearLayout middle = column();
        LinearLayout top = row(0, 0);
        TextView name = look.name(c.title, 15.5f);
        name.setSingleLine();
        name.setEllipsize(TextUtils.TruncateAt.END);
        top.addView(name);
        middle.addView(top);
        TextView last = look.label(c.lastText, 14, c.unread > 0 ? look.text : look.muted, c.unread > 0);
        last.setSingleLine();
        last.setEllipsize(TextUtils.TruncateAt.END);
        middle.addView(last);
        r.addView(middle, gap(grow(), 12, 0));
        LinearLayout end = column();
        end.setGravity(Gravity.END);
        // Its own width, or the unread badge below squeezes it.
        end.addView(look.label(when(c.lastDate), 13, look.muted, false), natural());
        // The day of the week, which says more here than which service it is.
        String under = c.lastDate == 0 ? ""
                : DateFormat.format("EEE", new Date(c.lastDate * 1000)).toString();
        if (c.pinned) under += " \u00b7 pinned";
        if (c.quiet) under += " \u00b7 muted";
        TextView day = look.label(under, 12, look.muted, false);
        day.setContentDescription(under + ", " + serviceName(c.service));
        end.addView(day, natural());
        if (c.unread > 0) {
            TextView n = look.label(String.valueOf(c.unread), 12, look.on, true);
            n.setGravity(Gravity.CENTER);
            n.setMinWidth(look.dp(22));
            n.setBackground(look.shape(look.accent, 11));
            n.setPadding(look.dp(5), 0, look.dp(5), 0);
            end.addView(n, new LinearLayout.LayoutParams(-2, look.dp(22)));
        }
        r.addView(end, gap(new LinearLayout.LayoutParams(-2, -2), 8, 0));
        return r;
    }

    /** A leftward drag across a chat asks about deleting it. */
    private void swipeToDelete(ListView list) {
        int slop = ViewConfiguration.get(this).getScaledTouchSlop();
        list.setOnTouchListener(new View.OnTouchListener() {
            private float x, y;
            private View row;
            private Store.Chat chat;
            private boolean swiping;

            @Override
            public boolean onTouch(View v, MotionEvent e) {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN: {
                        x = e.getX();
                        y = e.getY();
                        swiping = false;
                        int at = list.pointToPosition((int) x, (int) y);
                        if (at >= chatRows.getCount()) at = -1; // the Archived line
                        chat = at < 0 ? null : chatRows.getItem(at);
                        row = at < 0 ? null : list.getChildAt(at - list.getFirstVisiblePosition());
                        return false;
                    }
                    case MotionEvent.ACTION_MOVE: {
                        float dx = e.getX() - x, dy = e.getY() - y;
                        if (!swiping && row != null && dx < -slop && -dx > 2 * Math.abs(dy)) {
                            swiping = true;
                            // Stop the list from also treating this as a tap or a long press.
                            MotionEvent cancel = MotionEvent.obtain(e);
                            cancel.setAction(MotionEvent.ACTION_CANCEL);
                            list.onTouchEvent(cancel);
                            cancel.recycle();
                            list.requestDisallowInterceptTouchEvent(true);
                        }
                        if (swiping) row.setTranslationX(Math.min(0, dx));
                        return swiping;
                    }
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL: {
                        if (!swiping) return false;
                        swiping = false;
                        row.setTranslationX(0);
                        if (e.getActionMasked() == MotionEvent.ACTION_UP && e.getX() - x < -look.dp(96)) {
                            confirmDelete(chat);
                        }
                        return true;
                    }
                    default:
                        return swiping;
                }
            }
        });
    }

    /** Starts a reply to m, or with null drops the one in progress. */
    private void replyWith(Store.Message m) {
        if (editing != null) {
            editing = null;
            replyBox.setText(getSharedPreferences("drafts", MODE_PRIVATE).getString(chatKey, ""));
        }
        replyTo = m;
        if (m == null) {
            replyBar.setVisibility(View.GONE);
            return;
        }
        String words = m.voice ? "Voice message" : m.text == null || m.text.isEmpty() ? "Photo or video" : m.text;
        replyBar.setText("Replying to: " + words + "   \u2715");
        replyBar.setContentDescription("Replying to " + words + ". Tap to cancel.");
        replyBar.setVisibility(View.VISIBLE);
        replyBox.requestFocus();
        getSystemService(android.view.inputmethod.InputMethodManager.class).showSoftInput(replyBox, 0);
    }

    /**
     * A rightward drag on a bubble replies to it. It sits on the bubble and its contents,
     * because they take the touch before the list sees it.
     */
    private View.OnTouchListener replySwipe(Store.Message message, View row) {
        int slop = ViewConfiguration.get(this).getScaledTouchSlop();
        return new View.OnTouchListener() {
            private float x, y;
            private boolean swiping;

            @Override
            public boolean onTouch(View v, MotionEvent e) {
                // Screen positions, because the row moves under the finger.
                float dx = e.getRawX() - x, dy = e.getRawY() - y;
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        x = e.getRawX();
                        y = e.getRawY();
                        swiping = false;
                        longPressed = false;
                        return false;
                    case MotionEvent.ACTION_MOVE:
                        if (!swiping && dx > slop && dx > 2 * Math.abs(dy)) {
                            swiping = true;
                            // So the drag isn't also a tap or a long press.
                            v.cancelLongPress();
                            v.setPressed(false);
                            v.getParent().requestDisallowInterceptTouchEvent(true);
                        }
                        if (swiping) row.setTranslationX(Math.max(0, Math.min(dx, look.dp(96))));
                        return swiping;
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        if (!swiping) {
                            // After a long press, lifting the finger must not also open a link.
                            if (!longPressed) return false;
                            v.setPressed(false);
                            return true;
                        }
                        swiping = false;
                        row.setTranslationX(0);
                        if (e.getActionMasked() == MotionEvent.ACTION_UP && dx > look.dp(64)) {
                            replyWith(message);
                        }
                        return true;
                    default:
                        return swiping;
                }
            }
        };
    }

    private void confirmDelete(Store.Chat chat) {
        String service_ = serviceName(chat.service);
        AlertDialog.Builder dialog = new AlertDialog.Builder(this)
                .setTitle("Delete chat with " + chat.title + "?")
                .setNegativeButton("Cancel", null)
                .setNeutralButton("From Gable only", (d, w) -> service.deleteHere(chat.key));
        if (chat.service.equals("SMS")) {
            dialog.setMessage("This removes it from Gable. The texts stay in your SMS app.");
        } else if (chat.group) {
            dialog.setMessage("This removes the messages from Gable. The group stays in "
                    + service_ + " and you remain a member.");
        } else {
            dialog.setMessage("\"Also in " + service_ + "\" deletes it from your own account, "
                    + "including the official app. This can't be undone. The other person keeps "
                    + "their copy.")
                    .setPositiveButton("Also in " + service_, (d, w) -> {
                        Connector c = service.connector(chat.service);
                        if (c == null || !c.ready()) {
                            service.error(service_ + " is not connected, so nothing was deleted.");
                            return;
                        }
                        List<Store.Message> all = service.store.messages(chat.key);
                        c.deleteChat(chat, all.isEmpty() ? null : all.get(all.size() - 1));
                    });
        }
        dialog.show();
    }

    // One chat.

    private void buildChat() {
        stopRecording(false);
        Store.Chat chat = service.store.chat(chatKey);
        LinearLayout screen = column();
        LinearLayout head = header("", 1, true);
        head.removeViewAt(1);
        head.addView(stamp(chat, 44));
        LinearLayout who = column();
        TextView name = look.name(chat.title, 16.5f);
        name.setSingleLine();
        name.setEllipsize(TextUtils.TruncateAt.END);
        who.addView(name);
        LinearLayout sub = row(0, 0);
        sub.addView(look.badge(chat.service));
        String where = serviceName(chat.service);
        if (chat.service.equals("SMS")) where += " \u00b7 not encrypted";
        if (chat.expiry > 0) where += " \u00b7 messages disappear";
        if (chat.keep > 0) where += " \u00b7 Gable keeps " + span(chat.keep);
        sub.addView(look.label(where, 12, look.muted, false),
                gap(new LinearLayout.LayoutParams(-2, -2), 6, 0));
        who.addView(sub);
        if (!chat.group) {
            who.setOnClickListener(v -> {
                Store.Chat now = service.store.chat(chat.key);
                if (now != null) chatMenu(now);
            });
        }
        head.addView(who, gap(grow(), 10, 0));
        if (!chat.group) {
            if (chat.service.equals("SMS")) {
                head.addView(callButton(R.drawable.ic_call, "Call", () -> call(chat.key, false)));
            } else {
                head.addView(callButton(R.drawable.ic_video, "Video call", () -> call(chat.key, true)));
                head.addView(callButton(R.drawable.ic_call, "Voice call", () -> call(chat.key, false)));
            }
        }
        screen.addView(head);
        View rule = new View(this);
        rule.setBackgroundColor(look.line);
        screen.addView(rule, new LinearLayout.LayoutParams(-1, look.dp(1)));

        android.content.SharedPreferences hidden = getSharedPreferences("privacy_hidden", MODE_PRIVATE);
        if (chat.privacy == 2 && !hidden.getBoolean(chat.key, false)) {
            LinearLayout warn = column();
            warn.setBackground(look.box(look.card, 0xFFC99A3B, 8, 8, 8, 8));
            warn.setPadding(look.dp(12), look.dp(8), look.dp(12), 0);
            warn.addView(look.label("Advanced Chat Privacy is off in this chat.", 13, look.text, false));
            LinearLayout choices = row(0, 0);
            TextView on = look.label("Turn it on in WhatsApp", 13, look.accent, true);
            on.setMinHeight(look.dp(40));
            on.setGravity(Gravity.CENTER_VERTICAL);
            on.setOnClickListener(v -> openWhatsApp());
            TextView no = look.label("Dismiss", 13, look.accent, true);
            no.setMinHeight(look.dp(40));
            no.setGravity(Gravity.CENTER_VERTICAL);
            no.setOnClickListener(v -> {
                hidden.edit().putBoolean(chat.key, true).apply();
                warn.setVisibility(View.GONE);
            });
            choices.addView(on, grow());
            choices.addView(no);
            warn.addView(choices);
            screen.addView(warn, gap(wide(), 10, 6));
        }
        messageRows = new Rows<>(m -> bubble(m, chat));
        ListView list = messageList = listView(messageRows);
        list.setSelector(android.R.color.transparent);
        list.setStackFromBottom(true);
        list.setTranscriptMode(ListView.TRANSCRIPT_MODE_NORMAL);
        screen.addView(list, new LinearLayout.LayoutParams(-1, 0, 1));

        replyBar = look.label("", 13, look.text, false);
        replyBar.setMaxLines(2);
        replyBar.setEllipsize(TextUtils.TruncateAt.END);
        replyBar.setBackground(look.box(look.card, look.color(chat.title), 6, 6, 6, 6));
        replyBar.setPadding(look.dp(12), look.dp(8), look.dp(12), look.dp(8));
        replyBar.setVisibility(View.GONE);
        replyBar.setOnClickListener(v -> replyWith(null));
        screen.addView(replyBar, gap(wide(), 10, 0));

        LinearLayout compose = row(10, 8);
        compose.addView(look.button("+", false, () -> {
                    if (chat.service.equals("SMS") && !service.sms.pictures()) {
                        service.error("Picture messages are off. Turn them on in Settings.");
                        return;
                    }
                    new AlertDialog.Builder(this)
                .setItems(new String[]{"Photos and videos", "Camera"}, (d, which) -> {
                    if (which == 1) {
                        takePhoto();
                        return;
                    }
                    startActivityForResult(new Intent(MediaStore.ACTION_PICK_IMAGES)
                            .putExtra(MediaStore.EXTRA_PICK_IMAGES_MAX, 10), 2);
                }).show();
                }),
                new LinearLayout.LayoutParams(look.dp(48), look.dp(48)));
        compose.getChildAt(0).setContentDescription("Send a photo or video");
        EditText message = replyBox = look.field("Message", InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        message.setMaxLines(5);
        compose.addView(message, gap(grow(), 8, 0));
        boolean voices = !chat.service.equals("SMS");
        Button sendButton = look.button("Send", true, () -> {
            String s = message.getText().toString().trim();
            if (recorder != null) {
                stopRecording(true);
                return;
            }
            if (s.isEmpty()) {
                if (voices && editing == null) startRecording(chat);
                return;
            }
            Connector c = service.connector(chat.service);
            if (c == null || !c.ready()) {
                service.error("Not connected yet. Your message is still in the box.");
                return;
            }
            if (editing != null) {
                if (!s.equals(editing.text)) c.editText(service.store.chat(chat.key), editing, s);
                replyWith(null);
            } else if (replyTo == null) {
                List<String[]> named = new ArrayList<>(mentions);
                // Only people in this group; a draft may have outlived an earlier chat screen.
                named.removeIf(p -> !s.contains("@" + p[1]));
                if (chat.key.equals(service.membersOf)) {
                    named.removeIf(p -> service.members.stream().noneMatch(q -> q[0].equals(p[0])));
                } else {
                    named.clear();
                }
                if (named.isEmpty()) c.sendText(service.store.chat(chat.key), s);
                else c.sendMention(service.store.chat(chat.key), s, named);
            } else {
                c.sendReply(service.store.chat(chat.key), s, replyTo);
                replyWith(null);
            }
            message.setText("");
        });
        sendButton.setBackground(look.shape(look.color(chat.title), 8));
        sendButton.setTextColor(look.inkOn(chat.title));
        compose.addView(sendButton, gap(new LinearLayout.LayoutParams(-2, look.dp(48)), 8, 0));
        LinearLayout suggestions = column();
        screen.addView(suggestions);
        screen.addView(compose);
        android.content.SharedPreferences drafts = getSharedPreferences("drafts", MODE_PRIVATE);
        message.setText(drafts.getString(chat.key, ""));
        message.setSelection(message.length());
        if (chat.group) {
            Connector c = service.connector(chat.service);
            if (c != null && c.ready()) c.requestMembers(chat);
        }
        onType(message, () -> {
            if (editing == null) {
                String written = message.getText().toString();
                if (written.isEmpty()) drafts.edit().remove(chat.key).apply();
                else drafts.edit().putString(chat.key, written).apply();
            }
            if (chat.group) suggest(chat, message, suggestions);
        });
        micButton = voices ? sendButton : null;
        showMic(message);
        onType(message, () -> showMic(message));
        root.addView(screen);
    }

    private void fillChat() {
        Store.Chat chat = service.store.chat(chatKey);
        if (chat == null) return;
        messageRows.show(service.store.messages(chatKey));
        if (!resumed || lockScreen != null) return;
        service.visibleChat = chatKey;
        service.dismiss(chatKey);
        service.seen(chatKey, messageRows.items);
    }

    /** Scrolls back to the message this one replies to, and marks it for a moment. */
    private void jumpToQuoted(Store.Message reply) {
        List<Store.Message> all = messageRows.items;
        int at = -1;
        for (int i = all.size() - 1; i >= 0 && at < 0; i--) {
            if (all.get(i).mid.equals(reply.replyId)) at = i;
        }
        // Messages saved before Gable noted which one was quoted are matched by their words.
        for (int i = all.indexOf(reply) - 1; i >= 0 && at < 0; i--) {
            String words = all.get(i).text;
            if (words != null && !words.isEmpty() && (words.equals(reply.reply)
                    || reply.reply.equals("[photo] " + words) || reply.reply.equals("[video] " + words))) {
                at = i;
            }
        }
        if (at < 0) {
            service.error("That message isn't in Gable");
            return;
        }
        int row = at;
        ListView list = messageList;
        list.setSelectionFromTop(row, look.dp(80));
        list.postDelayed(() -> {
            View found = list.getChildAt(row - list.getFirstVisiblePosition());
            if (found == null) return;
            found.setBackgroundColor(look.line);
            found.postDelayed(() -> found.setBackground(null), 1200);
        }, 80);
    }

    /** Only what Gable actually holds can be sent on. */
    private static boolean canForward(Store.Message m) {
        if (m.photo != null) return !m.photo.isEmpty();
        return m.text != null && !m.text.isEmpty() && !m.text.startsWith("[not supported")
                && !m.text.startsWith("[Meta AI");
    }

    private void forward(Store.Message m) {
        pickChat("Forward to", m.photo != null, to ->
                new AlertDialog.Builder(this).setTitle("Forward to " + to.title + "?")
                        .setNegativeButton("Cancel", null)
                        .setPositiveButton("Forward", (d, w) -> sendOn(m, to))
                        .show());
    }

    private static boolean isShare(Intent intent) {
        String action = intent.getAction();
        return (Intent.ACTION_SEND.equals(action) || Intent.ACTION_SEND_MULTIPLE.equals(action))
                && (intent.getFlags() & Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) == 0;
    }

    /** Something another app handed over: a link, some words, or up to ten photos or videos. */
    private void takeShare() {
        Intent intent = getIntent();
        // While locked, it waits for the unlock.
        if (service == null || !isShare(intent) || setting("lock", false) && !unlocked) return;
        CharSequence words = intent.getCharSequenceExtra(Intent.EXTRA_TEXT);
        List<Uri> files = new ArrayList<>();
        if (Intent.ACTION_SEND.equals(intent.getAction())) {
            Uri one = intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri.class);
            if (one != null) files.add(one);
        } else {
            ArrayList<Uri> many = intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri.class);
            if (many != null) files.addAll(many);
        }
        intent.setAction(null);
        // Only what another app offers properly; never a path into Gable's own files.
        files.removeIf(u -> !"content".equals(u.getScheme()));
        if (files.size() > 10) files = files.subList(0, 10);
        String text = words == null ? "" : words.toString().trim();
        if (files.isEmpty() && text.isEmpty()) return;
        List<Uri> shared = files;
        pickChat("Send to", !shared.isEmpty(), to -> {
            if (shared.isEmpty()) {
                // Into the box, so you can add to it before sending.
                open(to.key);
                replyBox.setText(text);
                replyBox.setSelection(replyBox.length());
                return;
            }
            new AlertDialog.Builder(this)
                    .setTitle("Send " + (shared.size() == 1 ? "this" : shared.size() + " items")
                            + " to " + to.title + "?")
                    .setNegativeButton("Cancel", null)
                    .setPositiveButton("Send", (d, w) -> {
                        for (Uri uri : shared) {
                            String type = getContentResolver().getType(uri);
                            send(to.key, uri, type != null && type.startsWith("video/"),
                                    uri == shared.get(0) ? text : "");
                        }
                        open(to.key);
                    })
                    .show();
        });
    }

    private void pickChat(String heading, boolean media, java.util.function.Consumer<Store.Chat> chosen) {
        List<Store.Chat> chats = service.store.chats();
        // Text messages by SMS carry words only.
        chats.removeIf(c -> media && c.service.equals("SMS") && !service.sms.pictures());
        List<Store.Chat> shown = new java.util.ArrayList<>(chats);
        LinearLayout box = column();
        EditText find = look.field("Search chats", plainText());
        box.addView(find, inset());
        android.widget.ArrayAdapter<String> names = new android.widget.ArrayAdapter<>(
                this, android.R.layout.simple_list_item_1);
        ListView list = new ListView(this);
        list.setAdapter(names);
        box.addView(list, new LinearLayout.LayoutParams(-1, look.dp(360)));
        Runnable fill = () -> {
            String wanted = find.getText().toString().trim().toLowerCase(java.util.Locale.ROOT);
            shown.clear();
            names.clear();
            for (Store.Chat c : chats) {
                if (!c.title.toLowerCase(java.util.Locale.ROOT).contains(wanted)) continue;
                shown.add(c);
                names.add(c.title + "  \u00b7  " + serviceName(c.service));
            }
        };
        fill.run();
        onType(find, fill);
        AlertDialog picker = new AlertDialog.Builder(this).setTitle(heading)
                .setView(box).setNegativeButton("Cancel", null).create();
        list.setOnItemClickListener((p, v, i, id) -> {
            picker.dismiss();
            chosen.accept(shown.get(i));
        });
        secure(picker.getWindow());
        picker.show();
    }

    private void sendOn(Store.Message m, Store.Chat to) {
        Connector c = service.connector(to.service);
        if (c == null || !c.ready()) {
            service.error("Not connected yet, so nothing was sent.");
            return;
        }
        if (m.voice) {
            c.sendVoice(to, m.photo, seconds(m.photo));
        } else if (m.photo != null) {
            Uri from = m.photo.startsWith("content:") ? Uri.parse(m.photo)
                    : Uri.fromFile(new File(m.photo));
            send(to.key, from, m.video, m.text == null ? "" : m.text);
        }
        if (m.photo == null && m.text != null && !m.text.isEmpty()) c.sendText(to, m.text);
        service.error("Forwarded to " + to.title);
    }

    private View bubble(Store.Message m, Store.Chat chat) {
        boolean group = chat.group;
        LinearLayout line = row(14, 4);
        line.setGravity(m.out ? Gravity.END : Gravity.START);
        LinearLayout b = column();
        b.setPadding(look.dp(14), look.dp(9), look.dp(14), look.dp(7));
        // Your bubbles take the chat's color.
        b.setBackground(m.out ? look.box(look.color(chat.title), 0, 14, 3, 14, 14)
                : look.box(look.card, look.edge, 3, 14, 14, 14));
        int ink = m.out ? look.inkOn(chat.title) : look.text;
        int width = look.dp(260);
        if (group && !m.out && m.sender != null && !m.sender.isEmpty()) {
            b.addView(look.label(m.sender, 12, look.accent, true), natural());
        }
        if (!m.reply.isEmpty()) {
            LinearLayout quote = row(0, 0);
            View bar = new View(this);
            bar.setBackgroundColor(ink);
            quote.addView(bar, new LinearLayout.LayoutParams(look.dp(3), -1));
            TextView q = look.label(m.reply, 13, ink, false);
            q.setMaxLines(2);
            q.setEllipsize(TextUtils.TruncateAt.END);
            q.setMaxWidth(width - look.dp(12));
            q.setPadding(look.dp(8), look.dp(1), 0, look.dp(1));
            quote.addView(q, natural());
            LinearLayout.LayoutParams p = natural();
            p.bottomMargin = look.dp(5);
            quote.setOnClickListener(v -> jumpToQuoted(m));
            quote.setContentDescription("Reply to: " + m.reply + ". Tap to see it.");
            b.addView(quote, p);
        }
        if (m.voice) {
            b.addView(voiceView(m, ink), natural());
        } else if (m.photo != null && m.video) {
            b.addView(videoView(m, ink), natural());
        } else if (m.photo != null) {
            Bitmap picture = m.photo.isEmpty() ? null : picture(m.photo);
            if (picture == null) {
                b.addView(look.label("Photo (not downloaded)", 13, ink, false), natural());
            } else {
                ImageView image = new ImageView(this);
                image.setImageBitmap(picture);
                image.setAdjustViewBounds(true);
                image.setContentDescription("Photo");
                image.setOnClickListener(v -> view(m.photo));
                b.addView(image, new LinearLayout.LayoutParams(look.dp(220), -2));
            }
        }
        org.json.JSONObject poll = Store.pollOf(m.extra), link = Store.part(m.extra, "link");
        if (poll != null) b.addView(pollView(m, chat, poll, ink), natural());
        if (link != null && setting("previews", true)) b.addView(linkView(link, ink), natural());
        if (poll == null && m.text != null && !m.text.isEmpty()) {
            TextView t = look.label(m.text, 15, ink, false);
            // Web addresses open in the browser when tapped.
            android.text.util.Linkify.addLinks(t, android.text.util.Linkify.WEB_URLS);
            t.setLinkTextColor(ink);
            t.setMaxWidth(width);
            b.addView(t, natural());
        }
        if (!m.reactions.isEmpty()) {
            TextView r = look.label(m.reactions, 14, look.text, false);
            r.setBackground(look.box(look.bg, look.edge, 12, 12, 12, 12));
            r.setPadding(look.dp(8), look.dp(2), look.dp(8), look.dp(2));
            LinearLayout.LayoutParams p = natural();
            p.topMargin = look.dp(4);
            b.addView(r, p);
        }
        TextView time = look.label(when(m.date), 12, ink, false);
        b.addView(time, gravityEnd());
        // A long press anywhere on the bubble offers reactions.
        View.OnLongClickListener actions = v -> {
            longPressed = true;
            messageActions(m, false);
            return true;
        };
        b.setOnLongClickListener(actions);
        View.OnTouchListener swipe = replySwipe(m, line);
        b.setOnTouchListener(swipe);
        for (int i = 0; i < b.getChildCount(); i++) {
            b.getChildAt(i).setOnLongClickListener(actions);
            b.getChildAt(i).setOnTouchListener(swipe);
        }
        line.addView(b, new LinearLayout.LayoutParams(-2, -2));
        return line;
    }

    /** Telegram only accepts its own set of reactions; the first eight are the quick ones. */
    private static final String TG_EMOJI = "👍 👎 ❤ 🔥 🤣 😱 😢 🙏 🥰 👏 😁 🤔 🤯 🤬 🎉 🤩 🤮 💩 👌 🕊 🤡 "
            + "🥱 🥴 😍 🐳 ❤‍🔥 🌚 🌭 💯 ⚡ 🍌 🏆 💔 🤨 😐 🍓 🍾 💋 🖕 😈 😴 😭 🤓 👻 👨‍💻 👀 🎃 🙈 😇 😨 "
            + "🤝 ✍ 🤗 🫡 🎅 🎄 ☃ 💅 🤪 🗿 🆒 💘 🙉 🦄 😘 💊 🙊 😎 👾 🤷‍♂ 🤷 🤷‍♀ 😡";
    /** WhatsApp accepts any emoji; the first eight are the quick ones. */
    private static final String WA_EMOJI = "👍 ❤️ 😂 😮 😢 🙏 🔥 🎉 😀 😁 🤣 😊 😇 🙂 😉 😍 🥰 😘 😋 😜 🤪 "
            + "🤗 🤭 🤫 🤔 🤐 🤨 😐 😏 😒 🙄 😬 😴 🤒 🤢 🤮 🥵 🥶 🥴 🤯 🥳 😎 🤓 😕 😟 😳 🥺 😨 😰 😭 😱 "
            + "😤 😡 🤬 😈 💀 💩 🤡 👻 👽 🤖 🙈 🙉 🙊 👎 👌 🤌 ✌️ 🤞 🤟 🤘 🤙 👈 👉 👆 👇 ☝️ ✋ 👋 👏 🙌 "
            + "🤝 💪 🫶 🫡 🤷 🤦 👀 🧠 💋 💔 💕 💖 💯 💥 💫 💦 💤 ✨ ⭐ 🌈 ☀️ 🌙 ❄️ 🌸 🌹 🐶 🐱 🦄 🍀 🍕 🍔 "
            + "🍟 🌮 🍣 🍰 🎂 🍓 🍌 🍷 🍺 🥂 ☕ 🎈 🎁 🏆 ⚽ 🏀 🎵 📸 ✈️ 🚗 🏠 💰 ✅ ❌ ❓ ❗";

    /** The quick choices, or with all set every emoji in a scrolling grid. */
    private void messageActions(Store.Message m, boolean all) {
        Store.Chat chat = service.store.chat(chatKey);
        if (chat == null) return;
        boolean telegram = chat.service.equals("TG");
        boolean sms = chat.service.equals("SMS");
        String[] choices = (telegram ? TG_EMOJI : WA_EMOJI).split(" ");
        if (!all) {
            choices = java.util.Arrays.copyOf(choices, 8);
            choices[7] = "+";
        }
        int across = all ? 6 : 4;
        LinearLayout sheet = column();
        sheet.setPadding(look.dp(16), look.dp(14), look.dp(16), look.dp(8));
        sheet.setBackground(look.box(look.card, look.edge, 18, 18, 18, 18));
        LinearLayout grid = column();
        android.widget.ScrollView scroll = new android.widget.ScrollView(this);
        scroll.addView(grid);
        sheet.addView(scroll, new LinearLayout.LayoutParams(-1, all ? look.dp(380) : -2));
        android.app.Dialog dialog = new android.app.Dialog(this);
        dialog.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE);
        java.util.function.Consumer<String> pick = emoji -> {
            dialog.dismiss();
            Connector c = service.connector(chat.service);
            if (c == null || !c.ready()) {
                service.error("Not connected yet, so nothing was sent.");
                return;
            }
            c.react(chat, m, emoji);
        };
        // WhatsApp takes anything, so the keyboard's emoji work too.
        if (all && !telegram) {
            EditText any = look.field("Or type any emoji", plainText());
            any.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEND);
            any.setOnEditorActionListener((v, action, event) -> {
                String typed = any.getText().toString().trim();
                // One emoji only: no words.
                if (!typed.isEmpty() && typed.length() <= 16
                        && typed.codePoints().noneMatch(Character::isLetter)) {
                    pick.accept(typed);
                }
                return true;
            });
            grid.addView(any, wide());
        }
        LinearLayout line = null;
        for (int i = 0; !sms && i < choices.length; i++) {
            if (i % across == 0) {
                line = row(0, 2);
                grid.addView(line, wide());
            }
            String emoji = choices[i];
            boolean mine = emoji.equals(m.myReaction);
            TextView choice = look.label(emoji, all ? 24 : 28, look.text, false);
            choice.setGravity(Gravity.CENTER);
            choice.setMinHeight(look.dp(all ? 48 : 56));
            if (mine || emoji.equals("+")) choice.setBackground(look.box(0, mine ? look.accent : look.edge, 28, 28, 28, 28));
            choice.setContentDescription(mine ? "Remove " + emoji : "React " + emoji);
            choice.setOnClickListener(v -> pick.accept(mine ? "" : emoji));
            if (emoji.equals("+")) {
                choice.setTextColor(look.accent);
                choice.setContentDescription("More emoji");
                choice.setOnClickListener(v -> {
                    dialog.dismiss();
                    messageActions(m, true);
                });
            }
            // A fixed circle inside an equal share of the row.
            android.widget.FrameLayout cell = new android.widget.FrameLayout(this);
            cell.addView(choice, new android.widget.FrameLayout.LayoutParams(
                    look.dp(all ? 46 : 52), look.dp(all ? 46 : 52), Gravity.CENTER));
            line.addView(cell, new LinearLayout.LayoutParams(0, -2, 1));
        }
        // Keeps the last row's emoji the same width as the rest.
        for (int i = choices.length; i % across != 0; i++) {
            line.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1));
        }
        if (!all) {
            sheetRow(sheet, "\u21a9  Reply", look.text, () -> {
                dialog.dismiss();
                replyWith(m);
            });
            if (canEdit(chat, m)) sheetRow(sheet, "\u270e  Edit", look.text, () -> {
                dialog.dismiss();
                startEdit(m);
            });
            if (canForward(m)) sheetRow(sheet, "\u21aa  Forward", look.text, () -> {
                dialog.dismiss();
                forward(m);
            });
            sheetRow(sheet, "\u29c9  Copy text", look.text, () -> {
                dialog.dismiss();
                getSystemService(android.content.ClipboardManager.class).setPrimaryClip(
                        android.content.ClipData.newPlainText("message", m.text));
            });
            // Set apart and in red, so it isn't hit by accident.
            View gapAbove = new View(this);
            gapAbove.setBackgroundColor(look.bg);
            sheet.addView(gapAbove, new LinearLayout.LayoutParams(-1, look.dp(8)));
            sheetRow(sheet, "\u2715  Delete message", look.dark ? 0xFFFF9A8F : 0xFFA3261B, () -> {
                dialog.dismiss();
                confirmDeleteMessage(chat, m);
            });
        }
        dialog.setContentView(sheet);
        android.view.Window window = dialog.getWindow();
        window.setBackgroundDrawable(new android.graphics.drawable.InsetDrawable(
                new android.graphics.drawable.ColorDrawable(0), 0));
        window.setLayout(getResources().getDisplayMetrics().widthPixels - look.dp(20), -2);
        window.setGravity(Gravity.BOTTOM);
        window.getAttributes().y = look.dp(10);
        secure(window);
        dialog.show();
    }

    private void sheetRow(LinearLayout sheet, String words, int color, Runnable action) {
        View rule = new View(this);
        rule.setBackgroundColor(look.line);
        sheet.addView(rule, new LinearLayout.LayoutParams(-1, look.dp(1)));
        TextView t = look.heading(words, 16, color);
        t.setGravity(Gravity.CENTER_VERTICAL);
        t.setMinHeight(look.dp(52));
        t.setOnClickListener(v -> action.run());
        sheet.addView(t, wide());
    }


    private void confirmDeleteMessage(Store.Chat chat, Store.Message m) {
        boolean telegram = chat.service.equals("TG");
        AlertDialog.Builder builder = new AlertDialog.Builder(this)
                .setTitle("Delete message?")
                .setMessage(telegram
                        ? "Delete for me removes it from your Telegram on all your devices."
                        : "Delete here removes it from Gable only. It stays in "
                                + (chat.service.equals("SMS") ? "your SMS app." : "WhatsApp."))
                .setNegativeButton("Cancel", null)
                .setNeutralButton(telegram ? "Delete for me" : "Delete here", (d, w) -> {
                    if (telegram) {
                        if (service.telegram == null || !service.telegram.ready()) {
                            service.error("Not connected yet, so nothing was deleted.");
                            return;
                        }
                        service.telegram.delete(chat, m, false);
                    }
                    service.store.delete(chat.key, m.mid);
                    service.changed();
                });
        if (m.out && !chat.service.equals("SMS")) {
            builder.setPositiveButton("For everyone", (d, w) -> {
                Connector c = service.connector(chat.service);
                if (c == null || !c.ready()) {
                    service.error("Not connected yet, so nothing was deleted.");
                    return;
                }
                c.deleteForEveryone(chat, m);
            });
        }
        builder.show();
    }

    private static LinearLayout.LayoutParams natural() {
        return new LinearLayout.LayoutParams(-2, -2);
    }

    private static LinearLayout.LayoutParams gravityEnd() {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-2, -2);
        p.gravity = Gravity.END;
        return p;
    }

    private Bitmap picture(String from) {
        Bitmap cached = pictures.get(from);
        if (cached != null) return cached;
        try {
            ImageDecoder.Source source = from.startsWith("content:")
                    ? ImageDecoder.createSource(getContentResolver(), Uri.parse(from))
                    : ImageDecoder.createSource(new File(from));
            Bitmap b = shrink(source, look.dp(220));
            pictures.put(from, b);
            return b;
        } catch (IOException e) {
            return null;
        }
    }

    /** Decodes upright and no larger than max on its longer side. */
    private static Bitmap shrink(ImageDecoder.Source source, int max) throws IOException {
        return ImageDecoder.decodeBitmap(source, (decoder, info, src) -> {
            decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
            int w = info.getSize().getWidth(), h = info.getSize().getHeight();
            float scale = Math.min(1f, (float) max / Math.max(w, h));
            decoder.setTargetSize(Math.max(1, Math.round(w * scale)), Math.max(1, Math.round(h * scale)));
        });
    }

    /** A photo, full screen. Pinch to zoom, drag to move, tap to close. */
    private View linkView(org.json.JSONObject link, int ink) {
        LinearLayout box = row(0, 0);
        View bar = new View(this);
        bar.setBackgroundColor(ink);
        box.addView(bar, new LinearLayout.LayoutParams(look.dp(3), -1));
        byte[] thumb = android.util.Base64.decode(link.optString("thumb"), android.util.Base64.DEFAULT);
        Bitmap small = thumb.length == 0 ? null
                : android.graphics.BitmapFactory.decodeByteArray(thumb, 0, thumb.length);
        if (small != null) {
            ImageView image = new ImageView(this);
            image.setImageBitmap(small);
            image.setScaleType(ImageView.ScaleType.CENTER_CROP);
            box.addView(image, gap(new LinearLayout.LayoutParams(look.dp(48), look.dp(48)), 8, 0));
        }
        LinearLayout words = column();
        words.setPadding(look.dp(8), 0, 0, 0);
        TextView title = look.label(link.optString("title"), 13, ink, true);
        title.setMaxLines(2);
        title.setMaxWidth(look.dp(190));
        words.addView(title, natural());
        String about = link.optString("about");
        if (!about.isEmpty()) {
            TextView t = look.label(about, 12, ink, false);
            t.setMaxLines(2);
            t.setEllipsize(TextUtils.TruncateAt.END);
            t.setMaxWidth(look.dp(190));
            words.addView(t, natural());
        }
        box.addView(words, natural());
        box.setPadding(0, 0, 0, look.dp(6));
        return box;
    }

    /** The question, each choice with its count, and yours marked. Tap a choice to vote. */
    private View pollView(Store.Message m, Store.Chat chat, org.json.JSONObject poll, int ink) {
        org.json.JSONArray options = poll.optJSONArray("options");
        org.json.JSONArray hashes = poll.optJSONArray("hashes");
        int n = options == null ? 0 : options.length();
        int[] counts = new int[n];
        List<Integer> mine = new ArrayList<>();
        if (hashes != null) {
            // WhatsApp: Gable counts the votes it has seen arrive.
            java.util.Map<String, String> votes = service.store.votes(chatKey, m.mid);
            for (int i = 0; i < n; i++) {
                for (java.util.Map.Entry<String, String> v : votes.entrySet()) {
                    if (!v.getValue().contains(hashes.optString(i))) continue;
                    counts[i]++;
                    if (v.getKey().equals("me")) mine.add(i);
                }
            }
        } else {
            for (int i = 0; i < n; i++) counts[i] = poll.optJSONArray("counts").optInt(i);
            org.json.JSONArray chosen = poll.optJSONArray("mine");
            for (int i = 0; i < chosen.length(); i++) mine.add(chosen.optInt(i));
        }
        LinearLayout box = column();
        String question = m.text.startsWith("Poll: ") ? m.text.substring(6) : m.text;
        TextView q = look.label(question, 15, ink, true);
        q.setMaxWidth(look.dp(240));
        box.addView(q, natural());
        for (int i = 0; i < n; i++) {
            boolean on = mine.contains(i);
            TextView t = look.label((on ? "\u25cf  " : "\u25cb  ") + options.optString(i)
                    + (counts[i] > 0 ? "   " + counts[i] : ""), 14, ink, on);
            t.setMinHeight(look.dp(40));
            t.setGravity(Gravity.CENTER_VERTICAL);
            t.setMaxWidth(look.dp(240));
            int choice = i;
            t.setOnClickListener(v -> {
                Connector c = service.connector(chat.service);
                if (c == null || !c.ready()) {
                    service.error("Not connected yet, so nothing was sent.");
                    return;
                }
                List<Integer> next = new ArrayList<>(mine);
                if (!next.remove(Integer.valueOf(choice))) {
                    if (!poll.optBoolean("many")) next.clear();
                    next.add(choice);
                }
                c.vote(chat, m, next);
            });
            box.addView(t, natural());
        }
        return box;
    }

    /** While "@" and the start of a name are being typed in a group, offers who matches. */
    private void suggest(Store.Chat chat, EditText box, LinearLayout list) {
        list.removeAllViews();
        String before = box.getText().toString().substring(0, Math.max(0, box.getSelectionEnd()));
        int at = before.lastIndexOf('@');
        if (at < 0 || at > 0 && !Character.isWhitespace(before.charAt(at - 1))
                || !chat.key.equals(service.membersOf)) return;
        String typed = before.substring(at + 1).toLowerCase(java.util.Locale.ROOT);
        int shown = 0;
        for (String[] person : service.members) {
            if (shown == 5) break;
            if (!person[1].toLowerCase(java.util.Locale.ROOT).startsWith(typed)
                    || person[1].equalsIgnoreCase(typed)) continue;
            TextView t = look.label("@" + person[1], 15, look.text, false);
            t.setMinHeight(look.dp(44));
            t.setGravity(Gravity.CENTER_VERTICAL);
            t.setPadding(look.dp(20), 0, look.dp(20), 0);
            t.setBackgroundColor(look.card);
            t.setOnClickListener(v -> {
                mentions.add(person);
                box.getText().replace(at, box.getSelectionEnd(), "@" + person[1] + " ");
            });
            list.addView(t, wide());
            shown++;
        }
    }

    private void showMic(EditText box) {
        if (micButton == null || recorder != null) return;
        boolean empty = box.getText().toString().trim().isEmpty() && editing == null;
        micButton.setText(empty ? "\uD83C\uDFA4" : "Send");
        micButton.setContentDescription(empty ? "Record a voice message" : "Send");
    }

    private void startRecording(Store.Chat chat) {
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)
                != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{android.Manifest.permission.RECORD_AUDIO}, 5);
            return;
        }
        stopPlaying();
        replyWith(null);
        File dir = new File(getFilesDir(), "sent");
        dir.mkdirs();
        android.media.MediaRecorder r = new android.media.MediaRecorder(this);
        try {
            recording = File.createTempFile("voice", ".ogg", dir);
            r.setAudioSource(android.media.MediaRecorder.AudioSource.MIC);
            r.setOutputFormat(android.media.MediaRecorder.OutputFormat.OGG);
            r.setAudioEncoder(android.media.MediaRecorder.AudioEncoder.OPUS);
            r.setAudioSamplingRate(48000);
            r.setAudioChannels(1);
            r.setAudioEncodingBitRate(32000);
            r.setOutputFile(recording);
            r.prepare();
            r.start();
        } catch (IOException | RuntimeException e) {
            r.release();
            service.error("Could not start recording");
            return;
        }
        recorder = r;
        recordingChat = chat.key;
        recordingSince = android.os.SystemClock.elapsedRealtime();
        getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        micButton.setText("Send");
        micButton.setContentDescription("Send the voice message");
        replyBar.setOnClickListener(v -> stopRecording(false));
        replyBar.setVisibility(View.VISIBLE);
        tick(r);
    }

    private void tick(android.media.MediaRecorder r) {
        if (recorder != r) return;
        long s = (android.os.SystemClock.elapsedRealtime() - recordingSince) / 1000;
        replyBar.setText("\u25cf Recording " + clock((int) s) + "     Cancel \u2715");
        replyBar.postDelayed(() -> tick(r), 500);
    }

    /** Ends a recording, sending it or throwing it away. */
    private void stopRecording(boolean send) {
        if (recorder == null) return;
        android.media.MediaRecorder r = recorder;
        recorder = null;
        boolean good = true;
        try {
            r.stop();
        } catch (RuntimeException e) {
            good = false; // Stopped before anything was captured.
        }
        r.release();
        getWindow().clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        replyBar.setVisibility(View.GONE);
        replyBar.setOnClickListener(v -> replyWith(null));
        showMic(replyBox);
        int length = (int) ((android.os.SystemClock.elapsedRealtime() - recordingSince + 500) / 1000);
        if (!send || !good || length < 1) {
            recording.delete();
            return;
        }
        Store.Chat chat = service.store.chat(recordingChat);
        Connector c = chat == null ? null : service.connector(chat.service);
        if (c == null || !c.ready()) {
            service.error("Not connected, so the voice message was not sent.");
            recording.delete();
            return;
        }
        c.sendVoice(chat, recording.getPath(), length);
    }

    private static String clock(int seconds) {
        return seconds / 60 + ":" + (seconds % 60 < 10 ? "0" : "") + seconds % 60;
    }

    private static int seconds(String file) {
        try (android.media.MediaMetadataRetriever r = new android.media.MediaMetadataRetriever()) {
            r.setDataSource(file);
            return Integer.parseInt(r.extractMetadata(
                    android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)) / 1000;
        } catch (IOException | RuntimeException e) {
            return 0;
        }
    }

    private View voiceView(Store.Message m, int ink) {
        boolean here = m.photo != null && !m.photo.isEmpty();
        String length = here ? clock(seconds(m.photo)) : "";
        TextView t = look.label("", 14, ink, false);
        t.setText(!here ? "\u25b6  Voice message (open the other app)"
                : (m.mid.equals(playingId) ? "\u25a0  Playing  " : "\u25b6  Voice message  ") + length);
        t.setMinHeight(look.dp(44));
        t.setMinWidth(look.dp(180));
        t.setGravity(Gravity.CENTER_VERTICAL);
        if (here) t.setOnClickListener(v -> play(m));
        return t;
    }

    private void play(Store.Message m) {
        boolean again = m.mid.equals(playingId);
        stopPlaying();
        if (!again && recorder == null) {
            android.media.MediaPlayer p = new android.media.MediaPlayer();
            try {
                p.setDataSource(m.photo);
                p.setOnCompletionListener(done -> {
                    stopPlaying();
                    messageRows.notifyDataSetChanged();
                });
                p.prepare();
                p.start();
                voicePlayer = p;
                playingId = m.mid;
            } catch (IOException | RuntimeException e) {
                p.release();
                service.error("Could not play that voice message");
            }
        }
        messageRows.notifyDataSetChanged();
    }

    private void stopPlaying() {
        if (voicePlayer != null) voicePlayer.release();
        voicePlayer = null;
        playingId = null;
    }

    private void view(String photo) {
        android.app.Dialog dialog = new android.app.Dialog(this,
                android.R.style.Theme_Black_NoTitleBar_Fullscreen);
        ImageView full = new ImageView(this);
        try {
            full.setImageBitmap(shrink(photo.startsWith("content:")
                    ? ImageDecoder.createSource(getContentResolver(), Uri.parse(photo))
                    : ImageDecoder.createSource(new File(photo)), 2400));
        } catch (IOException | RuntimeException e) {
            service.error("Could not show that photo");
            return;
        }
        full.setContentDescription("Photo. Tap to close.");
        zoomable(full, dialog::dismiss);
        dialog.setContentView(full);
        secure(dialog.getWindow());
        dialog.show();
    }

    private void zoomable(ImageView image, Runnable tapped) {
        android.view.ScaleGestureDetector pinch = new android.view.ScaleGestureDetector(this,
                new android.view.ScaleGestureDetector.SimpleOnScaleGestureListener() {
                    @Override
                    public boolean onScale(android.view.ScaleGestureDetector d) {
                        float scale = Math.max(1, Math.min(5, image.getScaleX() * d.getScaleFactor()));
                        image.setScaleX(scale);
                        image.setScaleY(scale);
                        if (scale == 1) {
                            image.setTranslationX(0);
                            image.setTranslationY(0);
                        }
                        return true;
                    }
                });
        android.view.GestureDetector touch = new android.view.GestureDetector(this,
                new android.view.GestureDetector.SimpleOnGestureListener() {
                    @Override
                    public boolean onSingleTapUp(MotionEvent e) {
                        tapped.run();
                        return true;
                    }

                    @Override
                    public boolean onScroll(MotionEvent from, MotionEvent to, float dx, float dy) {
                        float scale = image.getScaleX();
                        if (scale == 1) return false;
                        float maxX = image.getWidth() * (scale - 1) / 2;
                        float maxY = image.getHeight() * (scale - 1) / 2;
                        image.setTranslationX(Math.max(-maxX, Math.min(maxX, image.getTranslationX() - dx)));
                        image.setTranslationY(Math.max(-maxY, Math.min(maxY, image.getTranslationY() - dy)));
                        return true;
                    }
                });
        // Screen positions, because the picture itself moves under the fingers.
        image.setOnTouchListener((v, e) -> {
            MotionEvent screen = MotionEvent.obtain(e);
            screen.setLocation(e.getRawX(), e.getRawY());
            pinch.onTouchEvent(e);
            if (!pinch.isInProgress()) touch.onTouchEvent(screen);
            screen.recycle();
            return true;
        });
    }

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        if (request == 6) {
            Uri shot = cameraShot;
            cameraShot = null;
            if (shot == null) return;
            if (result != RESULT_OK || chatKey == null || service == null) {
                getContentResolver().delete(shot, null, null);
                return;
            }
            List<Uri> one = new ArrayList<>();
            one.add(shot);
            preview(chatKey, one);
            return;
        }
        if (request != 2 || result != RESULT_OK || data == null || chatKey == null || service == null) return;
        String key = chatKey;
        List<Uri> picked = new ArrayList<>();
        if (data.getClipData() != null) {
            for (int i = 0; i < data.getClipData().getItemCount(); i++) {
                picked.add(data.getClipData().getItemAt(i).getUri());
            }
        } else if (data.getData() != null) {
            picked.add(data.getData());
        }
        preview(key, picked);
    }

    /** Hands off to the phone's camera app, so Gable needs no camera permission. */
    private void takePhoto() {
        android.content.ContentValues v = new android.content.ContentValues();
        v.put(MediaStore.Images.Media.DISPLAY_NAME, "gable-" + System.currentTimeMillis() + ".jpg");
        v.put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg");
        v.put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/Gable");
        cameraShot = getContentResolver().insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v);
        try {
            startActivityForResult(new Intent(MediaStore.ACTION_IMAGE_CAPTURE)
                    .putExtra(MediaStore.EXTRA_OUTPUT, cameraShot)
                    .addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION), 6);
        } catch (android.content.ActivityNotFoundException e) {
            service.error("No camera app found");
        }
    }

    /** Shows what is about to be sent, with room for a caption. */
    private void preview(String key, List<Uri> picked) {
        List<Uri> good = new ArrayList<>();
        List<Boolean> videos = new ArrayList<>();
        LinearLayout previews = row(16, 12);
        int size = look.dp(picked.size() > 1 ? 150 : 360);
        for (Uri uri : picked) {
            String type = getContentResolver().getType(uri);
            boolean video = type != null && type.startsWith("video/");
            ImageView preview = new ImageView(this);
            preview.setAdjustViewBounds(true);
            preview.setMaxHeight(size);
            preview.setMaxWidth(size);
            try {
                if (video) {
                    try (android.os.ParcelFileDescriptor f =
                            getContentResolver().openFileDescriptor(uri, "r")) {
                        if (f.getStatSize() > 64L << 20) {
                            service.error("A video over 64 MB was left out.");
                            continue;
                        }
                    }
                    preview.setImageBitmap(Video.frame(this, uri.toString(), size));
                } else {
                    preview.setImageBitmap(shrink(
                            ImageDecoder.createSource(getContentResolver(), uri), size));
                }
            } catch (IOException | RuntimeException e) {
                service.error("Could not read one of those files");
                continue;
            }
            previews.addView(preview, gap(new LinearLayout.LayoutParams(-2, -2), 0, 0));
            preview.setPadding(0, 0, look.dp(8), 0);
            good.add(uri);
            videos.add(video);
        }
        Store.Chat chat = service.store.chat(key);
        if (chat == null || good.isEmpty()) return;
        android.widget.HorizontalScrollView strip = new android.widget.HorizontalScrollView(this);
        strip.addView(previews);
        String what = good.size() > 1 ? "these " + good.size() + " items"
                : videos.get(0) ? "this video" : "this photo";
        EditText caption = look.field(good.size() > 1 ? "Add a caption to the first" : "Add a caption",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
                        | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        caption.setMaxLines(3);
        LinearLayout body = column();
        body.addView(strip);
        body.addView(caption, inset());
        if (chat.service.equals("SMS")) {
            body.addView(look.label("Sends as a picture message (MMS). Your carrier may charge.",
                    13, look.muted, false), inset());
        }
        new AlertDialog.Builder(this)
                .setTitle("Send " + what + " to " + chat.title + "?")
                .setView(body)
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Send", (d, w) -> {
                    for (int i = 0; i < good.size(); i++) {
                        send(key, good.get(i), videos.get(i),
                                i == 0 ? caption.getText().toString().trim() : "");
                    }
                })
                .show();
    }

    private void send(String key, Uri picked, boolean video, String caption) {
        ConnectorService current = service;
        if (current == null) return;
        Store.Chat chat = current.store.chat(key);
        if (chat == null) return;
        Connector c = current.connector(chat.service);
        if (c == null || !c.ready()) {
            current.error("Not connected yet, so nothing was sent.");
            return;
        }
        File dir = new File(getFilesDir(), "sent");
        if (video) {
            current.error("Preparing the video\u2026");
            // Copying a video takes a moment, so keep it off the screen's thread.
            new Thread(() -> {
                try {
                    Video ready = Video.prepare(getApplicationContext(), picked, dir);
                    runOnUiThread(() -> c.sendVideo(chat, ready, caption));
                } catch (IOException | RuntimeException e) {
                    runOnUiThread(() -> current.error("Could not prepare that video"));
                }
            }).start();
            return;
        }
        try {
            // Re-saving as JPEG also drops the location and camera details in the file.
            Bitmap image = shrink(ImageDecoder.createSource(getContentResolver(), picked), 2048);
            dir.mkdirs();
            File copy = File.createTempFile("sent", ".jpg", dir);
            try (OutputStream out = new FileOutputStream(copy)) {
                image.compress(Bitmap.CompressFormat.JPEG, 90, out);
            }
            c.sendPhoto(chat, copy.getPath(), image.getWidth(), image.getHeight(), caption);
        } catch (IOException e) {
            current.error("Could not read that photo");
        }
    }

    private View videoView(Store.Message m, int ink) {
        if (m.photo.isEmpty()) {
            Store.Chat chat = service.store.chat(chatKey);
            boolean telegram = chat != null && chat.service.equals("TG");
            TextView t = look.label(telegram ? "\u25b6  Video (tap to download)"
                    : "\u25b6  Video (open in WhatsApp)", 14, ink, false);
            t.setMinHeight(look.dp(44));
            t.setGravity(Gravity.CENTER_VERTICAL);
            t.setOnClickListener(v -> {
                if (!telegram) openWhatsApp();
                else if (service.telegram != null && service.telegram.ready()) {
                    service.error("Downloading\u2026");
                    service.telegram.downloadVideo(chat.id, m.mid);
                }
            });
            return t;
        }
        FrameLayout frame = new FrameLayout(this);
        ImageView still = new ImageView(this);
        String cache = "video " + m.photo;
        Bitmap picture = pictures.get(cache);
        if (picture == null) {
            picture = Video.frame(this, m.photo, look.dp(220));
            if (picture != null) pictures.put(cache, picture);
        }
        still.setImageBitmap(picture);
        still.setAdjustViewBounds(true);
        still.setMinimumHeight(look.dp(120));
        frame.addView(still, new FrameLayout.LayoutParams(look.dp(220), -2));
        TextView play = look.label("\u25b6", 24, 0xFFFFFFFF, false);
        play.setGravity(Gravity.CENTER);
        play.setBackground(look.shape(0x99000000, 28));
        frame.addView(play, new FrameLayout.LayoutParams(look.dp(56), look.dp(56), Gravity.CENTER));
        frame.setContentDescription("Play video");
        frame.setOnClickListener(v -> play(m.photo));
        return frame;
    }

    /** Plays a video full screen, inside Gable. Back closes it. */
    private void play(String from) {
        android.app.Dialog dialog = new android.app.Dialog(this,
                android.R.style.Theme_Black_NoTitleBar_Fullscreen);
        android.widget.VideoView player = new android.widget.VideoView(this);
        android.widget.MediaController controls = new android.widget.MediaController(this);
        controls.setAnchorView(player);
        player.setMediaController(controls);
        if (from.startsWith("content:")) player.setVideoURI(Uri.parse(from));
        else player.setVideoPath(from);
        player.setOnErrorListener((p, what, extra) -> {
            service.error("Could not play that video");
            dialog.dismiss();
            return true;
        });
        FrameLayout screen = new FrameLayout(this);
        screen.addView(player, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));
        dialog.setContentView(screen);
        secure(dialog.getWindow());
        dialog.show();
        player.start();
    }

    // New chat: pick a person, then a service they are on.

    private TextView newTitle;
    private EditText newSearch;
    private View newGroup;

    private void buildNew() {
        search = "";
        LinearLayout screen = column();
        LinearLayout top = header("New chat", 24, true);
        newTitle = (TextView) top.getChildAt(top.getChildCount() - 1);
        screen.addView(top);
        EditText find = newSearch = look.field("Search contacts", plainText());
        screen.addView(find, inset());
        onType(find, this::fillNew);
        LinearLayout.LayoutParams below = inset();
        below.topMargin = look.dp(8);
        newGroup = look.button("New group", false, this::startGroup);
        screen.addView(newGroup, below);
        contactRows = new Rows<>(this::contactRow);
        ListView list = listView(contactRows);
        list.setOnItemClickListener((p, v, i, id) -> pick(contactRows.getItem(i)));
        screen.addView(list, new LinearLayout.LayoutParams(-1, 0, 1));
        sheet = column();
        screen.addView(sheet);
        root.addView(screen);
    }

    private View contactRow(Contact c) {
        LinearLayout r = row(20, 10);
        r.addView(look.avatar(c.name, 44));
        boolean ticked = groupService != null && members.contains(c.ids.get(groupService));
        r.addView(look.name(c.name, 15.5f), gap(grow(), 12, 0));
        if (ticked) r.addView(look.label("\u2713", 20, look.accent, true));
        return r;
    }

    /** A group lives on one service, so that is chosen first. */
    private void startGroup() {
        List<String> tags = new ArrayList<>();
        List<String> names = new ArrayList<>();
        if (service.whatsapp.ready()) {
            tags.add("WA");
            names.add("Start a WhatsApp group");
        }
        if (service.telegram != null && service.telegram.ready()) {
            tags.add("TG");
            names.add("Create a Telegram group");
        }
        if (service.sms.ready() && service.sms.pictures()) {
            tags.add("SMS");
            names.add("Start a text group");
        }
        if (tags.isEmpty()) {
            service.error("Not connected yet");
            return;
        }
        new AlertDialog.Builder(this).setTitle("New group")
                .setItems(names.toArray(new String[0]), (d, which) -> {
                    if (tags.get(which).equals("WA")) {
                        groupInWhatsApp();
                        return;
                    }
                    groupService = tags.get(which);
                    members.clear();
                    picked = null;
                    render();
                }).show();
    }

    /** Making groups from an unofficial app is a risk to the number, so that is left to WhatsApp. */
    private void groupInWhatsApp() {
        new AlertDialog.Builder(this).setTitle("Start the group in WhatsApp")
                .setMessage("Creating a group from an unofficial app could put your number at risk. "
                        + "Start it in WhatsApp instead. It will then appear in Gable, and you can "
                        + "carry on here.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Open WhatsApp", (d, w) -> openWhatsApp())
                .show();
    }

    private void nameGroup() {
        EditText name = look.field("Group name", plainText());
        name.setFilters(new android.text.InputFilter[]{
                new android.text.InputFilter.LengthFilter(128)});
        new AlertDialog.Builder(this).setTitle("Name the group").setView(name)
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Create", (d, w) -> {
                    String title = name.getText().toString().trim();
                    if (title.isEmpty()) {
                        service.error("The group needs a name");
                    } else if (service.telegram == null || !service.telegram.ready()) {
                        service.error("Telegram isn't connected");
                    } else {
                        service.telegram.createGroup(title, new ArrayList<>(members));
                        go("chats");
                    }
                }).show();
    }

    private void pick(Contact c) {
        if (groupService != null) {
            String id = c.ids.get(groupService);
            if (!members.remove(id)) members.add(id);
            // Ready for the next name; clearing the box redraws the list.
            if (newSearch.length() > 0) newSearch.setText("");
            else fillNew();
            return;
        }
        picked = c;
        getSystemService(android.view.inputmethod.InputMethodManager.class)
                .hideSoftInputFromWindow(root.getWindowToken(), 0);
        // Only ask about the one person chosen, never the whole address book.
        if (!c.phone.isEmpty()) {
            if (!c.ids.containsKey("WA")) service.whatsapp.lookup(c.phone);
            if (!c.ids.containsKey("TG") && service.telegram != null) service.telegram.lookup(c.phone);
        }
        render();
    }

    private void fillNew() {
        List<Contact> list = new ArrayList<>(service.contacts.values());
        list.removeIf(c -> c.name.isEmpty() || !c.name.toLowerCase().contains(search));
        if (groupService != null) list.removeIf(c -> !c.ids.containsKey(groupService));
        list.sort((a, b) -> a.name.compareToIgnoreCase(b.name));
        contactRows.show(list);

        sheet.removeAllViews();
        newTitle.setText(groupService != null ? "Add people" : "New chat");
        newGroup.setVisibility(groupService != null ? View.GONE : View.VISIBLE);
        if (groupService != null) {
            sheet.setPadding(look.dp(20), look.dp(8), look.dp(20), look.dp(16));
            sheet.addView(look.label(serviceName(groupService) + " group \u00b7 " + members.size()
                    + " chosen", 14, look.muted, false));
            if (!members.isEmpty()) {
                List<String> chosen = new ArrayList<>();
                for (Contact one : service.contacts.values()) {
                    if (members.contains(one.ids.get(groupService))) chosen.add(one.name);
                }
                sheet.addView(look.label(TextUtils.join(", ", chosen), 14, look.text, false));
                sheet.addView(look.button("Next", true, () -> {
                    if (!groupService.equals("SMS")) {
                        nameGroup();
                        return;
                    }
                    // Text groups have no name.
                    String key = service.sms.chatWith(new java.util.HashSet<>(members));
                    if (key != null) open(key);
                }), gap(wide(), 0, 8));
            }
            return;
        }
        if (picked == null) return;
        sheet.setPadding(look.dp(20), look.dp(16), look.dp(20), look.dp(16));
        sheet.addView(look.label("How do you want to reach " + picked.name + "?", 17, look.text, true));
        Contact c = picked;
        if (c.ids.containsKey("WA")) {
            sheet.addView(look.button("Send to their WhatsApp", false, () -> {
                String key = service.store.ensure("WA", c.ids.get("WA"));
                if (service.store.chat(key).title.isEmpty()) service.store.set(key, "title", c.name);
                open(key);
            }), gap(wide(), 0, 10));
        }
        if (c.ids.containsKey("TG") && service.telegram != null) {
            sheet.addView(look.button("Send to their Telegram", false,
                    () -> service.telegram.startChat(c.ids.get("TG"))), gap(wide(), 0, 10));
        }
        if (c.ids.containsKey("SMS") && service.sms.ready()) {
            sheet.addView(look.button("Send to their SMS", false, () -> {
                String key = service.sms.chatWith(java.util.Collections.singleton(c.ids.get("SMS")));
                if (key != null) open(key);
            }), gap(wide(), 0, 10));
        }
        sheet.addView(look.label("Only services this person is on are shown.", 13, look.muted, false),
                gap(wide(), 0, 10));
    }

    // Settings, including linking both services.

    private String tgState() {
        return service.telegram == null ? "keys" : service.telegram.authState;
    }

    private android.widget.ScrollView settingsScroll;

    private void buildSettings() {
        int at = settingsScroll == null ? 0 : settingsScroll.getScrollY();
        LinearLayout screen = column();
        screen.addView(header("Settings", 24, true));
        LinearLayout body = column();
        body.setPadding(look.dp(18), look.dp(4), look.dp(18), look.dp(24));

        // Anything that needs you starts open.
        boolean showWa = waOpen || !service.whatsapp.linked() || service.whatsapp.state.equals("stopped");
        boolean showTg = tgOpen || service.telegram == null || !service.telegram.ready();

        section(body, "Connections");
        LinearLayout connections = card(body);
        waRow = settingRow(connections, "WhatsApp", "", () -> {
            waOpen = !waOpen;
            built = "";
            render();
        });
        waStatus = look.label("", 14, look.muted, false);
        waStatus.setTextIsSelectable(true);
        if (showWa) {
            connections.addView(waStatus, gap(wide(), 0, 4));
            if (!service.whatsapp.linked()) {
                connections.addView(look.label("Enter your number with country code, get a code, then "
                        + "in WhatsApp: Linked devices > Link a device > Link with phone number "
                        + "instead.", 14, look.text, false), gap(wide(), 0, 8));
                EditText phone = look.field("+1...", InputType.TYPE_CLASS_PHONE);
                connections.addView(phone, gap(wide(), 0, 8));
                connections.addView(look.button("Get pairing code", true,
                        () -> service.whatsapp.pair(phone.getText().toString())), gap(wide(), 0, 8));
            }
            if (service.whatsapp.state.equals("stopped")) {
                connections.addView(look.button("Try WhatsApp again", true, this::confirmResume),
                        gap(wide(), 0, 8));
            }
            connections.addView(look.button("Open WhatsApp", false, this::openWhatsApp),
                    gap(wide(), 0, 8));
            if (service.whatsapp.linked()) {
                connections.addView(look.button("Unlink WhatsApp", false, this::confirmUnlink),
                        gap(wide(), 0, 8));
            }
        }
        tgRow = settingRow(connections, "Telegram", "", () -> {
            tgOpen = !tgOpen;
            built = "";
            render();
        });
        tgStatus = look.label("", 14, look.muted, false);
        if (showTg) {
            LinearLayout inner = column();
            connections.addView(inner, gap(wide(), 0, 4));
            inner.addView(tgStatus);
            telegramControls(inner);
        }
        smsRow = null;
        if (SmsConnector.built(this)) {
            smsRow = settingRow(connections, "SMS", "", this::smsSwitch);
            if (service.sms.ready()) {
                // Set in from the edge, so these read as belonging to SMS.
                LinearLayout under = column();
                under.setPadding(look.dp(20), 0, 0, 0);
                connections.addView(under, wide());
                settingRow(under, "Picture & group messages",
                        service.sms.pictures() ? "On" : "Off", this::picturesSwitch);
                toggle(under, "Notify me about texts", "sms_notify", false);
                settingRow(under, "Turn off RCS chats", "\u203a", this::rcsNotice);
            }
        }
        if (!SmsConnector.built(this)) {
            // Not released yet: shown greyed out, and does nothing.
            View soon = (View) settingRow(connections, "SMS", "Coming soon", () -> { }).getParent();
            soon.setClickable(false);
            soon.setAlpha(0.45f);
        }

        section(body, "Blocked people");
        LinearLayout people = card(body);
        List<Store.Chat> blocked = service.store.blocked();
        if (blocked.isEmpty()) settingRow(people, "Nobody blocked from Gable", "", () -> { });
        for (Store.Chat chat : blocked) {
            LinearLayout entry = column();
            entry.addView(look.name(chat.title.isEmpty() ? "No name" : chat.title, 15));
            entry.addView(look.label(serviceName(chat.service), 14, look.muted, false));
            listEntry(people, entry, "Unblock", () -> {
                Connector connector = service.connector(chat.service);
                if (connector == null || !connector.ready()) {
                    service.error(serviceName(chat.service) + " isn't connected");
                } else {
                    connector.block(chat, false);
                }
            });
        }
        body.addView(look.label("Press and hold a chat, or tap the name at the top of it, to block "
                + "someone.", 14, look.muted, false), gap(wide(), 0, 6));

        section(body, "Meta AI and Muse");
        LinearLayout ai = card(body);
        List<Store.Chat> hidden = service.store.aiHidden();
        settingRow(ai, "Blocked chats", hidden.isEmpty() ? "None yet" : "", () -> { });
        for (Store.Chat chat : hidden) {
            LinearLayout entry = column();
            entry.addView(look.name(chat.title.isEmpty() ? "Chat without a name" : chat.title, 15));
            listEntry(ai, entry, "Allow", () -> {
                service.whatsapp.allowAi(chat.id);
                service.store.showAfterAi(chat.key);
                go("chats");
            });
        }
        List<Store.AiUser> users = service.store.aiUsers();
        settingRow(ai, "People seen using it", users.isEmpty() ? "None yet" : "", () -> { });
        for (Store.AiUser u : users) {
            String number = u.phone.isEmpty() ? "" : "+" + u.phone;
            String detail = (number.isEmpty() || number.equals(u.name) ? "" : number + "\n")
                    + service.aiPlace(u.chat, u.name) + " \u00b7 " + when(u.date);
            LinearLayout entry = column();
            entry.addView(look.name(u.name, 15));
            entry.addView(look.label(detail, 14, look.muted, false));
            listEntry(ai, entry, "Copy", () -> {
                getSystemService(android.content.ClipboardManager.class).setPrimaryClip(
                        android.content.ClipData.newPlainText("contact",
                                number.isEmpty() ? u.name : number));
                service.error("Copied");
            });
        }
        body.addView(look.label("Gable blocks chats where it spots Meta AI. It can't tell if someone "
                + "shares a chat with it privately.", 14, look.muted, false), gap(wide(), 0, 6));

        section(body, "Privacy");
        LinearLayout privacy = card(body);
        settingRow(privacy, "Lock Gable", setting("lock", false) ? "On" : "Off", this::lockSwitch);
        toggle(privacy, "Message text in notifications", "notify_text", false);
        toggle(privacy, "Send read receipts", "receipts", false);
        toggle(privacy, "Block screenshots", "no_shots", true);

        section(body, "Chats");
        LinearLayout chatsCard = card(body);
        toggle(chatsCard, "Profile photos in chats", "photos", false);
        toggle(chatsCard, "Save photos to gallery", "save_photos", true);
        toggle(chatsCard, "Link previews", "previews", true);
        settingRow(chatsCard, "Theme", new String[]{"Follow phone", "Light", "Dark"}[
                getSharedPreferences("app", MODE_PRIVATE).getInt("theme", 0)], this::pickTheme);

        section(body, "Phone");
        LinearLayout phoneCard = card(body);
        settingRow(phoneCard, "Run in background", "\u203a", this::allowBackground);
        settingRow(phoneCard, "Stop double notifications", "\u203a", this::quietOthers);
        settingRow(phoneCard, "Hide \"connected\" notice", "\u203a", () -> startActivity(
                new Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                        .putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName())
                        .putExtra(Settings.EXTRA_CHANNEL_ID, "service")));
        section(body, "About");
        body.addView(banner(), gap(wide(), 0, 6));
        body.addView(look.label("Free, with no paywalls and no ads. Gable works entirely on your "
                + "phone. There is no Gable computer in between: it connects straight to "
                + "WhatsApp and Telegram, and we never see your messages.", 14, look.text, false), gap(wide(), 0, 8));
        LinearLayout about = card(body);
        settingRow(about, "Contact", "gablechat@fastmail.com \u203a", () -> {
            try {
                startActivity(new Intent(Intent.ACTION_SENDTO,
                        Uri.parse("mailto:gablechat@fastmail.com")));
            } catch (android.content.ActivityNotFoundException e) {
                service.error("No email app found. Write to gablechat@fastmail.com");
            }
        });
        String version = "";
        try {
            version = getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (android.content.pm.PackageManager.NameNotFoundException ignored) {
        }
        settingRow(about, "Version", version, () -> { });
        body.addView(look.label("Made by Patrick with hopes of peace and privacy \ud83d\ude42", 14,
                look.muted, false), gap(wide(), 0, 10));
        android.widget.ScrollView scroll = new android.widget.ScrollView(this);
        scroll.addView(body);
        settingsScroll = scroll;
        scroll.post(() -> scroll.setScrollY(at));
        screen.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        root.addView(screen);
    }

    private static String serviceName(String tag) {
        return tag.equals("WA") ? "WhatsApp" : tag.equals("SMS") ? "SMS" : "Telegram";
    }

    private static final String RCS = "Turn off RCS chats to see all your texts here. Your messages "
            + "app may send some as \"RCS chats\", which Android doesn't let other apps read, so "
            + "they would be missing from Gable with no warning. Turning RCS off loses typing "
            + "indicators, read receipts and sharper pictures in texts. Older RCS chats may still "
            + "not appear.";

    private void rcsNotice() {
        new AlertDialog.Builder(this).setTitle("RCS chats").setMessage(RCS)
                .setNegativeButton("Close", null)
                .setPositiveButton("Open messages app", (d, w) -> openMessages())
                .show();
    }

    private void openMessages() {
        try {
            startActivity(Intent.makeMainSelectorActivity(Intent.ACTION_MAIN,
                    Intent.CATEGORY_APP_MESSAGING).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (android.content.ActivityNotFoundException e) {
            service.error("Open your messages app from the home screen");
        }
    }

    private void picturesSwitch() {
        android.content.SharedPreferences app = getSharedPreferences("app", MODE_PRIVATE);
        Runnable flip = () -> {
            app.edit().putBoolean("mms", !service.sms.pictures()).apply();
            built = "";
            render();
        };
        if (service.sms.pictures()) {
            flip.run();
            return;
        }
        new AlertDialog.Builder(this).setTitle("Send picture and group texts?")
                .setMessage("These are MMS, and your carrier may charge for each one. To control "
                        + "downloading incoming ones, use your messages app (Auto-download MMS). "
                        + "WhatsApp or Telegram send pictures over data or Wi-Fi instead.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Turn on", (d, w) -> flip.run())
                .show();
    }

    private void smsSwitch() {
        AlertDialog.Builder dialog = new AlertDialog.Builder(this).setNegativeButton("Cancel", null);
        if (service.sms.ready()) {
            dialog.setTitle("Turn SMS off?")
                    .setMessage("This removes texts from Gable only. They stay in your SMS app.")
                    .setPositiveButton("Turn off", (d, w) -> service.sms.turnOff());
        } else {
            dialog.setTitle("Show your texts in Gable?")
                    .setMessage("Your current messages app stays in charge, so no text can get lost. "
                            + "Gable reads your texts and contact names on this phone, and can "
                            + "reply. SMS is not encrypted, and your mobile plan may charge.\n\n"
                            + RCS)
                    .setNeutralButton("Open messages app", (d, w) -> openMessages())
                    .setPositiveButton("Turn on",
                            (d, w) -> requestPermissions(SmsConnector.PERMISSIONS, 3));
        }
        dialog.show();
    }

    @Override
    public void onRequestPermissionsResult(int request, String[] asked, int[] results) {
        if (request == 5) {
            if (results.length > 0 && results[0] == android.content.pm.PackageManager.PERMISSION_GRANTED
                    && service != null) {
                service.error("Tap the microphone again to record");
            }
            return;
        }
        if (request == 4 && service != null && callChat != null) {
            Store.Chat chat = service.store.chat(callChat);
            callChat = null;
            // Without the permission this still opens the chat in the other app.
            if (chat != null) placeCall(chat, callVideo);
            return;
        }
        if (request != 3 || service == null) return;
        for (int result : results) {
            if (result != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                service.error("SMS stays off. If Android didn't ask, open Gable's app info, tap "
                        + "\u22ee and allow restricted settings, then try again.");
                return;
            }
        }
        if (results.length == 0) return;
        service.sms.turnOn();
        render();
    }

    private boolean setting(String name, boolean unset) {
        return ConnectorService.pref(this, name, unset);
    }

    private void set(String name, boolean value) {
        getSharedPreferences("app", MODE_PRIVATE).edit().putBoolean(name, value).apply();
    }

    private void toggle(LinearLayout card, String words, String name, boolean unset) {
        settingRow(card, words, setting(name, unset) ? "On" : "Off", () -> {
            set(name, !setting(name, unset));
            secure(getWindow());
            built = "";
            render();
        });
    }

    /** Keeps screenshots and the recent-apps picture blank when asked to. */
    private void secure(android.view.Window window) {
        if (setting("no_shots", true)) window.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE);
        else window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE);
        setRecentsScreenshotEnabled(!setting("lock", false));
    }

    private void pickTheme() {
        int[] modes = {android.app.UiModeManager.MODE_NIGHT_AUTO, android.app.UiModeManager.MODE_NIGHT_NO,
                android.app.UiModeManager.MODE_NIGHT_YES};
        new AlertDialog.Builder(this).setTitle("Theme")
                .setItems(new String[]{"Follow phone", "Light", "Dark"}, (d, which) -> {
                    getSharedPreferences("app", MODE_PRIVATE).edit().putInt("theme", which).apply();
                    getSystemService(android.app.UiModeManager.class).setApplicationNightMode(modes[which]);
                    built = "";
                    render();
                }).show();
    }

    private void lockSwitch() {
        if (!getSystemService(android.app.KeyguardManager.class).isDeviceSecure()) {
            service.error("Set a screen lock on your phone first.");
            return;
        }
        boolean on = setting("lock", false);
        // Prove it's you before turning it either way.
        authenticate(() -> {
            set("lock", !on);
            unlocked = true;
            leftAt = android.os.SystemClock.elapsedRealtime();
            secure(getWindow());
            built = "";
            render();
        });
    }

    private void lock() {
        unlocked = false;
        if (service != null) service.visibleChat = null;
        if (lockScreen == null) {
            android.app.Dialog cover = new android.app.Dialog(this,
                    android.R.style.Theme_DeviceDefault_NoActionBar_Fullscreen);
            LinearLayout middle = column();
            middle.setGravity(Gravity.CENTER);
            middle.setPadding(look.dp(32), 0, look.dp(32), 0);
            middle.setBackgroundColor(look.bg);
            middle.addView(logo(), new LinearLayout.LayoutParams(look.dp(80), look.dp(80)));
            TextView title = look.heading("Gable Chat is locked", 20, look.text);
            title.setGravity(Gravity.CENTER);
            middle.addView(title, gap(wide(), 0, 16));
            middle.addView(look.button("Unlock", true, this::unlock), gap(wide(), 0, 24));
            cover.setContentView(middle);
            cover.setOnCancelListener(d -> {
                lockScreen = null;
                moveTaskToBack(true);
            });
            secure(cover.getWindow());
            cover.show();
            lockScreen = cover;
        }
        unlock();
    }

    private void unlock() {
        authenticate(() -> {
            unlocked = true;
            leftAt = android.os.SystemClock.elapsedRealtime();
            if (lockScreen != null) lockScreen.dismiss();
            lockScreen = null;
            render();
            takeShare();
        });
    }

    /** Fingerprint, face or the phone's own PIN. */
    private void authenticate(Runnable done) {
        if (asking) return;
        asking = true;
        new android.hardware.biometrics.BiometricPrompt.Builder(this)
                .setTitle("Unlock Gable Chat")
                .setAllowedAuthenticators(
                        android.hardware.biometrics.BiometricManager.Authenticators.BIOMETRIC_WEAK
                        | android.hardware.biometrics.BiometricManager.Authenticators.DEVICE_CREDENTIAL)
                .build()
                .authenticate(new android.os.CancellationSignal(), getMainExecutor(),
                        new android.hardware.biometrics.BiometricPrompt.AuthenticationCallback() {
                            @Override
                            public void onAuthenticationSucceeded(
                                    android.hardware.biometrics.BiometricPrompt.AuthenticationResult r) {
                                asking = false;
                                done.run();
                            }

                            @Override
                            public void onAuthenticationError(int code, CharSequence words) {
                                asking = false;
                            }
                        });
    }

    private void chatMenu(Store.Chat chat) {
        List<String> items = new ArrayList<>();
        List<Runnable> actions = new ArrayList<>();
        items.add(chat.pinned ? "Unpin" : "Pin to the top");
        actions.add(() -> {
            service.store.set(chat.key, "pinned", chat.pinned ? 0 : 1);
            service.changed();
        });
        items.add(chat.quiet ? "Unmute" : "Mute in Gable");
        actions.add(() -> {
            service.store.set(chat.key, "quiet", chat.quiet ? 0 : 1);
            if (!chat.quiet) service.dismiss(chat.key);
            service.changed();
        });
        if (!chat.group && !chat.service.equals("SMS")) {
            items.add("Block");
            actions.add(() -> confirmBlock(chat));
        }
        if (!chat.service.equals("SMS")) {
            items.add("Disappearing messages");
            actions.add(() -> disappearing(chat));
        }
        items.add("Delete chat");
        actions.add(() -> confirmDelete(chat));
        new AlertDialog.Builder(this).setTitle(chat.title)
                .setItems(items.toArray(new String[0]), (d, which) -> actions.get(which).run())
                .show();
    }

    private static String span(int seconds) {
        if (seconds == 0) return "Off";
        int days = seconds / 86400;
        return days == 1 ? "1 day" : days + " days";
    }

    /** Two different things, so which one is chosen first. */
    private void disappearing(Store.Chat chat) {
        String where = serviceName(chat.service);
        new AlertDialog.Builder(this).setTitle("Disappearing messages")
                .setItems(new String[]{
                        "For everyone, in " + where + " (" + span(chat.expiry) + ")",
                        "In Gable (" + (chat.keep == 0 ? "Same as chat" : span(chat.keep)) + ")"}, (d, which) -> {
                    if (which == 0) timerForEveryone(chat);
                    else timerHere(chat);
                }).show();
    }

    private void timerForEveryone(Store.Chat chat) {
        String where = serviceName(chat.service);
        // The lengths each service accepts.
        int[] seconds = chat.service.equals("WA") ? new int[]{0, 86400, 7 * 86400, 90 * 86400}
                : new int[]{0, 86400, 7 * 86400, 30 * 86400};
        String[] names = new String[seconds.length];
        for (int i = 0; i < seconds.length; i++) names[i] = span(seconds[i]);
        new AlertDialog.Builder(this).setTitle("New messages disappear for everyone after")
                .setItems(names, (d, which) -> {
                    Connector connector = service.connector(chat.service);
                    if (connector == null || !connector.ready()) {
                        service.error(where + " isn't connected");
                    } else {
                        connector.setTimer(chat, seconds[which]);
                    }
                }).show();
    }

    private void timerHere(Store.Chat chat) {
        int[] seconds = {0, 86400, 7 * 86400, 30 * 86400};
        String[] names = {"Same as chat", "Keep 1 day", "Keep 7 days", "Keep 30 days"};
        new AlertDialog.Builder(this).setTitle("Gable removes older messages")
                .setItems(names, (d, which) -> {
                    Runnable apply = () -> {
                        service.store.set(chat.key, "keep", seconds[which]);
                        service.store.purge();
                        service.changed();
                    };
                    if (seconds[which] == 0) {
                        apply.run();
                        return;
                    }
                    new AlertDialog.Builder(this).setTitle(names[which] + "?")
                            .setMessage("Older messages in this chat are removed from Gable now, "
                                    + "and newer ones as they age. " + serviceName(chat.service)
                                    + ", the other person and photos saved to your gallery are "
                                    + "not touched.")
                            .setNegativeButton("Cancel", null)
                            .setPositiveButton("OK", (again, w) -> apply.run())
                            .show();
                }).show();
    }

    private void confirmBlock(Store.Chat chat) {
        String where = serviceName(chat.service);
        new AlertDialog.Builder(this).setTitle("Block " + chat.title + "?")
                .setMessage("This blocks them on your " + where + " account, not just in Gable. "
                        + "They can't message or call you there. You can unblock them in Gable's "
                        + "Settings.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Block", (d, w) -> {
                    Connector connector = service.connector(chat.service);
                    if (connector == null || !connector.ready()) {
                        service.error(where + " isn't connected");
                        return;
                    }
                    connector.block(chat, true);
                    go("chats");
                }).show();
    }

    /** WhatsApp allows an edit for 15 minutes, Telegram for two days; text messages never. */
    private boolean canEdit(Store.Chat chat, Store.Message m) {
        if (!m.out || m.photo != null || chat.service.equals("SMS")) return false;
        long age = System.currentTimeMillis() / 1000 + service.clockOffset - m.date;
        return age < (chat.service.equals("WA") ? 15 * 60 : 48 * 60 * 60);
    }

    private void startEdit(Store.Message m) {
        replyWith(null);
        editing = m;
        replyBar.setText("Editing your message   \u2715");
        replyBar.setContentDescription("Editing your message. Tap to cancel.");
        replyBar.setVisibility(View.VISIBLE);
        replyBox.setText(m.text);
        replyBox.setSelection(replyBox.length());
        replyBox.requestFocus();
        getSystemService(android.view.inputmethod.InputMethodManager.class).showSoftInput(replyBox, 0);
    }

    private View callButton(int icon, String words, Runnable action) {
        android.widget.ImageButton b = new android.widget.ImageButton(this);
        b.setImageResource(icon);
        b.setImageTintList(android.content.res.ColorStateList.valueOf(look.text));
        b.setBackgroundColor(0);
        b.setContentDescription(words);
        b.setOnClickListener(v -> action.run());
        b.setLayoutParams(new LinearLayout.LayoutParams(look.dp(48), look.dp(48)));
        return b;
    }

    /** Asks to read contacts the first time, so the call can start without another tap. */
    private void call(String key, boolean video) {
        Store.Chat chat = service.store.chat(key);
        if (chat == null) return;
        if (chat.service.equals("SMS")) {
            String number = service.sms.address(chat);
            if (number == null || !Calls.dial(this, number)) service.error("There's no number to call.");
            return;
        }
        if (checkSelfPermission(Manifest.permission.READ_CONTACTS)
                != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            callChat = key;
            callVideo = video;
            requestPermissions(new String[]{Manifest.permission.READ_CONTACTS}, 4);
            return;
        }
        placeCall(chat, video);
    }

    private void placeCall(Store.Chat chat, boolean video) {
        String number = "";
        if (chat.service.equals("TG")) {
            if (service.telegram != null) number = service.telegram.phone(chat.id);
        } else if (chat.id.endsWith("@s.whatsapp.net")) {
            number = chat.id.substring(0, chat.id.indexOf('@'));
        }
        if (!number.isEmpty() && !number.startsWith("+")) number = "+" + number;
        if (Calls.direct(this, chat.service, chat.id, number, video)) return;
        if (Calls.openChat(this, chat.service, chat.id, number)) {
            service.error("Tap the " + (video ? "video" : "call") + " button in this chat.");
        } else {
            service.error("Couldn't open " + serviceName(chat.service) + " for this person.");
        }
    }

    /** Their picture, or their initials until there is one. */
    private View stamp(Store.Chat chat, int size) {
        if (!setting("photos", false)) return look.avatar(chat.title, size);
        service.wantPicture(chat);
        Bitmap picture = Avatars.arch(this, chat.key, look.dp(size));
        if (picture == null) return look.avatar(chat.title, size);
        ImageView v = new ImageView(this);
        v.setImageBitmap(picture);
        v.setLayoutParams(new LinearLayout.LayoutParams(look.dp(size), look.dp(size)));
        return v;
    }

    /** Three arches over the name and the slogan. */
    private View banner() {
        LinearLayout banner = row(0, 0);
        banner.setGravity(Gravity.CENTER_VERTICAL);
        float round = look.dp(9), foot = look.dp(2);
        for (int color : new int[]{0xFFA84C25, 0xFFC99A3B, 0xFF1F8079}) {
            View arch = new View(this);
            android.graphics.drawable.GradientDrawable shape =
                    new android.graphics.drawable.GradientDrawable();
            shape.setColor(color);
            shape.setCornerRadii(new float[]{round, round, round, round, foot, foot, foot, foot});
            arch.setBackground(shape);
            LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(look.dp(18), look.dp(18));
            size.setMarginEnd(look.dp(5));
            banner.addView(arch, size);
        }
        LinearLayout words = column();
        words.addView(look.heading("Gable Chat", 20, look.text));
        words.addView(look.label("All your chats, under one roof.", 14, look.muted, false));
        banner.addView(words, gap(grow(), 8, 0));
        return banner;
    }

    /** The app's icon. */
    private ImageView logo() {
        ImageView v = new ImageView(this);
        v.setImageResource(R.mipmap.ic_launcher);
        v.setContentDescription("Gable Chat");
        return v;
    }

    private void section(LinearLayout body, String title) {
        body.addView(look.heading(title, 16, look.text), gap(wide(), 0, 18));
    }

    private LinearLayout card(LinearLayout body) {
        LinearLayout card = column();
        card.setPadding(look.dp(14), look.dp(2), look.dp(14), look.dp(2));
        card.setBackground(look.box(look.card, look.line, 10, 10, 10, 10));
        body.addView(card, gap(wide(), 0, 6));
        return card;
    }

    private void divide(LinearLayout card) {
        if (card.getChildCount() == 0) return;
        View rule = new View(this);
        rule.setBackgroundColor(look.line);
        card.addView(rule, new LinearLayout.LayoutParams(-1, look.dp(1)));
    }

    /** A tappable line in a card. Returns the text on its right, to update later. */
    private TextView settingRow(LinearLayout card, String name, String value, Runnable action) {
        divide(card);
        LinearLayout r = row(0, 0);
        r.setMinimumHeight(look.dp(52));
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.addView(look.label(name, 15, look.text, false), grow());
        TextView right = look.label(value, 15, look.muted, false);
        r.addView(right, natural());
        r.setOnClickListener(v -> action.run());
        card.addView(r, wide());
        return right;
    }

    private void listEntry(LinearLayout card, LinearLayout words, String action, Runnable run) {
        divide(card);
        LinearLayout r = row(0, 8);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.addView(words, grow());
        r.addView(look.label(action, 15, look.accent, true), natural());
        r.setOnClickListener(v -> run.run());
        card.addView(r, wide());
    }

    private void telegramControls(LinearLayout body) {
        switch (tgState()) {
            case "keys": {
                EditText id = look.field("api_id", InputType.TYPE_CLASS_NUMBER);
                EditText hash = look.field("api_hash",
                        InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
                body.addView(id, gap(wide(), 0, 8));
                body.addView(hash, gap(wide(), 0, 8));
                body.addView(look.button("Save", true, () -> {
                    try {
                        String h = hash.getText().toString().trim();
                        if (!h.isEmpty()) {
                            service.saveTelegramKeys(Integer.parseInt(id.getText().toString().trim()), h);
                        }
                    } catch (NumberFormatException e) {
                        service.error("api_id should be a number");
                    }
                }), gap(wide(), 0, 8));
                break;
            }
            case "authorizationStateWaitPhoneNumber":
                ask(body, "Phone number with country code", InputType.TYPE_CLASS_PHONE);
                break;
            case "authorizationStateWaitCode":
                ask(body, "Login code (look in the official Telegram app)", InputType.TYPE_CLASS_NUMBER);
                break;
            case "authorizationStateWaitPassword":
                if (!service.telegram.passwordHint.isEmpty()) {
                    body.addView(look.label("Your hint: " + service.telegram.passwordHint,
                            14, look.text, false), gap(wide(), 0, 8));
                }
                ask(body, "Two-step verification password",
                        InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
                break;
            case "authorizationStateReady":
                body.addView(look.button("Log out of Telegram", false, this::confirmLogOut),
                        gap(wide(), 0, 8));
                break;
            default:
        }
        if (service.telegram != null && !service.telegram.ready()
                && !tgState().equals("authorizationStateWaitPhoneNumber")) {
            body.addView(look.button("Start again", false, service.telegram::logOut),
                    gap(wide(), 0, 8));
        }

    }

    private void ask(LinearLayout body, String label, int type) {
        EditText e = look.field(label, type);
        if (tgState().equals("authorizationStateWaitPassword")) {
            // Let a password manager fill this one.
            e.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_YES);
            e.setAutofillHints(View.AUTOFILL_HINT_PASSWORD);
        }
        body.addView(e, gap(wide(), 0, 8));
        body.addView(look.button("Continue", true,
                () -> {
                    // A password may really start or end with a space.
                    String s = e.getText().toString();
                    boolean password = (type & InputType.TYPE_TEXT_VARIATION_PASSWORD)
                            == InputType.TYPE_TEXT_VARIATION_PASSWORD && (type & InputType.TYPE_CLASS_TEXT) != 0;
                    service.telegram.submit(password ? s : s.trim());
                }), gap(wide(), 0, 8));
    }

    private void fillSettings() {
        waStatus.setText("Status: " + service.whatsapp.state
                + (service.whatsapp.stopReason.isEmpty() ? "" : "\n" + service.whatsapp.stopReason)
                + (service.whatsapp.code.isEmpty() ? "" : "\n\nYour code: " + service.whatsapp.code));
        if (smsRow != null) smsRow.setText(service.sms.ready() ? "On \u203a" : "Off");
        String wa = service.whatsapp.state;
        waRow.setText(wa.equals("connected") ? "Connected \u203a" : wa.equals("unlinked")
                || wa.equals("loggedout") ? "Not linked" : wa.equals("stopped") ? "Stopped"
                : "Connecting\u2026");
        tgRow.setText(service.telegram != null && service.telegram.ready()
                ? "Connected \u203a" : "Not connected");
        TelegramConnector t = service.telegram;
        String status = t != null && t.ready() ? "Status: connected" : "Status: not connected";
        if (t != null && t.checking) {
            status = "Status: checking with Telegram\u2026";
        } else if (t != null && !t.loginError.isEmpty()) {
            status += "\nTelegram says: " + (t.loginError.equals("PASSWORD_HASH_INVALID")
                    ? "that password is wrong" : t.loginError);
        }
        tgStatus.setText(status);
    }

    private void confirmResume() {
        new AlertDialog.Builder(this)
                .setTitle("Try WhatsApp again?")
                .setMessage("First open official WhatsApp and check for any warning about your "
                        + "account. If there is one, don't reconnect.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Try again", (d, w) -> {
                    service.whatsapp.resume();
                    go("chats");
                })
                .show();
    }

    private void confirmUnlink() {
        new AlertDialog.Builder(this)
                .setTitle("Unlink WhatsApp?")
                .setMessage("Gable forgets the WhatsApp chats stored here. Nothing is deleted from "
                        + "your WhatsApp account. You can then link another number.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Unlink", (d, w) -> service.whatsapp.unlink())
                .show();
    }

    private void confirmLogOut() {
        new AlertDialog.Builder(this)
                .setTitle("Log out of Telegram?")
                .setMessage("Gable forgets the Telegram chats stored here. Nothing is deleted from "
                        + "your Telegram account. You can then log in with another number.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Log out", (d, w) -> service.telegram.logOut())
                .show();
    }

    private void quietOthers() {
        new AlertDialog.Builder(this).setTitle("Stop double notifications")
                .setItems(new String[]{"WhatsApp's notifications", "Telegram's notifications",
                        "Gable's \"connected\" notice"}, (d, which) -> {
                    if (which == 2) {
                        startActivity(new Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                                .putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName())
                                .putExtra(Settings.EXTRA_CHANNEL_ID, "service"));
                        return;
                    }
                    String app = which == 0 ? "com.whatsapp" : "org.telegram.messenger";
                    new AlertDialog.Builder(this)
                            .setTitle("Turn off messages, keep calls")
                            .setMessage("On the next screen tap Notifications, then turn off the "
                                    + "message kinds. Leave calls on: Gable doesn't ring for "
                                    + "calls.")
                            .setNegativeButton("Cancel", null)
                            .setPositiveButton("Continue", (again, w) -> {
                                try {
                                    startActivity(new Intent(
                                            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                            Uri.parse("package:" + app)));
                                } catch (android.content.ActivityNotFoundException e) {
                                    service.error("That app isn't installed");
                                }
                            }).show();
                }).show();
    }

    private void openWhatsApp() {
        Intent i = getPackageManager().getLaunchIntentForPackage("com.whatsapp");
        if (i == null) {
            service.error("WhatsApp is not installed");
            return;
        }
        service.whatsAppOpened();
        startActivity(i);
    }

    private void allowBackground() {
        if (getSystemService(PowerManager.class).isIgnoringBatteryOptimizations(getPackageName())) {
            service.error("Already allowed");
            return;
        }
        startActivity(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                Uri.parse("package:" + getPackageName())));
    }
}
