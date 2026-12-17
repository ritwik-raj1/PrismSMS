package app.prism.sms;

import android.Manifest;
import android.app.*;
import android.app.role.RoleManager;
import android.content.*;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.database.*;
import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.*;
import android.provider.Telephony;
import android.text.*;
import android.text.style.ForegroundColorSpan;
import android.text.style.StyleSpan;
import android.view.*;
import android.widget.*;
import java.util.*;
import java.util.concurrent.*;

public class Main extends Activity {
    private LinearLayout root, header;
    private ListView list;
    private FrameLayout messagePane, messageContent, leavingCategoryPage, dragCategoryPage;
    private int categoryAnimationGeneration;
    private Category dragCategoryTarget;
    private int dragCategorySign;
    private final Map<Category,List<Row>> swipePreviews = new HashMap<>();
    private int swipePreviewGeneration=-1, swipePreviewCorrections=-1;
    private static final int PREVIEW_LIMIT = 64;
    private static final long STARTUP_CATEGORY_DELAY_MS = 1500;
    private List<Row> homePreview = Collections.emptyList();
    private String previewKey;
    private int previewFirst, previewOffset;
    private boolean scopeReady;
    private List<Row> homeScope;
    private boolean homeFresh;
    // Keep a bounded snapshot across screens while Android's provider stays unchanged.
    private List<Row> inboxRows;
    private int inboxGeneration;
    private long categoriesAfter;
    private Runnable pendingCategoryWork;
    private boolean triedDiskPreview, showingDiskPreview;
    private int savedPreviewGeneration = -1;
    private void invalidateInbox() {
        homeFresh=false; inboxGeneration++;
    }
    private void invalidateSms() {
        inboxRows = null;
        invalidateInbox();
    }
    private People people = new People();
    private TextView conversationTitle;
    private int contactsGeneration;
    private final ContentObserver contactsObserver = new ContentObserver(new Handler(Looper.getMainLooper())) {
        @Override public void onChange(boolean self) { contactsDirty=true; if (resumed) readContacts(); }
    };
    private boolean watchingContacts,contactsDirty=true;
    private EditText recipient, draft;
    private Drafts drafts;
    private String draftKey;
    private ChatRoute pendingRoute;
    private static final ExecutorService outbox=Executors.newSingleThreadExecutor();
    private static class Submission {
        final String who,body,key;
        final long thread,generation;
        final int sim,choice;
        Submission(Main editor) {
            who=editor.address; body=editor.draft.getText().toString(); key=editor.draftKey;
            thread=editor.thread; generation=editor.editorGeneration;
            sim=editor.shownSim; choice=editor.simChoice();
        }
        boolean matches(Main editor) {
            return editor.chatting && editor.draft!=null && generation==editor.editorGeneration
                && thread==editor.thread && who.equals(editor.address) && key.equals(editor.draftKey)
                && sim==editor.shownSim && body.contentEquals(editor.draft.getText());
        }
    }
    // Keep the click in flight across rotations without retaining an Activity.
    private static final class SendState {
        Submission active;
        Main owner;
    }
    private SendState sendState=new SendState();
    private long editorGeneration;
    private final Runnable reloadRecipient=this::load;
    private TextView simChip;
    private ImageButton sendButton;
    private List<SmsLines.Line> lines = Collections.emptyList();
    private int draftSim = SmsLines.AUTO, shownSim = SmsLines.AUTO;
    private boolean showLinesAfterPermission;
    private static final int SIM_PERMISSION = 4;
    private TextView empty;
    private String address = "", pendingBody = "";
    private long thread = -1;
    private enum Page { MESSAGES, SETTINGS, THEME, CHAT, SWIPES, BLOCKED, BIN, BIN_REVIEW, ARCHIVE, BACKUP, OTP_CLEANUP, CATEGORIES, PERMISSIONS, ABOUT, SCHEDULED, REMINDERS }
    private static final int SAVE_BACKUP=5, OPEN_BACKUP=6, SAVE_PROTECTED=7;
    private BackupSession transfer;
    private boolean protectExport=true;
    private final Set<Dialog> dialogs=Collections.newSetFromMap(new WeakHashMap<>());
    private void showDialogWindow(Dialog dialog) {
        dialogs.add(dialog);
        dialog.show();
    }
    private void dismissSensitiveWindows() {
        for (Dialog dialog:new ArrayList<>(dialogs)) if (dialog!=null && dialog.isShowing()) dialog.dismiss();
        dialogs.clear();
    }
    private boolean secureScreen() { return getPreferences(MODE_PRIVATE).getBoolean("screenPrivacy",false); }
    private void secure(Window window) {
        if (secureScreen()) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        else window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE);
    }
    private void updateScreenPrivacy() {
        secure(getWindow());
        if (Build.VERSION.SDK_INT>=33) setRecentsScreenshotEnabled(!secureScreen());
    }

    private void notificationOptions() {
        AlertDialog dialog=new AlertDialog.Builder(this).setTitle("Notification previews")
            .setSingleChoiceItems(NotificationPrivacy.LABELS,NotificationPrivacy.mode(this),(d,choice) -> {
                NotificationPrivacy.setMode(this,choice);
                d.dismiss();
                reader.execute(() -> {
                    if (!NotificationPrivacy.canRead(this)) return;
                    ScheduledMessages.refreshNotifications(this);
                    SmsReminders.rescheduleAll(this);
                });
                screen();
            }).setNegativeButton("Cancel",null).create();
        showRoundedDialog(dialog,false);
    }

    private void screenOptions() {
        boolean enabled=secureScreen();
        AlertDialog dialog=new AlertDialog.Builder(this).setTitle("Screen privacy")
            .setMessage("Hide Prism in Recents and block screenshots and screen recording while viewing messages.")
            .setNegativeButton("Cancel",null)
            .setPositiveButton(enabled ? "Turn off" : "Turn on",(d,w) -> {
                getPreferences(MODE_PRIVATE).edit().putBoolean("screenPrivacy",!enabled).apply();
                screen();
            }).create();
        showRoundedDialog(dialog,false);
    }
    private boolean markingInbox;
    private AlertDialog readPrompt;
    private String reviewToken;
    private BinList binList;
    // Null means normal browsing. An empty set lets Select start with no checks.
    private Set<String> binSelection;
    private boolean binWorking;
    private String lastRoute, query = "";
    private int days, direction;
    private boolean searchOpen, focusSearch;
    private EditText searchInput;
    private ImageButton searchToggle;
    private float threadProgress = 1f;
    private static final int[] DAYS = {0,1,7,30,90,365};
    private static final String[] WINDOWS = {"Any time","Last 24 hours","Last 7 days","Last 30 days","Last 90 days","Last year"};
    private static final String[] DIRECTIONS = {"All messages","Received","Sent"};
    private Page page = Page.MESSAGES;
    private Category filter;
    private Category displayedFilter;
    private int filterMotionDirection;
    private static final Category[] INBOX_FILTERS = {null,Category.PERSONAL,Category.OTP,Category.BANKING,
        Category.TRANSACTIONS,Category.ORDERS,Category.ALERTS,Category.PROMOTIONS,Category.IMPORTANT};
    private static final Category[] PURPOSES={Category.PERSONAL,Category.OTP,Category.BANKING,
        Category.TRANSACTIONS,Category.ORDERS,Category.ALERTS,Category.PROMOTIONS,Category.GENERAL};
    private int correctionVersion;
    private long scrollToMessage = -1;
    private SharedPreferences categoryChoices, archived, archivedMessages;
    // These fields belong to the inbox reader. The cache keys contain digests rather than SMS text.
    private final PredictionCache predictions = new PredictionCache(InboxCategoryCache.LIMIT);
    private boolean predictionsLoaded;
    private int[] savedCategoryTotals;
    private boolean fromArchive;
    private LinearLayout chips;
    private int[] unreadTotals=new int[Category.values().length+1];
    private boolean showedSavedTotals;
    private int countedGeneration=-1;
    private boolean selecting() { return !picked.isEmpty(); }
    private View normalControls;
    private LinearLayout selectionControls;
    private final LinkedHashMap<String,Row> picked = new LinkedHashMap<>();
    private List<Row> scope = Collections.emptyList();
    private View composeButton;
    private boolean chatting, resumed, registered, dark, amoled;
    private boolean thirdPartyPermissionsOpen, systemPermissionsOpen;
    private int fg, muted, surface, accent, tint, tint2, bg;
    private int inboxBackground, inboxAccent, inboxChip, inboxMuted;
    private volatile int revision;
    private final ExecutorService reader = Executors.newSingleThreadExecutor();
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable refresh = this::load;
    private SharedPreferences scheduledPreferences, reminderPreferences;
    private final SharedPreferences.OnSharedPreferenceChangeListener scheduledChanged=(prefs,key) -> {
        if (resumed && page==Page.SCHEDULED) handler.post(() -> { if (resumed && page==Page.SCHEDULED && !isDestroyed()) screen(); });
        else if (resumed && page==Page.MESSAGES && chatting)
            handler.post(() -> { if (resumed && page==Page.MESSAGES && chatting && list!=null && !isDestroyed()) load(); });
    };
    private final SharedPreferences.OnSharedPreferenceChangeListener remindersChanged=(prefs,key) -> {
        if (resumed && page==Page.REMINDERS) handler.post(() -> { if (resumed && page==Page.REMINDERS && !isDestroyed()) screen(); });
    };
    private final SharedPreferences.OnSharedPreferenceChangeListener mailboxChanged = (prefs,key) -> {
        if (prefs==categoryChoices) correctionVersion++;
        if (prefs==categoryChoices || prefs==archived || prefs==archivedMessages) OtpCleanup.invalidate(this);
        // Removal from Bin may mean that the provider row was permanently deleted.
        if (prefs == Mailbox.bin(this) && (key == null || !prefs.contains(key))) invalidateSms();
        else invalidateInbox();
        previewKey = null;
        if (resumed && page==Page.MESSAGES && list!=null
                && !handler.hasCallbacks(refresh)) handler.postDelayed(refresh,120);
    };
    private final ContentObserver observer = new ContentObserver(handler) {
        @Override public void onChange(boolean self) {
            invalidateSms();
            if (resumed) {
                handler.removeCallbacks(refresh);
                handler.postDelayed(refresh, 120);
            }
        }
    };

    @Override public void onCreate(Bundle saved) {
        boolean night = isDarkMode();
        setTheme(night ? (chosenPalette() == AMOLED ? R.style.PrismAmoled : R.style.PrismDark) : R.style.PrismWhite);
        super.onCreate(saved);
        SharedPreferences preferences = getPreferences(MODE_PRIVATE);
        if (!preferences.getBoolean("removedSmsReadHistory", false) && deleteSharedPreferences("sms_read_stats")) {
            preferences.edit().putBoolean("removedSmsReadHistory", true).apply();
        }
        Object retained=getLastNonConfigurationInstance();
        transfer=retained instanceof BackupSession ? (BackupSession)retained : new BackupSession();
        if (retained instanceof SendState) sendState=(SendState)retained;
        sendState.owner=this;
        drafts = new Drafts(this);
        categoryChoices = CategoryRules.preferences(this);
        archived = getSharedPreferences("archived_threads",MODE_PRIVATE);
        archivedMessages = Mailbox.messageArchive(this);
        scheduledPreferences=ScheduledMessages.preferences(this);
        reminderPreferences=SmsReminders.preferences(this);
        archivedMessages.registerOnSharedPreferenceChangeListener(mailboxChanged);
        archived.registerOnSharedPreferenceChangeListener(mailboxChanged);
        categoryChoices.registerOnSharedPreferenceChangeListener(mailboxChanged);
        Mailbox.bin(this).registerOnSharedPreferenceChangeListener(mailboxChanged);
        scheduledPreferences.registerOnSharedPreferenceChangeListener(scheduledChanged);
        reminderPreferences.registerOnSharedPreferenceChangeListener(remindersChanged);
        if (saved == null) handle(getIntent());
        else {
            query = saved.getString("query","");
            searchOpen = saved.getBoolean("searchOpen");
            days = saved.getInt("days"); direction = saved.getInt("direction");
            fromArchive = saved.getBoolean("fromArchive");
            String route = saved.getString("page", "MESSAGES");
            page = "PRIVACY".equals(route) ? Page.PERMISSIONS : Page.valueOf(route);
            thirdPartyPermissionsOpen = saved.getBoolean("thirdPartyPermissionsOpen");
            systemPermissionsOpen = saved.getBoolean("systemPermissionsOpen");
            reviewToken = saved.getString("reviewToken");
            if (page == Page.BIN && retained instanceof String[])
                binSelection = new HashSet<>(Arrays.asList((String[])retained));
            String selected = saved.getString("inboxFilter");
            if (selected != null) filter = Category.valueOf(selected);
            scrollToMessage = saved.getLong("scrollToMessage",-1);
            address = saved.getString("address", "");
            thread = saved.getLong("thread", -1);
            draftSim = saved.getInt("draftSim",SmsLines.AUTO);
            showLinesAfterPermission = saved.getBoolean("showLinesAfterPermission");
            chatting = saved.getBoolean("chat");
            draftKey = saved.getString("draftKey");
            editorGeneration=saved.getLong("editorGeneration");
            if (chatting && draftKey == null) draftKey = Drafts.key(this,thread,address);
            pendingBody = draftKey==null ? "" : drafts.text(draftKey);
        }
        palette();
    }
    @Override public Object onRetainNonConfigurationInstance() {
        if (page == Page.BACKUP || transfer.busy) return transfer;
        if (sendState.active!=null) return sendState;
        // Rotation can preserve even a very large Select all without putting
        // the entire Bin in Android's size-limited saved-state bundle.
        return binSelection == null || binWorking ? null : binSelection.toArray(new String[0]);
    }
    @Override protected void onSaveInstanceState(Bundle b) {
        super.onSaveInstanceState(b);
        b.putBoolean("searchOpen",searchOpen);
        b.putString("query",query.substring(0,Math.min(512,query.length()))); b.putInt("days",days); b.putInt("direction",direction);
        b.putBoolean("fromArchive",fromArchive);
        b.putString("page",page.name());
        b.putBoolean("thirdPartyPermissionsOpen", thirdPartyPermissionsOpen);
        b.putBoolean("systemPermissionsOpen", systemPermissionsOpen);
        if (page == Page.BIN_REVIEW) b.putString("reviewToken",reviewToken);
        if (filter != null) b.putString("inboxFilter",filter.name());
        b.putLong("scrollToMessage",scrollToMessage);
        saveDraft();
        b.putString("address",address);
        b.putLong("thread", thread);
        b.putInt("draftSim",draftSim);
        b.putBoolean("showLinesAfterPermission",showLinesAfterPermission);
        b.putBoolean("chat", chatting);
        b.putString("draftKey",draftKey);
        b.putLong("editorGeneration",editorGeneration);
    }
    @Override protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        endSelection();
        handle(i);
        if (resumed) { screen(); resolvePendingRoute(); }
    }
    private void handle(Intent intent) {
        ChatRoute route=ChatRoute.parse(this,intent);
        // Keep private extras and supplied draft text out of future getIntent() reads.
        setIntent(new Intent(this,Main.class));
        if (route==null) return;
        dismissSensitiveWindows();
        if (page==Page.BACKUP) transfer.background();
        pendingRoute=null;
        if (route.scheduled) {
            saveDraft(); draft=recipient=null; draftKey=null; pendingBody="";
            page=Page.SCHEDULED; chatting=false; thread=-1; address=""; fromArchive=false;
        } else if (route.id>=0) {
            pendingRoute=route;
        } else {
            fromArchive=false; page=Page.MESSAGES; scrollToMessage=-1;
            enterComposer(route.address,-1,route.body);
        }
    }

    private void resolvePendingRoute() {
        ChatRoute route=pendingRoute;
        if (route==null || !NotificationPrivacy.canRead(this)) return;
        reader.execute(() -> {
            Row message=route.resolve(this);
            runOnUiThread(() -> {
                if (isDestroyed() || !resumed || pendingRoute!=route) return;
                pendingRoute=null;
                if (message==null || !NotificationPrivacy.canRead(this)) {
                    toast("This SMS is no longer available."); return;
                }
                fromArchive=false; page=Page.MESSAGES;
                scrollToMessage=route.reminder ? message.messageId : -1;
                open(message.address,message.thread);
            });
        });
    }
    @Override protected void onResume() {
        super.onResume();
        resumed = true;
        if (categoriesAfter == 0) categoriesAfter = SystemClock.uptimeMillis() + STARTUP_CATEGORY_DELAY_MS;
        // Refresh dynamic resources after a trip to Wallpaper & style.
        palette();
        transfer.changed=() -> {
            invalidateSms(); previewKey=null;
            if (page==Page.BACKUP) screen();
            else if (!transfer.busy && page==Page.MESSAGES) load();
        };
        if (!NotificationPrivacy.canRead(this)) {
            dismissSensitiveWindows();
            NotificationPrivacy.accessLost(this);
            endSelection();
            if (transfer.busy) transfer.cancel(); else transfer.clear();
            page=Page.MESSAGES; fromArchive=false;
            swipePreviews.clear();
            invalidateSms();
            homePreview = Collections.emptyList();
            if (list != null) list.setAdapter(null);
            previewKey = null;
            homeScope = null;
            unreadTotals = new int[Category.values().length + 1];
            showedSavedTotals = false;
            reader.execute(() -> {
                InboxPreview.clear(this);
                InboxCategoryCache.clear(this);
                predictions.restore(Collections.emptyMap());
                predictionsLoaded = false;
                savedCategoryTotals = null;
            });
        }
        screen();
        resolvePendingRoute();
        if (!NotificationPrivacy.canRead(this)) return;
        readContacts();
        if (Build.VERSION.SDK_INT<31) refreshWallpaper();
        Mailbox.schedule(this);
        boolean reconcile=NotificationPrivacy.needsRefresh();
        reader.execute(() -> {
            if (reconcile && NotificationPrivacy.canRead(this)) {
                try { ScheduledMessages.rescheduleAll(this); SmsReminders.rescheduleAll(this); }
                catch (RuntimeException error) { android.util.Log.w("PrismSMS","Alarm update deferred"); }
            }
            if (granted(Manifest.permission.READ_SMS)) {
                try { CategoryRules.upgrade(this); }
                catch (RuntimeException unavailable) { android.util.Log.w("PrismSMS","Category update deferred"); }
            }
            try { Mailbox.purge(this); }
            catch (RuntimeException e) { android.util.Log.w("PrismSMS","Bin cleanup deferred",e); }
            try { OtpCleanup.run(this); }
            catch (RuntimeException e) { android.util.Log.w("PrismSMS","OTP cleanup deferred"); }
        });
    }
    @Override protected void onPause() {
        saveDraft();
        resumed = false;
        finishCategorySlide();
        transfer.changed=null;
        revision++;
        handler.removeCallbacks(refresh);
        handler.removeCallbacks(reloadRecipient);
        cancelCategoryWork();
        super.onPause();
    }
    @Override protected void onStop() {
        if (!isChangingConfigurations()) transfer.background();
        super.onStop();
    }
    @Override protected void onDestroy() {
        if (watchingContacts) getContentResolver().unregisterContentObserver(contactsObserver);
        if (registered) getContentResolver().unregisterContentObserver(observer);
        cancelCategoryWork();
        if (backRegistration!=null) { backRegistration.run(); backRegistration=null; }
        dismissSensitiveWindows();
        if (!isChangingConfigurations()) transfer.dispose();
        archived.unregisterOnSharedPreferenceChangeListener(mailboxChanged);
        archivedMessages.unregisterOnSharedPreferenceChangeListener(mailboxChanged);
        categoryChoices.unregisterOnSharedPreferenceChangeListener(mailboxChanged);
        Mailbox.bin(this).unregisterOnSharedPreferenceChangeListener(mailboxChanged);
        scheduledPreferences.unregisterOnSharedPreferenceChangeListener(scheduledChanged);
        reminderPreferences.unregisterOnSharedPreferenceChangeListener(remindersChanged);
        if (sendState.owner==this) sendState.owner=null;
        reader.shutdownNow(); super.onDestroy();
    }

    private static final String[] MODES = {"White","Dark","Auto"};
    private static final int AMOLED = 4;
    private static final String[][] PALETTES = {
        {"Adaptive","Iris","Sea glass","Apricot"},
        {"Adaptive","Dusk","Eucalyptus","Clay","AMOLED"},
        {"Adaptive","Iris / Dusk","Sea glass / Eucalyptus","Apricot / Clay","White / AMOLED"}
    };
    private int mode() { return getPreferences(MODE_PRIVATE).getInt("appearance",2); }
    private int chosenPalette() { return paletteForMode(mode()); }
    private int paletteForMode(int mode) {
        SharedPreferences prefs = getPreferences(MODE_PRIVATE);
        int choice = prefs.getInt("palette_" + mode,0);
        return choice >= 0 && choice < PALETTES[mode].length ? choice : 0;
    }
    private int activePalette() {
        int choice = chosenPalette();
        // The light half of White / AMOLED follows the user's White palette.
        return choice == AMOLED && !dark ? paletteForMode(0) : choice;
    }
    private boolean isDarkMode() {
        int mode = mode();
        return mode == 1 || (mode == 2 && (getResources().getConfiguration().uiMode
            & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES);
    }
    private int wallpaperSeed;
    private void refreshWallpaper() {
        reader.execute(() -> {
            try {
                WallpaperColors colors=WallpaperManager.getInstance(this).getWallpaperColors(WallpaperManager.FLAG_SYSTEM);
                int seed=colors==null ? 0 : colors.getPrimaryColor().toArgb();
                runOnUiThread(() -> {
                    if (!resumed || isDestroyed() || wallpaperSeed==seed) return;
                    wallpaperSeed=seed;
                    if (activePalette()==0 || page==Page.THEME) { palette(); screen(); }
                });
            } catch (RuntimeException unavailable) { /* The built-in palette works without wallpaper access. */ }
        });
    }
    private static int mix(int from,int to,float amount) { return Palette.mix(from,to,amount); }
    private int[] colorsFor(int choice) { return Palette.colors(this,dark,choice,wallpaperSeed); }

    private void palette() {
        dark = isDarkMode();
        int choice = activePalette();
        amoled = choice == AMOLED;
        int[] colors = colorsFor(choice);
        accent = colors[0]; tint = colors[1]; tint2 = colors[2]; surface = colors[3];
        bg = dark ? colors[4] : Color.WHITE;
        fg = amoled ? 0xfff5f5f5 : dark ? mix(0xffeeedf0,accent,.05f) : 0xff242332;
        muted = amoled ? 0xffbcbcbc : dark ? mix(0xffb7b9c0,accent,.1f) : 0xff575564;
        inboxBackground = dark && !amoled ? mix(bg, Color.BLACK, .32f) : bg;
        inboxAccent = dark && !amoled ? vibrantInboxAccent(accent) : accent;
        inboxChip = dark && !amoled ? mix(inboxBackground, inboxAccent, .18f) : surface;
        inboxMuted = dark && !amoled ? mix(muted, Color.WHITE, .16f) : muted;
    }
    private int vibrantInboxAccent(int color) {
        float[] hsv = new float[3];
        Color.colorToHSV(color, hsv);
        if (hsv[1] < .05f) return color; // Preserve a monochrome Android palette.
        hsv[1] = Math.min(.51f, hsv[1] * 1.27f);
        hsv[2] = Math.max(hsv[2], .94f);
        return Color.HSVToColor(hsv);
    }
    private void navigate(Page next) {
        protectExport=true;
        pendingRoute=null;
        endSelection();
        if (page==Page.BACKUP && next!=Page.BACKUP) transfer.background();
        if (next==Page.BIN && page!=Page.BIN) binSelection=null;
        page = next;
        screen();
    }
    private void settingsPage() {

        header.addView(icon(R.drawable.ic_back,"Back",fg,Color.TRANSPARENT,this::onBackPressed));
        String heading;
        switch (page) {
            case THEME: heading="Theme"; break;
            case PERMISSIONS: heading="SMS permissions"; break;
            case ABOUT: heading="About"; break;
            case CHAT: heading="Chat"; break;
            case SWIPES: heading="Swipe actions"; break;
            case BLOCKED: heading="Blocked numbers"; break;
            case BIN: heading="Bin"; break;
            case ARCHIVE: heading="Archive"; break;
            case BACKUP: heading="Backup & restore"; break;
            case OTP_CLEANUP: heading="OTP auto-delete"; break;
            case CATEGORIES: heading="Message categories"; break;
            case SCHEDULED: heading="Scheduled messages"; break;
            case REMINDERS: heading="Reminders"; break;
            default: heading="Settings";
        }
        TextView title = label(heading,28,fg);
        title.setTypeface(null,Typeface.BOLD); pad(title,10,0);
        if (page == Page.BIN) {
            title.setMaxLines(1); title.setEllipsize(TextUtils.TruncateAt.END);
            flex(header,title,true);
            binList = new BinList(title);
            loadBin(null,binList::show);
            return;
        }
        fitBinLabel(title,28); flex(header,title,true);
        ScrollView scroll = new ScrollView(this);
        LinearLayout content = box(false); pad(content,18,16);
        scroll.addView(content); root.addView(scroll);
        if (page == Page.BACKUP) { backupPage(content); return; }
        if (page == Page.SCHEDULED) { scheduledPage(content); return; }
        if (page == Page.REMINDERS) { remindersPage(content); return; }
        if (page == Page.PERMISSIONS) { smsPermissionsPage(content); return; }
        if (page == Page.ABOUT) { aboutPage(content); return; }
        if (page == Page.OTP_CLEANUP) { cleanupPage(content); return; }
        if (page == Page.CATEGORIES) { categorySettings(content); return; }
        if (page == Page.BLOCKED) { blockedPage(content); return; }
        if (page == Page.ARCHIVE) { archivePage(content); return; }
        if (page == Page.CHAT) { chatSettings(content); return; }
        if (page == Page.SWIPES) { swipeSettings(content); return; }
        if (page == Page.SETTINGS) {
            LinearLayout preferences=settingsGroup(content,"Preferences");
            settingsRow(preferences,R.drawable.ic_chat,"Chat","Categories, OTPs and SIM cards",Page.CHAT);
            settingsRow(preferences,R.drawable.ic_palette,"Theme",MODES[mode()] + " · " + PALETTES[mode()][chosenPalette()],Page.THEME);
            LinearLayout inbox=settingsGroup(content,"Inbox");
            settingsRow(inbox,R.drawable.ic_archive,"Archive","Conversations and messages",Page.ARCHIVE);
            settingsRow(inbox,R.drawable.ic_delete,"Bin","Keep for "+Mailbox.PERIODS[Mailbox.period(this)],Page.BIN);
            LinearLayout followups=settingsGroup(content,"Follow up");
            settingsRow(followups,R.drawable.ic_clock,"Scheduled messages",ScheduledMessages.count(this)+" pending",Page.SCHEDULED);
            settingsRow(followups,R.drawable.ic_reminder,"Reminders",SmsReminders.count(this)+" active",Page.REMINDERS);
            LinearLayout privacy=settingsGroup(content,"Privacy & data");
            settingsRow(privacy,R.drawable.ic_privacy,"SMS permissions","Access granted to other apps",Page.PERMISSIONS);
            groupedAction(privacy,R.drawable.ic_privacy,"Notification previews",
                NotificationPrivacy.LABELS[NotificationPrivacy.mode(this)],true,this::notificationOptions);
            groupedAction(privacy,R.drawable.ic_privacy,"Screen privacy",secureScreen() ? "On" : "Off",true,this::screenOptions);
            settingsRow(privacy,R.drawable.ic_block,"Blocked numbers",null,Page.BLOCKED);
            settingsRow(privacy,R.drawable.ic_backup,"Backup & restore",null,Page.BACKUP);
            settingsAction(content,R.drawable.ic_info,"About",null,() -> navigate(Page.ABOUT));
            return;
        }
        section(content,"Appearance");
        for (int i=0; i<MODES.length; i++) {
            final int choice = i;
            option(content,i == 2 ? "Auto · follow device" : MODES[i],i == mode(),null,() -> {
                if (choice == mode()) return;
                getPreferences(MODE_PRIVATE).edit().putInt("appearance",choice).apply();
                recreate();
            });
        }
        section(content,"Color palette");
        TextView explanation=label(Build.VERSION.SDK_INT>=31
            ? "Adaptive follows your Android color palette. Change it in Wallpaper & style."
            : "Adaptive uses your wallpaper colors when available.",14,muted);
        explanation.setTextColor(muted); explanation.setPadding(dp(6),0,dp(6),dp(12)); content.addView(explanation);
        String[] names = PALETTES[mode()];
        for (int i=0; i<names.length; i++) {
            final int choice = i;
            int[] swatch = mode() == 2 && choice == AMOLED
                ? new int[]{Color.WHITE, 0xff8b8b8b, Color.BLACK} : colorsFor(choice);
            option(content,names[i],i == chosenPalette(),swatch,() -> {
                if (choice == chosenPalette()) return;
                boolean changesTheme = amoled != (dark && choice == AMOLED);
                getPreferences(MODE_PRIVATE).edit().putInt("palette_" + mode(),choice).apply();
                if (changesTheme) recreate();
                else { palette(); screen(); }
            });
        }
    }
    private void smsPermissionsPage(LinearLayout content) {
        TextView intro = label("Apps Android lets Prism see with permission to read, receive, or send SMS.", 15, muted);
        intro.setTextColor(muted);
        intro.setLineSpacing(dp(2), 1f);
        intro.setPadding(dp(4), 0, dp(4), dp(16));
        content.addView(intro);
        LinearLayout groups = box(false);
        content.addView(groups);
        TextView loading = label("Checking SMS permissions…", 15, muted);
        pad(loading, 4, 14);
        groups.addView(loading);
        settingsAction(content, R.drawable.ic_privacy, "Android privacy settings", "Review all app permissions",
            () -> openPrivacySettings(null));
        int seq = revision;
        reader.execute(() -> {
            List<SmsPermissions.Grant> apps;
            try {
                apps = SmsPermissions.grants(this);
            } catch (RuntimeException unavailable) {
                runOnUiThread(() -> {
                    if (revision == seq && resumed) loading.setText("Couldn’t check permissions. Review them in Android settings.");
                });
                return;
            }
            List<SmsPermissions.Grant> thirdParty = new ArrayList<>();
            List<SmsPermissions.Grant> system = new ArrayList<>();
            for (SmsPermissions.Grant app : apps) {
                (app.system ? system : thirdParty).add(app);
            }
            runOnUiThread(() -> {
                if (revision != seq || !resumed) return;
                groups.removeAllViews();
                permissionGroup(groups, "Third-party apps", R.drawable.ic_apps, thirdParty, false);
                permissionGroup(groups, "System apps", R.drawable.ic_settings, system, true);
            });
        });
    }

    private void permissionGroup(LinearLayout parent, String title, int glyph,
                                 List<SmsPermissions.Grant> apps, boolean system) {
        LinearLayout card = box(false);
        card.setBackground(shape(surface, 22));
        card.setClipToOutline(true);
        LinearLayout.LayoutParams spacing = new LinearLayout.LayoutParams(-1, -2);
        spacing.bottomMargin = dp(12);
        parent.addView(card, spacing);

        LinearLayout appRows = box(false);
        ImageView chevron = new ImageView(this);
        chevron.setImageResource(R.drawable.ic_expand);
        chevron.setColorFilter(muted);
        chevron.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        String name = title + " (" + apps.size() + ")";
        LinearLayout heading = settingsItem(glyph, name, null, false, null);
        heading.addView(chevron, new LinearLayout.LayoutParams(dp(20), dp(20)));
        card.addView(heading);
        card.addView(appRows);
        if (apps.isEmpty()) {
            TextView emptyGroup = label("No apps with SMS permission in this group.", 14, muted);
            emptyGroup.setTextColor(muted);
            emptyGroup.setPadding(dp(18), 0, dp(18), dp(16));
            appRows.addView(emptyGroup);
        } else {
            for (SmsPermissions.Grant app : apps) {
                groupedAction(appRows, R.drawable.ic_chat, app.name, app.permissions + "\n" + app.id, true,
                    () -> openPrivacySettings(app.id));
            }
        }
        Runnable showState = () -> {
            boolean expanded = system ? systemPermissionsOpen : thirdPartyPermissionsOpen;
            chevron.setRotation(expanded ? 180f : 0f);
            appRows.setVisibility(expanded ? View.VISIBLE : View.GONE);
            String state = expanded ? "Expanded" : "Collapsed";
            if (Build.VERSION.SDK_INT >= 30) heading.setStateDescription(state);
            else heading.setContentDescription(name + ", " + state);
        };
        heading.setOnClickListener(v -> {
            if (system) systemPermissionsOpen = !systemPermissionsOpen;
            else thirdPartyPermissionsOpen = !thirdPartyPermissionsOpen;
            showState.run();
        });
        showState.run();
    }

    private String appVersion() {
        try {
            return getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (PackageManager.NameNotFoundException unavailable) {
            return null;
        }
    }

    private void aboutPage(LinearLayout content) {
        FrameLayout hero = new FrameLayout(this);
        GradientDrawable background = new GradientDrawable(GradientDrawable.Orientation.TL_BR, new int[]{tint, tint2});
        background.setCornerRadius(dp(26));
        hero.setBackground(background);
        hero.setClipToOutline(true);
        content.addView(hero);

        View lineArt = new View(this) {
            private final Paint ink = new Paint(Paint.ANTI_ALIAS_FLAG);
            private final Path curve = new Path();

            @Override protected void onDraw(Canvas canvas) {
                float width = getWidth();
                float height = getHeight();
                ink.setStyle(Paint.Style.STROKE);
                ink.setStrokeWidth(dp(1));
                ink.setColor(accent);
                ink.setAlpha(dark ? 43 : 47);
                for (int i = 0; i < 11; i++) {
                    float gap = i * dp(9);
                    curve.rewind();
                    curve.moveTo(width * .22f + gap, height + dp(8));
                    curve.cubicTo(width * .73f + gap, height * .90f,
                        width * .49f + gap, height * .39f, width + dp(4), height * .19f + gap);
                    canvas.drawPath(curve, ink);
                }
            }
        };
        lineArt.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        hero.addView(lineArt, new FrameLayout.LayoutParams(-1, -1));

        LinearLayout text = box(false);
        text.setGravity(Gravity.START);
        text.setMinimumHeight(dp(230));
        pad(text, 22, 24);
        hero.addView(text, new FrameLayout.LayoutParams(-1, -2));
        text.addView(prismLogo(), new LinearLayout.LayoutParams(dp(54), dp(54)));
        TextView name = label("Prism SMS", 32, fg);
        name.setTypeface(Typeface.DEFAULT_BOLD);
        name.setAccessibilityHeading(true);
        name.setPadding(0, dp(16), 0, dp(4));
        text.addView(name);
        TextView description = label("An Android SMS app with a categorized inbox and on-device backups.", 16, fg);
        description.setPadding(0, 0, 0, dp(24));
        description.setLineSpacing(dp(3), 1f);
        text.addView(description);

        LinearLayout details = settingsGroup(content, "App details");
        String version = appVersion();
        aboutDetail(details, "Version", version == null || version.isEmpty() ? "Unavailable" : "v"+version);
        aboutDetail(details, "Created by", "RTR");
    }

    private void aboutDetail(LinearLayout details, String title, String value) {
        LinearLayout row = box(true);
        row.setGravity(Gravity.CENTER_VERTICAL);
        pad(row, 16, 12);
        row.setMinimumHeight(dp(52));
        TextView name = label(title, 15, muted);
        name.setTextColor(muted);
        flex(row, name, true);
        TextView data = label(value, 16, fg);
        data.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        row.addView(data);
        details.addView(row);
    }

    private void openPrivacySettings(String id) {
        Intent intent=id==null ? new Intent(android.provider.Settings.ACTION_PRIVACY_SETTINGS)
            : new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,Uri.fromParts("package",id,null));
        try { startActivity(intent); }
        catch (ActivityNotFoundException | SecurityException unavailable) {
            try { startActivity(new Intent(android.provider.Settings.ACTION_SETTINGS)); }
            catch (ActivityNotFoundException | SecurityException missing) { toast("Open Settings → Privacy → Permission manager"); }
        }
    }

    private LinearLayout infoPanel(LinearLayout parent,String heading,String detail,boolean warning) {
        LinearLayout panel=box(false); pad(panel,18,16);
        GradientDrawable fill=new GradientDrawable(GradientDrawable.Orientation.TL_BR,new int[]{tint,tint2});
        fill.setCornerRadius(dp(22)); panel.setBackground(fill);
        TextView title=label(heading,17,fg); title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setAccessibilityHeading(true);
        if (warning) title.setTextColor(dangerInk());
        panel.addView(title);
        TextView copy=label(detail,15,fg); copy.setPadding(0,dp(6),0,0);
        copy.setLineSpacing(dp(2),1f); panel.addView(copy);
        LinearLayout.LayoutParams params=new LinearLayout.LayoutParams(-1,-2);
        params.bottomMargin=dp(16); parent.addView(panel,params);
        return panel;
    }

    private void backupPage(LinearLayout content) {
        if (transfer.creating || transfer.locked) { passwordPage(content); return; }
        if (transfer.preview!=null) {
            SmsBackup.Preview preview=transfer.preview;
            LinearLayout card=infoPanel(content,"Review backup",messageCount(preview.count)
                + " · " + fullTime(preview.created),false);
            String note=(transfer.hasProtection() ? "" : "This unencrypted file cannot verify who created the messages. Only restore a file you trust.\n\n")+"Prism adds missing SMS, restores matches from the Bin and skips duplicates. Nothing will be sent.";
            if (OtpCleanup.choice(this)!=0) note+=" OTP auto-delete also applies to restored messages.";
            TextView hint=label(note,15,fg); pad(hint,0,14); card.addView(hint);
            Button confirm=button("Restore messages",() -> transfer.start(this,BackupSession.Action.IMPORT,null));
            confirm.setBackground(buttonSurface(accent,20)); confirm.setTextColor(bg);
            card.addView(confirm);
            Button cancel=button("Cancel",() -> { transfer.clear(); screen(); });
            textAction(cancel,accent); card.addView(cancel);
            return;
        }
        if (transfer.title!=null) {
            LinearLayout card=infoPanel(content,transfer.title,transfer.detail,transfer.error);
            if (transfer.busy) {
                ProgressBar progress=new ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal);
                progress.setIndeterminate(true); progress.setIndeterminateTintList(android.content.res.ColorStateList.valueOf(accent));
                progress.setPadding(0,dp(12),0,0); card.addView(progress);
                card.addView(button("Cancel",transfer::cancel));
                return;
            }
        }
        boolean protect=protectExport;
        Switch protection=new Switch(this);
        protection.setText("Password protection"); protection.setTextSize(16);
        protection.setTextColor(settingsInk()); protection.setTypeface(Typeface.DEFAULT_BOLD);
        protection.setShowText(false); protection.setSwitchPadding(dp(10)); protection.setChecked(protect);
        protection.setThumbTintList(android.content.res.ColorStateList.valueOf(protect ? accent : muted));
        int track=(protect ? accent : muted) & 0x00ffffff;
        protection.setTrackTintList(android.content.res.ColorStateList.valueOf(track | (protect ? 0x88000000 : 0x50000000)));
        protection.setBackground(shape(surface,18)); pad(protection,16,14);
        protection.setOnCheckedChangeListener((toggle,on) -> {
            protectExport=on;
            transfer.clear(); screen();
        });
        LinearLayout.LayoutParams switchParams=new LinearLayout.LayoutParams(-1,-2);
        switchParams.bottomMargin=dp(12); content.addView(protection,switchParams);
        settingsAction(content,R.drawable.ic_backup,"Back up SMS",protect ? "Save an encrypted .prism file" : "Save unencrypted JSON",() -> {
            if (protect) { transfer.clear(); transfer.creating=true; screen(); }
            else {
                AlertDialog warning=new AlertDialog.Builder(this).setTitle("Save without a password?")
                    .setMessage("Anyone with the JSON file can read your SMS, including codes and archived messages. A cloud drive may sync it to other devices.")
                    .setNegativeButton("Cancel",null)
                    .setPositiveButton("Choose location",(d,w) -> pickBackup(true,false)).create();
                showRoundedDialog(warning,true);
            }
        });
        settingsAction(content,R.drawable.ic_restore,"Restore SMS","Choose a .prism or .json file",() -> pickBackup(false,false));
        infoPanel(content,"Before a phone reset",
            "Keep a private copy on another device or drive. A reset erases local downloads. "
            +(protect ? "You’ll need the password on the new phone." : "Anyone with the JSON file can read your messages."),false);
        TextView scope=label("Includes received, sent, failed and archived SMS, stars and individual categories. The Bin, drafts, pending sends and learned rules are excluded.",14,muted);
        scope.setTextColor(muted); pad(scope,6,0); scope.setLineSpacing(dp(2),1f); content.addView(scope);
    }

    private EditText passwordInput(LinearLayout panel,String name) {
        EditText input=new EditText(this);
        input.setHint(name); input.setContentDescription(name);
        input.setTextSize(16); input.setTextColor(fg); input.setHintTextColor(muted);
        input.setSingleLine(true); input.setBackground(shape(bg,16)); pad(input,14,12);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        input.setImeOptions(android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        input.setSaveEnabled(false); input.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        LinearLayout.LayoutParams params=new LinearLayout.LayoutParams(-1,-2);
        params.topMargin=dp(12); panel.addView(input,params);
        return input;
    }

    private void passwordPage(LinearLayout content) {
        boolean create=transfer.creating;
        LinearLayout panel=infoPanel(content,create ? "Protect your backup" : "Unlock backup",create
            ? "Use at least 8 characters. You’ll need this password to restore on any phone. Prism can’t recover it."
            : "Enter the password used when you saved this file.",false);
        EditText password=passwordInput(panel,"Backup password");
        EditText confirm=create ? passwordInput(panel,"Confirm password") : null;
        TextView error=label(transfer.error ? transfer.detail : "",14,dangerInk());
        error.setTextColor(dangerInk());
        error.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        pad(error,0,8); panel.addView(error);
        Button submit=button(create ? "Choose location" : "Unlock",() -> {
            Editable value=password.getText();
            if (value.length()==0 || (create && Character.codePointCount(value,0,value.length())<8)) {
                error.setText(create ? "Use at least 8 characters." : "Enter your password."); return;
            }
            if (create && !TextUtils.equals(value,confirm.getText())) {
                error.setText("Passwords don’t match. Try again."); return;
            }
            char[] secret=new char[value.length()]; value.getChars(0,value.length(),secret,0);
            value.clear();
            if (confirm!=null) confirm.getText().clear();
            if (create) { transfer.prepareSave(secret); pickBackup(true,true); }
            else transfer.unlock(this,secret);
        });
        submit.setBackground(buttonSurface(accent,20)); submit.setTextColor(bg);
        panel.addView(submit);
        Button cancel=button("Cancel",() -> { transfer.clear(); screen(); });
        textAction(cancel,accent); panel.addView(cancel);
    }

    private void pickBackup(boolean save,boolean protect) {
        if (transfer.busy) return;
        protectExport=true;
        if (!Messages.isDefault(this) || !granted(Manifest.permission.READ_SMS)) {
            transfer.clear();
            toast("Set Prism as the default SMS app and allow SMS access first.");
            screen();
            return;
        }
        Intent pick=new Intent(save ? Intent.ACTION_CREATE_DOCUMENT : Intent.ACTION_OPEN_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE).setType(!save ? "*/*" : protect ? "application/octet-stream" : "application/json");
        if (save) {
            String stamp=new java.text.SimpleDateFormat("yyyy-MM-dd-HHmmss",Locale.ROOT).format(new Date());
            pick.putExtra(Intent.EXTRA_TITLE,"Prism-SMS-"+stamp+(protect ? ".prism" : ".json"));
        }
        try { startActivityForResult(pick,!save ? OPEN_BACKUP : protect ? SAVE_PROTECTED : SAVE_BACKUP); }
        catch (ActivityNotFoundException unavailable) { transfer.clear(); screen(); toast("No file picker is available on this phone."); }
    }

    private void cleanupPage(LinearLayout content) {
        LinearLayout header=box(true); header.setGravity(Gravity.CENTER_VERTICAL); pad(header,16,10);
        header.setBackground(new GradientDrawable(GradientDrawable.Orientation.TL_BR,new int[]{tint,tint2}));
        ((GradientDrawable)header.getBackground()).setCornerRadius(dp(22));
        TextView heading=label("Move OTPs to the Bin after",17,fg); heading.setTypeface(Typeface.DEFAULT_BOLD);
        heading.setAccessibilityHeading(true);
        header.addView(heading,new LinearLayout.LayoutParams(0,-2,1f));
        ImageButton info=icon(R.drawable.ic_info,"About OTP auto-delete",accent,surface,this::showOtpCleanupInfo);
        info.setLayoutParams(new LinearLayout.LayoutParams(dp(42),dp(42)));
        header.addView(info);
        LinearLayout.LayoutParams headerParams=new LinearLayout.LayoutParams(-1,-2);
        headerParams.bottomMargin=dp(16); content.addView(header,headerParams);
        int selected=OtpCleanup.choice(this);
        for (int i=0;i<OtpCleanup.LABELS.length;i++) {
            final int choice=i;
            option(content,OtpCleanup.LABELS[i],choice==selected,null,() -> {
                if (choice==selected) return;
                if (choice==0) { OtpCleanup.setChoice(this,0); screen(); return; }
                // RadioButton has already toggled itself. Keep the old choice visible until consent.
                content.removeAllViews(); cleanupPage(content);
                AlertDialog dialog=new AlertDialog.Builder(this)
                    .setTitle("Move older OTPs to the Bin?")
                    .setMessage("Older OTP messages will be moved to the Bin.")
                    .setNegativeButton("Cancel",null)
                    .setPositiveButton("Enable",(d,w) -> {
                        OtpCleanup.setChoice(this,choice); screen();
                        reader.execute(() -> {
                            try {
                                int moved=OtpCleanup.run(this);
                                runOnUiThread(() -> {
                                    if (!isDestroyed() && moved>0) toast("Moved "+messageCount(moved)+" to the Bin");
                                });
                            } catch (RuntimeException unavailable) {
                                runOnUiThread(() -> { if (!isDestroyed()) toast("Cleanup paused. Check SMS access."); });
                            }
                        });
                    }).create();
                showRoundedDialog(dialog,false);
            });
        }
        TextView hint=label("The Bin keeps messages for "+Mailbox.PERIODS[Mailbox.period(this)]+".",14,muted);
        hint.setTextColor(muted); pad(hint,6,10); content.addView(hint);
    }

    private void scheduledPage(LinearLayout content) {
        infoPanel(content,"Send at the right time","Scheduled messages stay on this phone. Android may delay sending when battery restrictions are active.",false);
        List<ScheduledMessages.Item> items=ScheduledMessages.all(this);
        if (items.isEmpty()) { section(content,"No scheduled messages"); return; }
        for (ScheduledMessages.Item item:items) {
            LinearLayout card=box(false);
            card.setBackground(new android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf(dark ? 0x28ffffff : 0x1f000000),
                shape(surface,20),null));
            pad(card,16,12);
            card.setContentDescription("Open scheduled message for " + senderName(item.address));
            card.setOnClickListener(v -> openScheduledChat(item));
            TextView who=label(senderName(item.address),16,fg); who.setTypeface(Typeface.DEFAULT_BOLD); card.addView(who);
            TextView body=label(item.body,14,fg); body.setMaxLines(3); body.setEllipsize(TextUtils.TruncateAt.END); pad(body,0,4); card.addView(body);
            String when=item.review ? "Review before sending" : item.failed ? "Needs attention · send failed" : "Sends "+fullTime(item.at);
            TextView time=label(when,13,item.failed ? dangerInk() : muted); time.setTextColor(item.failed ? dangerInk() : muted); pad(time,0,5); card.addView(time);
            LinearLayout actions=box(true); actions.setGravity(Gravity.CENTER_VERTICAL); pad(actions,0,6);
            addCompactAction(actions,item.failed ? "Retry now" : "Send now",() -> scheduledAction(item,true));
            addCompactAction(actions,"Reschedule",() -> scheduledAction(item,false));
            card.addView(actions);
            Button cancel=button("Cancel scheduled SMS",() -> confirmCancelScheduled(item));
            textAction(cancel,dangerInk());
            LinearLayout.LayoutParams cancelParams=new LinearLayout.LayoutParams(-2,dp(48));
            cancelParams.gravity=Gravity.END;
            card.addView(cancel,cancelParams);
            LinearLayout.LayoutParams params=new LinearLayout.LayoutParams(-1,-2); params.bottomMargin=dp(12); content.addView(card,params);
        }
    }

    private void remindersPage(LinearLayout content) {
        infoPanel(content,"Follow up on important SMS","Reminders are private to this phone. Open a reminder to jump back to its message.",false);
        int seq=revision;
        reader.execute(() -> {
            try {
                List<SmsReminders.Item> items=SmsReminders.all(this);
                handler.post(() -> {
                    if (seq==revision && resumed && NotificationPrivacy.canRead(this)) showReminders(content,items);
                });
            } catch (RuntimeException unavailable) {
                handler.post(() -> { if (seq==revision && resumed) section(content,"Could not load reminders"); });
            }
        });
    }
    private void showReminders(LinearLayout content,List<SmsReminders.Item> items) {
        if (items.isEmpty()) { section(content,"No reminders yet"); return; }
        for (SmsReminders.Item item:items) {
            LinearLayout card=box(false); card.setBackground(shape(surface,20)); pad(card,16,12);
            TextView who=label(senderName(item.address),16,fg); who.setTypeface(Typeface.DEFAULT_BOLD); card.addView(who);
            TextView body=label(item.body,14,fg); body.setMaxLines(3); body.setEllipsize(TextUtils.TruncateAt.END); pad(body,0,4); card.addView(body);
            TextView time=label(item.fired ? "Reminder is due" : "Remind "+fullTime(item.at),13,item.fired ? accent : muted);
            time.setTextColor(item.fired ? accent : muted); pad(time,0,5); card.addView(time);
            card.setOnClickListener(v -> { page=Page.MESSAGES; fromArchive=false; scrollToMessage=item.messageId; open(item.address,item.thread); });
            LinearLayout actions=box(true); actions.setGravity(Gravity.CENTER_VERTICAL); pad(actions,0,6);
            addCompactAction(actions,"Snooze 1 hour",() -> toast(SmsReminders.snooze(this,item.id)
                ? "Reminder snoozed for 1 hour" : "Could not snooze this reminder."));
            addCompactAction(actions,"Cancel",() -> { SmsReminders.cancel(this,item.id); toast("Reminder canceled"); });
            card.addView(actions);
            LinearLayout.LayoutParams params=new LinearLayout.LayoutParams(-1,-2); params.bottomMargin=dp(12); content.addView(card,params);
        }
    }

    private void addCompactAction(LinearLayout parent,String title,Runnable action) {
        Button control=button(title,action); control.setTextSize(13);
        control.setMinHeight(dp(48)); control.setMinimumHeight(dp(48)); pad(control,9,7);
        LinearLayout.LayoutParams params=new LinearLayout.LayoutParams(0,-2,1f); params.setMarginStart(dp(5));
        parent.addView(control,params);
    }

    private void openScheduledChat(ScheduledMessages.Item item) {
        reader.execute(() -> {
            String target=Mailbox.senderKey(this,item.address);
            Set<String> checked=new HashSet<>();
            long found=-1;
            String sender=item.address;
            try (Cursor c=getContentResolver().query(Telephony.Sms.CONTENT_URI,
                    new String[]{"thread_id","address"},null,null,"date DESC")) {
                while (c!=null && c.moveToNext()) {
                    String address=c.getString(1);
                    if (address!=null && checked.add(address) && target.equals(Mailbox.senderKey(this,address))) {
                        found=c.getLong(0); sender=address; break;
                    }
                }
            } catch (RuntimeException unavailable) {
                android.util.Log.w("PrismSMS","Could not resolve scheduled chat thread",unavailable);
            }
            long threadId=found;
            String who=sender;
            runOnUiThread(() -> {
                if (isDestroyed() || page!=Page.SCHEDULED) return;
                page=Page.MESSAGES; fromArchive=false; open(who,threadId);
            });
        });
    }

    private void pickDateTime(String title,long initialAt,java.util.function.LongConsumer picked) {
        Calendar initial=Calendar.getInstance();
        if (initialAt>System.currentTimeMillis()) initial.setTimeInMillis(initialAt);
        int year=initial.get(Calendar.YEAR),month=initial.get(Calendar.MONTH),day=initial.get(Calendar.DAY_OF_MONTH);
        DatePickerDialog date=new DatePickerDialog(this,(view,y,m,d) -> {
            Calendar selected=Calendar.getInstance(); selected.set(y,m,d,initial.get(Calendar.HOUR_OF_DAY),initial.get(Calendar.MINUTE),0);
            TimePickerDialog time=new TimePickerDialog(this,(picker,hour,minute) -> {
                selected.set(Calendar.HOUR_OF_DAY,hour); selected.set(Calendar.MINUTE,minute); selected.set(Calendar.SECOND,0); selected.set(Calendar.MILLISECOND,0);
                long at=selected.getTimeInMillis();
                if (at<System.currentTimeMillis()+30000) { toast("Choose a time at least 30 seconds from now."); return; }
                picked.accept(at);
            },initial.get(Calendar.HOUR_OF_DAY),initial.get(Calendar.MINUTE),android.text.format.DateFormat.is24HourFormat(this));
            time.setTitle("Choose time"); showRoundedDialog(time,false);
        },year,month,day);
        date.setTitle(title); date.getDatePicker().setMinDate(System.currentTimeMillis()-1000);
        showRoundedDialog(date,false);
    }

    private void scheduleDraft() { prepareSend(true); }

    private void prepareSend(boolean scheduled) {
        if (sendState.active!=null || draft==null || !chatting) return;
        saveDraft();
        if (!NotificationReply.canReply(address)) { toast("Enter a valid SMS number."); return; }
        if (draft.getText().toString().trim().isEmpty()) {
            if (scheduled) toast("Write a message to schedule.");
            draft.requestFocus(); return;
        }
        int previous=shownSim;
        refreshSim();
        if (shownSim<0) { simOptions(false); return; }
        if (previous!=shownSim) { toast("Your SMS SIM changed. Check it and try again."); return; }
        Submission request=new Submission(this);
        if (scheduled) pickDateTime("Choose send date",System.currentTimeMillis()+SmsReminders.HOUR,at -> submit(request,at));
        else submit(request,0);
    }

    private void submit(Submission request,long at) {
        if (!resumed || isDestroyed() || sendState.active!=null || !request.matches(this)) {
            toast("The draft changed. Check it and try again."); return;
        }
        SendState state=sendState;
        state.active=request;
        Context app=getApplicationContext();
        outbox.execute(() -> {
            long sent=-1;
            String error=null;
            try {
                if (!ChatRoute.verified(app,request.thread,request.who))
                    error="Check the conversation and SMS access before sending.";
                else if (at==0) sent=Messages.send(app,request.who,request.body,request.sim);
                else ScheduledMessages.add(app,request.who,request.body,at,request.sim);
            } catch (RuntimeException unavailable) {
                error=at==0 ? "Could not send SMS. Check your SIM and permissions."
                    : "Could not schedule this SMS. Check the time, SIM and permissions.";
            }
            long threadId=sent;
            String failure=error;
            handler.post(() -> {
                state.active=null;
                Main owner=state.owner;
                if (failure!=null) { if (owner!=null) owner.toast(failure); return; }
                if (threadId>=0 && request.thread<0 && request.choice!=SmsLines.AUTO)
                    SmsLines.remember(app,threadId,request.choice);
                boolean same=owner!=null && request.matches(owner);
                if (request.body.equals(drafts.text(request.key))
                        && (request.thread>=0 || request.who.equals(drafts.recipient(request.key)))
                        && (same || owner==null || !request.key.equals(owner.draftKey)))
                    drafts.clear(request.key);
                if (owner==null) return;
                owner.invalidateSms(); owner.previewKey=null;
                if (same) {
                    owner.pendingBody=""; owner.draft.setText("");
                    if (threadId>=0 && owner.resumed) {
                        owner.draft=owner.recipient=null;
                        owner.open(request.who,threadId);
                    }
                }
                if (at!=0) owner.toast("Message scheduled");
            });
        });
    }

    private void scheduledAction(ScheduledMessages.Item item,boolean now) {
        Runnable action=() -> {
            if (now) outbox.execute(() -> ScheduledMessages.dispatch(getApplicationContext(),item.id));
            else pickDateTime("Choose send date",item.at,at -> outbox.execute(() -> {
                boolean saved=ScheduledMessages.reschedule(getApplicationContext(),item.id,at);
                handler.post(() -> { if (resumed) toast(saved ? "Message rescheduled" : "Could not reschedule this message."); });
            }));
        };
        if (!item.review) { action.run(); return; }
        AlertDialog dialog=new AlertDialog.Builder(this).setTitle(now ? "Send this SMS now?" : "Schedule this SMS again?")
            .setMessage("Check whether this message was already sent before continuing.\n\nTo "+item.address+"\n"+item.body)
            .setNegativeButton("Cancel",null)
            .setPositiveButton(now ? "Send" : "Choose time",(d,w) -> action.run()).create();
        showRoundedDialog(dialog,false);
    }

    private void remind(Row row) { ReminderPicker.open(this,row); }

    private void chatSettings(LinearLayout content) {
        LinearLayout inbox=settingsGroup(content,"Inbox");
        settingsRow(inbox,R.drawable.ic_label,"Message categories","On-device learning",Page.CATEGORIES);
        settingsRow(inbox,R.drawable.ic_otp_cleanup,"OTP auto-delete",OtpCleanup.LABELS[OtpCleanup.choice(this)],Page.OTP_CLEANUP);
        groupedAction(inbox,R.drawable.ic_read_all,"Mark all as read","Across all inbox categories",false,this::confirmReadAll);
        settingsAction(content,R.drawable.ic_swipe,"Swipe actions","Gestures for individual messages",() -> navigate(Page.SWIPES));
        section(content,"Default SIM for SMS");
        int choice = SmsLines.appDefault(this);
        if (!SmsLines.permitted(this)) {
            settingsActionRow(content,"SIM cards","Allow Phone access to select a SIM for Prism.",
                null,"Allow",this::requestSimAccess);
            if (choice != SmsLines.AUTO)
                simSetting(content,"Use Android default","Clear Prism’s saved SIM",SmsLines.AUTO,false);
            return;
        }
        List<SmsLines.Line> available = SmsLines.active(this,true);
        TextView hint = label("A SIM you choose in a conversation takes priority.",14,fg);
        hint.setLineSpacing(dp(2),1f); pad(hint,4,6); content.addView(hint);
        if (available.isEmpty() || (choice != SmsLines.AUTO && SmsLines.find(available,choice) == null)) {
            TextView warning = label(available.isEmpty() ? "No active SIM found."
                : "Your saved SIM is unavailable. Choose another SIM to send messages.",15,fg);
            pad(warning,4,8); content.addView(warning);
        }
        for (SmsLines.Line line : available)
            simSetting(content,line.title(),line.number,line.id,line.id == choice);
        SmsLines.Line system = SmsLines.find(available,SmsLines.systemDefault());
        simSetting(content,"Use Android default",system != null ? system.title()
            : available.size() == 1 ? available.get(0).title() : "No default set on this phone",
            SmsLines.AUTO,choice == SmsLines.AUTO);
    }

    private enum SwipeAction {
        BIN("Move to Bin", R.drawable.ic_delete),
        ARCHIVE("Archive", R.drawable.ic_archive),
        OFF("Off", R.drawable.ic_block);

        final String label;
        final int icon;
        SwipeAction(String label, int icon) {
            this.label = label;
            this.icon = icon;
        }
    }

    private void showOtpCleanupInfo() {
        String detail="Prism periodically moves recognized incoming OTPs older than the selected period to the Bin.\n\n"
            +"OTP messages are not automatically moved to the Bin if they are:\n"
            +"• starred\n• archived\n• manually recategorized as non-OTPs\n• restored from the Bin.";
        AlertDialog dialog=new AlertDialog.Builder(this).setTitle("About OTP auto-delete")
            .setMessage(detail).setPositiveButton("Got it",null).create();
        showRoundedDialog(dialog,false);
    }

    private SwipeAction messageSwipeAction(boolean left) {
        String fallback = left ? SwipeAction.BIN.name() : SwipeAction.ARCHIVE.name();
        String saved = getPreferences(MODE_PRIVATE).getString(left ? "swipe_left" : "swipe_right", fallback);
        try { return SwipeAction.valueOf(saved); }
        catch (IllegalArgumentException unavailable) { return SwipeAction.valueOf(fallback); }
    }

    private void swipeSettings(LinearLayout content) {
        TextView hint = label("Swipe an individual message inside a conversation.",15,muted);
        hint.setTextColor(muted); hint.setPadding(dp(5),0,dp(5),dp(12)); content.addView(hint);
        LinearLayout actions = settingsGroup(content,"Messages");
        for (boolean left : new boolean[]{true,false}) {
            String title = left ? "Swipe left" : "Swipe right";
            SwipeAction current = messageSwipeAction(left);
            groupedAction(actions,left ? R.drawable.ic_back : R.drawable.ic_arrow_right,title,current.label,true,() -> {
                SwipeAction[] choices = SwipeAction.values();
                String[] names = Arrays.stream(choices).map(action -> action.label).toArray(String[]::new);
                AlertDialog dialog = new AlertDialog.Builder(this).setTitle(title)
                    .setSingleChoiceItems(names,current.ordinal(),(picker, index) -> {
                        getPreferences(MODE_PRIVATE).edit().putString(left ? "swipe_left" : "swipe_right",
                            choices[index].name()).apply();
                        picker.dismiss();
                        screen();
                    })
                    .setNegativeButton("Cancel",null).create();
                showRoundedDialog(dialog,false);
            });
        }
    }

    private void confirmReadAll() {
        confirmRead(null);
    }
    private void confirmRead(Category category) {
        if (markingInbox || readPrompt!=null) return;
        markingInbox=true;
        final LinearLayout current=root;
        final int decisions=correctionVersion;
        reader.execute(() -> {
            UnreadInbox pending;
            try {
                CategoryRules rules=category==null ? null : new CategoryRules(categoryChoices);
                pending=UnreadInbox.capture(this,category==null ? null :
                    row -> inCategory(row,category,rules,decisions,0));
            }
            catch (RuntimeException unavailable) {
                runOnUiThread(() -> {
                    markingInbox=false;
                    if (resumed && root==current) toast("Couldn’t check unread SMS. Check Prism’s SMS access.");
                });
                return;
            }
            runOnUiThread(() -> {
                markingInbox=false;
                if (!resumed || isFinishing() || root!=current) return;
                String group=category==null ? "your inbox" : category.label;
                if (pending.size()==0) { toast("No unread messages in "+group); return; }
                String text=category==null
                    ? "This will mark "+messageCount(pending.size())+" as read across all inbox categories and clear their notifications. Archive and Bin stay unchanged."
                    : "Mark "+messageCount(pending.size())+" in "+group+" as read and clear their notifications? They’ll also show as read in other categories.";
                AlertDialog dialog=new AlertDialog.Builder(this)
                    .setTitle(category==null ? "Mark all as read?" : "Mark "+group+" as read?")
                    .setMessage(text)
                    .setNegativeButton("Cancel",null)
                    .setPositiveButton("Mark as read",(d,w) -> markInboxRead(pending)).create();
                readPrompt=dialog;
                dialog.setOnDismissListener(d -> readPrompt=null);
                showRoundedDialog(dialog,false);
            });
        });
    }

    private void markInboxRead(UnreadInbox pending) {
        if (markingInbox) return;
        markingInbox=true;
        reader.execute(() -> {
            int result;
            try { result=pending.markRead(this); }
            catch (RuntimeException failure) { result=-1; }
            int count=result;
            runOnUiThread(() -> {
                markingInbox=false;
                invalidateSms(); previewKey=null;
                if (!resumed || isDestroyed()) return;
                if (page==Page.MESSAGES) load();
                if (count<0) toast("Couldn’t mark every message as read. Check SMS access and try again.");
                else toast(count==0 ? "No unread messages left to update" : "Marked "+messageCount(count)+" as read");
            });
        });
    }

    private void simSetting(LinearLayout content,String title,String detail,int id,boolean selected) {
        LinearLayout item = box(true); item.setGravity(Gravity.CENTER_VERTICAL);
        GradientDrawable fill = shape(selected ? tint : surface,18);
        if (selected && !dark) fill.setStroke(dp(2),accent);
        item.setBackground(new android.graphics.drawable.RippleDrawable(
            android.content.res.ColorStateList.valueOf(0x30888888),fill,null));
        pad(item,14,12); item.setMinimumHeight(dp(76));
        ImageView icon = new ImageView(this);
        icon.setImageResource(id == SmsLines.AUTO ? R.drawable.ic_settings : R.drawable.ic_sim);
        icon.setColorFilter(settingsInk()); icon.setBackground(shape(selected ? surface : tint,12)); pad(icon,7,7);
        item.addView(icon,new LinearLayout.LayoutParams(dp(36),dp(36)));
        LinearLayout labels = box(false); labels.setPaddingRelative(dp(12),0,dp(8),0); flex(item,labels,true);
        TextView name = label(title,16,fg); name.setTypeface(Typeface.DEFAULT_BOLD);
        labels.addView(name);
        if (!detail.isEmpty()) labels.addView(label(detail,14,fg));
        RadioButton radio = new RadioButton(this);
        radio.setButtonTintList(android.content.res.ColorStateList.valueOf(selected ? accent : muted));
        radio.setChecked(selected); radio.setClickable(false); radio.setFocusable(false);
        radio.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        item.addView(radio);
        item.setSelected(selected); item.setFocusable(true);
        item.setContentDescription(title + (detail.isEmpty() ? "" : ", " + detail));
        item.setOnClickListener(v -> {
            if (selected) return;
            if (id != SmsLines.AUTO && SmsLines.find(SmsLines.active(this,false),id) == null)
                toast("That SIM is no longer available.");
            else SmsLines.setAppDefault(this,id);
            content.removeAllViews(); chatSettings(content);
        });
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1,-2);
        params.topMargin = dp(12); content.addView(item,params);
    }
    private int settingsInk() { return dark ? fg : Color.BLACK; }
    private LinearLayout settingsGroup(LinearLayout content,String name) {
        TextView title=label(name,15,settingsInk());
        title.setTypeface(Typeface.DEFAULT_BOLD); title.setAccessibilityHeading(true);
        title.setPaddingRelative(dp(5),content.getChildCount()==0 ? 0 : dp(12),dp(5),dp(9));
        content.addView(title);
        LinearLayout group=box(false);
        group.setBackground(shape(surface,22)); group.setClipToOutline(true);
        LinearLayout.LayoutParams params=new LinearLayout.LayoutParams(-1,-2);
        params.bottomMargin=dp(9); content.addView(group,params);
        return group;
    }
    private void settingsRow(LinearLayout parent,int glyph,String name,String value,Page destination) {
        groupedAction(parent,glyph,name,value,true,() -> navigate(destination));
    }
    private void groupedAction(LinearLayout group,int glyph,String name,String value,boolean arrow,Runnable action) {
        if (group.getChildCount()>0) {
            View divider=new View(this); divider.setBackgroundColor(dark ? 0x18ffffff : 0x20000000);
            LinearLayout.LayoutParams line=new LinearLayout.LayoutParams(-1,dp(1));
            line.setMarginStart(dp(72)); line.setMarginEnd(dp(16)); group.addView(divider,line);
        }
        group.addView(settingsItem(glyph,name,value,arrow,action));
    }
    private void settingsAction(LinearLayout parent,int glyph,String name,String value,Runnable action) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1,-2);
        params.bottomMargin = dp(12); parent.addView(settingsItem(glyph,name,value,true,action),params);
    }
    private LinearLayout settingsItem(int glyph,String name,String value,boolean arrow,Runnable action) {
        LinearLayout row = box(true); row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(72)); pad(row,16,10);
        row.setBackground(new android.graphics.drawable.RippleDrawable(
            android.content.res.ColorStateList.valueOf(0x30888888),shape(surface,18),null));
        ImageView symbol = new ImageView(this); symbol.setImageResource(glyph);
        symbol.setColorFilter(settingsInk()); symbol.setBackground(shape(tint,12)); pad(symbol,8,8);
        row.addView(symbol,new LinearLayout.LayoutParams(dp(40),dp(40)));
        LinearLayout labels = box(false); labels.setPaddingRelative(dp(16),0,dp(8),0);
        TextView title = label(name,17,settingsInk()); title.setTypeface(Typeface.DEFAULT,Typeface.BOLD);
        labels.addView(title);
        if (value != null) labels.addView(label(value,14,settingsInk()));
        flex(row,labels,true);
        if (arrow) row.addView(label("›",24,settingsInk()));
        if (action != null) row.setOnClickListener(v -> action.run());
        row.setFocusable(true);
        row.setContentDescription(value == null ? name : name + ", " + value);
        return row;
    }
    private void section(LinearLayout parent,String name) {
        TextView heading = label(name,17,fg);
        heading.setTypeface(null,Typeface.BOLD); pad(heading,4,12);
        heading.setAccessibilityHeading(true);
        parent.addView(heading);
    }
    private void option(LinearLayout parent,String name,boolean checked,int[] colors,Runnable select) {
        LinearLayout row = box(true); row.setGravity(Gravity.CENTER_VERTICAL); pad(row,10,2);
        row.setBackground(shape(checked ? tint : surface,16));
        RadioButton radio = new RadioButton(this);
        radio.setText(name); radio.setTextSize(16); radio.setMinHeight(dp(48));
        radio.setTextColor(settingsInk()); radio.setChecked(checked);
        radio.setButtonTintList(android.content.res.ColorStateList.valueOf(checked ? fg : muted));
        radio.setOnClickListener(v -> select.run()); flex(row,radio,true);
        if (colors != null) {
            GradientDrawable sample = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{colors[0],colors[1],colors[2]});
            sample.setCornerRadius(dp(12));
            View swatch = new View(this); swatch.setBackground(sample);
            row.addView(swatch,new LinearLayout.LayoutParams(dp(56),dp(24)));
        }
        row.setOnClickListener(v -> radio.performClick());
        row.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1,-2);
        params.bottomMargin = dp(5); parent.addView(row,params);
    }

    private ImageButton icon(int drawable,String name,int ink,int fill,Runnable action) {
        ImageButton control = new ImageButton(this);
        control.setImageResource(drawable);
        control.setColorFilter(ink);
        control.setBackground(new android.graphics.drawable.RippleDrawable(
            android.content.res.ColorStateList.valueOf(0x30888888),shape(fill,24),shape(0xffffffff,24)));
        control.setStateListAnimator(null);
        control.setContentDescription(name);
        control.setTooltipText(name);
        control.setScaleType(ImageView.ScaleType.CENTER);
        LinearLayout.LayoutParams spacing = new LinearLayout.LayoutParams(dp(48),dp(48));
        spacing.setMarginStart(dp(8)); control.setLayoutParams(spacing);
        control.setOnClickListener(v -> action.run());
        return control;
    }

    private static final int[] LIGHT_TAGS = {0xffe5dbfa,0xffd1ebe2,0xffffdfc6,0xffcfe5fa,0xfff7d8e5,0xffe5e9bd};
    private static final int[] DARK_TAGS = {0xff514565,0xff30554c,0xff654a3f,0xff354f68,0xff604152,0xff4b533a};
    private static final int[] INBOX_TAGS = {0xff58417d,0xff21594a,0xff6e4532,0xff2d5178,0xff723a55,0xff4e5c31};

    private ImageView prismLogo() {
        ImageView logo = new ImageView(this);
        logo.setImageResource(R.mipmap.launcher);
        logo.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        return logo;
    }

    private String senderName(String number) {
        String name = people.name(number); return name == null ? number : name;
    }

    private View avatar(String sender,int size) {
        String badge = People.initial(sender,people.name(sender));
        View mark;
        if (badge.isEmpty()) {
            ImageView person = new ImageView(this); person.setImageResource(R.drawable.ic_person);
            person.setColorFilter(fg); pad(person,size/4,size/4); mark = person;
        } else {
            TextView initial = label(badge,size >= 44 ? 18 : 15,fg);
            initial.setGravity(Gravity.CENTER); initial.setTypeface(Typeface.create("sans-serif-medium",Typeface.NORMAL));
            mark = initial;
        }
        int[] colors = dark ? (size == 46 ? INBOX_TAGS : DARK_TAGS) : LIGHT_TAGS;
        int tag=colors[Math.floorMod(Objects.hashCode(sender),colors.length)];
        if (activePalette()==0) tag=mix(tag,tint,dark ? (size == 46 ? .12f : .28f) : .17f);
        mark.setBackground(shape(tag,size));
        mark.setLayoutParams(new LinearLayout.LayoutParams(dp(size),dp(size)));
        mark.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        return mark;
    }

    private void readContacts() {
        if (!granted(Manifest.permission.READ_CONTACTS)) {
            contactsGeneration++; contactsDirty=true; people=new People();
            if (watchingContacts) { getContentResolver().unregisterContentObserver(contactsObserver); watchingContacts=false; }
            return;
        }
        if (!contactsDirty && watchingContacts) return;
        int generation=++contactsGeneration;
        contactsDirty=false;
        if (resumed && !watchingContacts) {
            getContentResolver().registerContentObserver(android.provider.ContactsContract.Contacts.CONTENT_URI,true,contactsObserver);
            watchingContacts = true;
        }
        reader.execute(() -> {
            People updated = People.read(this);
            runOnUiThread(() -> {
                if (generation != contactsGeneration || isDestroyed()) return;
                people = updated;
                if (conversationTitle != null) conversationTitle.setText(senderName(address));
                if (recipient instanceof AutoCompleteTextView) wireSuggestions((AutoCompleteTextView)recipient);
                if (list != null && list.getAdapter() instanceof BaseAdapter)
                    ((BaseAdapter)list.getAdapter()).notifyDataSetChanged();
            });
        });
    }

    private void askContacts() {
        requestPermissions(new String[]{Manifest.permission.READ_CONTACTS},3);
    }

    private void wireSuggestions(AutoCompleteTextView input) {
        input.setAdapter(new ArrayAdapter<People.Entry>(this,android.R.layout.simple_dropdown_item_1line,people.entries));
        input.setThreshold(1);
    }

    private void recipientBar() {
        LinearLayout wrap = box(false); pad(wrap,14,7); root.addView(wrap);
        LinearLayout field = box(true); field.setGravity(Gravity.CENTER_VERTICAL); pad(field,12,4);
        field.setBackground(shape(surface,26)); wrap.addView(field);
        TextView to = label("To",15,accent); pad(to,4,0); field.addView(to);
        AutoCompleteTextView input = new AutoCompleteTextView(this) {
            @Override protected CharSequence convertSelectionToString(Object item) {
                return item instanceof People.Entry ? ((People.Entry)item).number : super.convertSelectionToString(item);
            }
        };
        recipient=input; input.setSingleLine(); input.setTextSize(16);
        input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(128)});
        input.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        input.setTextColor(fg); input.setHintTextColor(muted); input.setBackgroundColor(Color.TRANSPARENT);
        input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(128)});
        input.setHint("Name or phone number"); pad(input,8,8); input.setMinHeight(dp(48)); input.setText(address);
        input.setDropDownBackgroundDrawable(shape(surface,16)); flex(field,input,true);
        wireSuggestions(input);
        input.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s,int start,int count,int after) {}
            public void onTextChanged(CharSequence s,int start,int before,int count) {}
            public void afterTextChanged(Editable text) {
                if (recipient!=input || !chatting || thread>=0) return;
                revision++; editorGeneration++;
                address=text.toString().trim();
                endSelection(); scopeReady=false; scope=Collections.emptyList();
                if (list!=null) list.setAdapter(null);
                handler.removeCallbacks(reloadRecipient);
                if (NotificationReply.canReply(address)) handler.postDelayed(reloadRecipient,240);
            }
        });
        field.addView(icon(R.drawable.ic_person,"Find a contact",accent,tint,() -> {
            if (!granted(Manifest.permission.READ_CONTACTS)) { askContacts(); return; }
            input.requestFocus(); input.showDropDown();
        }));
    }

    private int dp(int n) { return Math.round(n * getResources().getDisplayMetrics().density); }
    private void pad(View v,int x,int y) { v.setPadding(dp(x),dp(y),dp(x),dp(y)); }
    private LinearLayout box(boolean horizontal) {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(horizontal ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        return l;
    }
    private TextView label(String s,int size,int color) {
        TextView v = new TextView(this); v.setText(s); v.setTextSize(size); v.setTextColor(page == Page.MESSAGES ? color : settingsInk()); return v;
    }
    private GradientDrawable shape(int color,int radius) {
        GradientDrawable g = new GradientDrawable(); g.setColor(color); g.setCornerRadius(dp(radius)); return g;
    }
    private android.graphics.drawable.Drawable buttonSurface(int color,int radius) {
        GradientDrawable fill=new GradientDrawable(GradientDrawable.Orientation.TL_BR,
            new int[]{mix(color,Color.BLACK,dark ? .025f : .035f),
                mix(color,Color.BLACK,dark ? .105f : .09f)});
        fill.setCornerRadius(dp(radius));
        return new android.graphics.drawable.RippleDrawable(
            android.content.res.ColorStateList.valueOf(dark ? 0x28ffffff : 0x1f000000),fill,null);
    }
    private android.graphics.drawable.Drawable textActionSurface() {
        return new android.graphics.drawable.RippleDrawable(
            android.content.res.ColorStateList.valueOf(dark ? 0x25ffffff : 0x1a000000),
            shape(Color.TRANSPARENT,16),null);
    }
    private void textAction(Button button,int ink) {
        button.setBackgroundTintList(null);
        button.setBackground(textActionSurface());
        button.setTextColor(ink);
        button.setStateListAnimator(null);
        button.setElevation(0f);
    }
    private Button button(String s, Runnable action) {
        Button b = new Button(this); b.setText(s); b.setAllCaps(false); b.setTextColor(page != Page.MESSAGES ? settingsInk() : dark ? fg : accent);
        b.setTypeface(Typeface.create("sans-serif-medium",Typeface.NORMAL));
        b.setTextSize(14); b.setIncludeFontPadding(true); b.setGravity(Gravity.CENTER);
        b.setSingleLine(true); b.setEllipsize(TextUtils.TruncateAt.END);
        b.setBackgroundTintList(null); b.setBackground(buttonSurface(tint,18));
        b.setStateListAnimator(null); b.setElevation(0f);
        pad(b,14,8); b.setMinHeight(dp(48)); b.setMinimumHeight(dp(48));
        b.setOnClickListener(v -> action.run()); return b;
    }
    private void flex(LinearLayout parent, View child, boolean horizontal) {
        parent.addView(child,new LinearLayout.LayoutParams(horizontal ? 0 : -1, horizontal ? -2 : 0,1));
    }
    private void screen() {
        handler.removeCallbacks(reloadRecipient);
        if (page!=Page.MESSAGES && !NotificationPrivacy.canRead(this)) page=Page.MESSAGES;
        updateScreenPrivacy();
        cancelMessageSwipe();
        finishCategorySlide();
        filterMotionDirection=0;
        if (readPrompt!=null) readPrompt.dismiss();
        chips=null;
        syncBack();
        saveDraft();
        rememberHome();
        showingDiskPreview = false;
        cancelCategoryWork();
        revision++;
        binList = null;
        if (page != Page.BIN) binSelection = null;
        scopeReady = false; scope = Collections.emptyList(); conversationTitle = null;
        draft = null; recipient = null; list = null; messagePane = messageContent = null;
        composeButton = null; normalControls = null; selectionControls = null;
        simChip = null; sendButton = null;
        boolean isInbox = page == Page.MESSAGES && !chatting;
        int canvasColor = isInbox ? inboxBackground : bg;
        root = box(false); root.setBackgroundColor(canvasColor);
        getWindow().getDecorView().setSystemUiVisibility(dark ? 0 : View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
        getWindow().setStatusBarColor(canvasColor); getWindow().setNavigationBarColor(canvasColor);
        getWindow().setNavigationBarContrastEnforced(!amoled);
        if (Build.VERSION.SDK_INT >= 35) root.setOnApplyWindowInsetsListener((v,i) -> {
            InsetsCompat.apply(v, i); return i;
        });
        root.setForceDarkAllowed(false);
        setContentView(root);
        String route = page == Page.MESSAGES && chatting ? "chat/" + thread : page.name();
        if (!route.equals(lastRoute) && android.animation.ValueAnimator.areAnimatorsEnabled()) {
            root.setAlpha(0.55f); root.setTranslationY(dp(lastRoute == null ? 10 : 6));
            root.animate().alpha(1f).translationY(0f).setDuration(getResources().getInteger(R.integer.transition_ms))
                .setInterpolator(new android.view.animation.DecelerateInterpolator()).start();
        }
        lastRoute = route;
        searchToggle = null; searchInput = null;
        header = new LinearLayout(this) {
            private final Paint pen = new Paint(Paint.ANTI_ALIAS_FLAG);
            private final Path wire = new Path();
            @Override protected void dispatchDraw(Canvas canvas) {
                super.dispatchDraw(canvas);
                if (!searchOpen || searchToggle == null || selecting()) return;
                float x = searchToggle.getX() + searchToggle.getWidth()/2f;
                float y = searchToggle.getBottom()-dp(1), bottom = getHeight();
                pen.setStyle(Paint.Style.STROKE); pen.setStrokeWidth(dp(1)); pen.setColor(accent);
                pen.setStrokeCap(Paint.Cap.ROUND);
                canvas.save(); canvas.clipRect(0,y,getWidth(),y+(bottom-y)*threadProgress+1);
                int side = getLayoutDirection()==View.LAYOUT_DIRECTION_RTL ? -1 : 1;
                for (int i=0;i<2;i++) {
                    float start = x + side*dp(i==0 ? -5 : 5), end = start - side*dp(i==0 ? 25 : 12);
                    wire.reset(); wire.moveTo(start,y); wire.cubicTo(start,bottom-dp(6),end,y+dp(6),end,bottom);
                    canvas.drawPath(wire,pen);
                }
                canvas.restore();
            }
        };
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL); pad(header,16,18);
        header.setBackgroundColor(canvasColor);
        if (isInbox) {
            header.addView(prismLogo(),new LinearLayout.LayoutParams(dp(46),dp(46)));
        }
        if (page == Page.MESSAGES && chatting) installControls(header,true);
        else root.addView(header);
        if (page == Page.BIN_REVIEW) { binReview(); return; }
        if (page != Page.MESSAGES) { settingsPage(); return; }
        boolean roleHeld = Messages.isDefault(this);
        ArrayList<String> missing = missingSmsPermissions();
        boolean ready = roleHeld && missing.isEmpty();
        if (ready && chatting) {
            header.addView(icon(R.drawable.ic_back,"Back to messages",fg,Color.TRANSPARENT,this::inbox));
            if (thread >= 0) header.addView(avatar(address,36));
        }
        TextView title = label(ready && chatting ? (thread < 0 ? "New message" : senderName(address)) : "Messages",chatting ? 20 : 30,fg);
        if (chatting && ready && thread >= 0) conversationTitle = title;
        title.setLetterSpacing(-0.025f); title.setSingleLine(); title.setEllipsize(TextUtils.TruncateAt.END);
        if (!chatting) {
            title.setHorizontallyScrolling(false);
            title.setAutoSizeTextTypeUniformWithConfiguration(16,30,1,android.util.TypedValue.COMPLEX_UNIT_SP);
        }
        title.setTypeface(null,Typeface.BOLD); pad(title,8,0); flex(header,title,true);
        if (!ready) {
            LinearLayout prompt = box(false); pad(prompt,24,32); root.addView(prompt);
            boolean settings = roleHeld && needsSettings(missing);
            String titleText = roleHeld ? "Allow SMS access" : "Choose default SMS app";
            prompt.addView(label(titleText,23,fg));
            String detail = "Choose Prism as your default SMS app on this phone.";
            if (roleHeld) {
                ArrayList<String> actions = new ArrayList<>();
                if (missing.contains(Manifest.permission.READ_SMS)) actions.add("read");
                if (missing.contains(Manifest.permission.SEND_SMS)) actions.add("send");
                if (missing.contains(Manifest.permission.RECEIVE_SMS)) actions.add("receive");
                detail = "Prism is your default SMS app. Permission still needed to " + TextUtils.join(", ", actions) + " SMS.";
                if (settings) detail += " In app settings, open Permissions and allow SMS.";
            }
            TextView help = label(detail,16,muted);
            pad(help,0,12); prompt.addView(help);
            if (settings) {
                prompt.addView(button("Open app settings", () -> startActivity(new Intent(
                    android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package",getPackageName(),null)))));
            } else {
                prompt.addView(button(titleText,this::setup));
            }
            return;
        }
        if (!registered) { getContentResolver().registerContentObserver(Telephony.Sms.CONTENT_URI,true,observer); registered = true; }
        if (!chatting) {
            drafts.indexReplies();
            searchToggle = icon(searchOpen ? R.drawable.ic_close_orbit : R.drawable.ic_orbit,
                searchOpen ? "Close search" : "Search messages",dark ? Color.BLACK : Color.WHITE,inboxAccent,this::toggleSearch);
            header.addView(searchToggle);
        }
        if (chatting && thread >= 0) {
            ImageButton actions = icon(R.drawable.ic_more,"Conversation actions",fg,surface,() -> {});
            actions.setOnClickListener(v -> senderMenu(actions)); header.addView(actions);
        } else if (!chatting) header.addView(icon(R.drawable.ic_settings,"Settings",inboxAccent,inboxChip,() -> navigate(Page.SETTINGS)));
        if (!chatting) {
            if (searchOpen) addSearchBar(); else addFilters();
        }
        if (chatting && thread < 0) recipientBar();
        FrameLayout center = new FrameLayout(this); flex(root,center,false);
        messagePane = center;
        messageContent = createMessageContent(chatting,true);
        center.addView(messageContent,new FrameLayout.LayoutParams(-1,-1));
        if (!chatting) displayedFilter=filter;
        if (!chatting) {
            ImageButton compose = icon(R.drawable.ic_compose,"New message",dark ? Color.BLACK : Color.WHITE,inboxAccent,() -> open("",-1));
            FrameLayout.LayoutParams corner = new FrameLayout.LayoutParams(dp(56),dp(56),Gravity.BOTTOM | Gravity.END);
            corner.setMarginEnd(dp(18)); corner.bottomMargin = dp(16);
            composeButton = compose; compose.setVisibility(!selecting() ? View.VISIBLE : View.GONE);
            compose.setElevation(dp(3)); center.addView(compose,corner);
        }
        if (chatting) {
            if (thread>=0 && !NotificationReply.canReply(address)) replyUnavailable();
            else composer();
        }
        updateControls();
        boolean reused = false;
        if (!chatting && Objects.equals(previewKey,homeKey()) && !homePreview.isEmpty()) {
            list.setAdapter(new MessageAdapter(false,previewKey,homePreview));
            list.setSelectionFromTop(previewFirst,previewOffset);
            if (homeFresh && homeScope != null && days == 0 && (chips==null || countedGeneration==inboxGeneration)) {
                scope = homeScope; scopeReady = true; reused = true;
            }
        }
        if (!reused) load();
        if (!granted(Manifest.permission.READ_CONTACTS) && !getPreferences(MODE_PRIVATE).getBoolean("contactsOffered",false)) {
            getPreferences(MODE_PRIVATE).edit().putBoolean("contactsOffered",true).apply();
            root.post(() -> { if (resumed && !isFinishing() && !isDestroyed()) askContacts(); });
        }
    }
    private FrameLayout createMessageContent(boolean chat,boolean active) {
        FrameLayout content = new FrameLayout(this);
        ListView pageList = new ListView(this); pageList.setDivider(null); pageList.setItemsCanFocus(chat);
        pageList.setClipToPadding(false);
        pageList.setPadding(0,dp(8),0,dp(chat ? 8 : 76));
        if (chat) pageList.setStackFromBottom(true);
        content.addView(pageList,new FrameLayout.LayoutParams(-1,-1));
        TextView pageEmpty = label(chat ? "Start the conversation" : inboxEmptyText(),16,muted);
        pageEmpty.setGravity(Gravity.CENTER);
        content.addView(pageEmpty,new FrameLayout.LayoutParams(-1,-1));
        pageList.setEmptyView(pageEmpty);
        if (active) { list=pageList; empty=pageEmpty; }
        return content;
    }
    static final class InsetsCompat {
        static void apply(View v, WindowInsets i) {
            android.graphics.Insets a = i.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout() | WindowInsets.Type.ime());
            v.setPadding(a.left,a.top,a.right,a.bottom);
        }
    }
    private boolean granted(String p) { return checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED; }
    private void setup() {
        if (!Messages.isDefault(this)) {
            RoleManager role = getSystemService(RoleManager.class);
            if (role.isRoleAvailable(RoleManager.ROLE_SMS)) startActivityForResult(role.createRequestRoleIntent(RoleManager.ROLE_SMS),1);
            else toast("SMS is unavailable on this device.");
        } else permissions();
    }
    private ArrayList<String> missingSmsPermissions() {
        ArrayList<String> missing = new ArrayList<>();
        for (String p : new String[]{Manifest.permission.READ_SMS,Manifest.permission.RECEIVE_SMS,Manifest.permission.SEND_SMS})
            if (!granted(p)) missing.add(p);
        return missing;
    }
    private boolean needsSettings(List<String> missing) {
        for (String p : missing) {
            if (getPreferences(MODE_PRIVATE).getBoolean(p,false) && !shouldShowRequestPermissionRationale(p)) return true;
        }
        return false;
    }
    private void permissions() {
        ArrayList<String> missing = missingSmsPermissions();
        if (Build.VERSION.SDK_INT >= 33 && !granted(Manifest.permission.POST_NOTIFICATIONS)) missing.add(Manifest.permission.POST_NOTIFICATIONS);
        if (!missing.isEmpty()) requestPermissions(missing.toArray(new String[0]),2);
    }
    @Override protected void onActivityResult(int req,int result,Intent data) {
        super.onActivityResult(req,result,data);
        if (req==SAVE_BACKUP || req==SAVE_PROTECTED || req==OPEN_BACKUP) {
            if (result!=RESULT_OK || !NotificationPrivacy.canRead(this)) { transfer.clear(); return; }
            // Never silently fall back to a readable file after process death in the picker.
            if ((req==SAVE_PROTECTED)!=transfer.hasProtection()) {
                transfer.clear(); toast("Please choose your backup password again."); return;
            }
            Uri file=data==null ? null : data.getData();
            if (file==null || !ContentResolver.SCHEME_CONTENT.equals(file.getScheme())) {
                transfer.clear();
                toast("Select a file using the Android file picker.");
                return;
            }
            if (req==OPEN_BACKUP) transfer.start(this,BackupSession.Action.CHECK,file);
            else {
                String destination=file.getAuthority();
                if (destination==null || destination.isEmpty()) { transfer.clear(); return; }
                boolean encrypted=req==SAVE_PROTECTED;
                AlertDialog confirm=new AlertDialog.Builder(this)
                    .setTitle(encrypted ? "Save encrypted backup?" : "Save unencrypted SMS?")
                    .setMessage("The selected storage provider is "+destination+". "
                        +(encrypted ? "You’ll need your password to restore this file." : "This provider will receive readable messages."))
                    .setNegativeButton("Cancel",(d,w) -> transfer.clear())
                    .setOnCancelListener(d -> transfer.clear())
                    .setPositiveButton("Save",(d,w) -> {
                        if (!NotificationPrivacy.canRead(this) || encrypted!=transfer.hasProtection() || page!=Page.BACKUP) {
                            transfer.clear(); toast("Choose the backup again."); return;
                        }
                        transfer.start(this,BackupSession.Action.SAVE,file);
                    }).create();
                showRoundedDialog(confirm,false);
            }
            return;
        }
        if (req == 1) {
            if (Messages.isDefault(this)) permissions();
            if (resumed) screen();
        }
    }
    @Override public void onRequestPermissionsResult(int request, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(request,permissions,results);
        if (request == 3) { readContacts(); return; }
        if (request == SIM_PERMISSION) {
            boolean allowed = SmsLines.permitted(this);
            getPreferences(MODE_PRIVATE).edit().putBoolean("simAccessRequested",true).apply();
            if (!allowed) toast("Allow Phone access to select a SIM, or use Android’s default in Settings → Chat.");
            showLinesAfterPermission = allowed && chatting && page == Page.MESSAGES;
            if (resumed) {
                if (page == Page.CHAT) screen();
                else if (simChip != null) { refreshSim(); showPendingLines(); }
            }
            return;
        }
        if (request != 2) return;
        SharedPreferences.Editor decisions = getPreferences(MODE_PRIVATE).edit();
        for (int i = 0; i < results.length; i++) {
            decisions.putBoolean(permissions[i],results[i] == PackageManager.PERMISSION_DENIED);
        }
        decisions.apply();
        if (resumed) screen();
    }
    private void saveDraft() {
        if (draft == null || draftKey == null) return;
        pendingBody = draft.getText().toString();
        if (recipient != null) address = recipient.getText().toString().trim();
        // An addressed compose intent can still be edited to point to another number.
        if (recipient != null && !Drafts.NEW.equals(draftKey)) {
            String current = Drafts.key(this,-1,address);
            if (!current.equals(draftKey)) {
                drafts.clear(draftKey);
                draftKey = current;
            }
        }
        drafts.save(draftKey,pendingBody,recipient == null ? null : address,draftSim);
    }

    private void enterComposer(String who,long id,String suppliedBody) {
        pendingRoute=null;
        editorGeneration++;
        // Save the old editor before switching to a different conversation or notification.
        saveDraft();
        draft = recipient = null;
        chatting = true;
        thread = id;
        draftKey = Drafts.key(this,id,who);
        boolean restore = suppliedBody == null || suppliedBody.isEmpty();
        address = restore && Drafts.NEW.equals(draftKey) ? drafts.recipient(draftKey) : who;
        pendingBody = restore ? drafts.text(draftKey) : suppliedBody;
        draftSim = restore && id < 0 ? drafts.sim(draftKey) : SmsLines.AUTO;
    }

    private void open(String who,long id) {
        endSelection();
        enterComposer(who,id,null);
        screen();
    }

    private void inbox() {
        pendingRoute=null; editorGeneration++;
        endSelection();
        saveDraft();
        draft = recipient = null;
        draftKey = null;
        chatting = false; address = ""; thread = -1; pendingBody = "";
        if (fromArchive) page = Page.ARCHIVE;
        fromArchive = false;
        screen();
    }
    private Runnable backRegistration;
    private boolean canGoBack() {
        return page!=Page.MESSAGES || chatting || selecting() || searchOpen || filter!=null;
    }
    // Leave the root destination to Android, including its back-to-home animation.
    private void syncBack() {
        if (Build.VERSION.SDK_INT<33) return;
        if (canGoBack()) {
            if (backRegistration==null) backRegistration=BackApi.register(this);
        } else if (backRegistration!=null) {
            backRegistration.run(); backRegistration=null;
        }
    }
    private static final class BackApi {
        static Runnable register(Main activity) {
            android.window.OnBackInvokedDispatcher dispatcher=activity.getOnBackInvokedDispatcher();
            android.window.OnBackInvokedCallback callback=activity::onBackPressed;
            dispatcher.registerOnBackInvokedCallback(android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT,callback);
            return () -> dispatcher.unregisterOnBackInvokedCallback(callback);
        }
    }

    // On phones using navigation buttons there is no system edge gesture.
    // Only claim a deliberate horizontal drag starting at an unreserved edge.
    private float edgeX,edgeY;
    private int edgeDirection;
    private boolean edgeDragging;
    @Override public boolean dispatchTouchEvent(MotionEvent event) {
        int action=event.getActionMasked();
        if (action==MotionEvent.ACTION_DOWN) {
            edgeX=event.getX(); edgeY=event.getY(); edgeDirection=0; edgeDragging=false;
            if (root!=null && canGoBack()) {
                WindowInsets window=root.getRootWindowInsets();
                android.graphics.Insets system=window==null ? android.graphics.Insets.NONE : window.getSystemGestureInsets();
                if (edgeX<=dp(20) && system.left==0) edgeDirection=1;
                else if (edgeX>=root.getWidth()-dp(20) && system.right==0) edgeDirection=-1;
            }
        } else if (edgeDirection!=0) {
            float dx=(event.getX()-edgeX)*edgeDirection, dy=Math.abs(event.getY()-edgeY);
            if (action==MotionEvent.ACTION_CANCEL || event.getPointerCount()>1) {
                edgeDirection=0;
            } else if (action==MotionEvent.ACTION_MOVE && !edgeDragging) {
                int slop=ViewConfiguration.get(this).getScaledTouchSlop();
                if (dx < -slop || dy>slop && dy*2>dx) edgeDirection=0;
                else if (dx>slop && dx>dy*2) {
                    MotionEvent cancel=MotionEvent.obtain(event);
                    cancel.setAction(MotionEvent.ACTION_CANCEL);
                    super.dispatchTouchEvent(cancel); cancel.recycle();
                    edgeDragging=true;
                }
            } else if (action==MotionEvent.ACTION_UP) {
                edgeDirection=0;
                if (edgeDragging && dx>dp(64) && dx>dy*2 && canGoBack()) onBackPressed();
            }
            if (edgeDragging) return true;
        }
        // Rows still show the previous category while the next one loads.
        if ((filterMotionDirection != 0 || leavingCategoryPage != null
                || dragCategoryPage != null && !swipeTracking)
                && page == Page.MESSAGES && !chatting
                && inside(messagePane,event.getRawX(),event.getRawY())) return true;
        return handleMessageSwipe(event) || super.dispatchTouchEvent(event);
    }

    private float swipeStartX, swipeStartY;
    private boolean swipeTracking, swipeConsumed;
    private VelocityTracker categoryVelocity;
    private FrameLayout swipePane;
    private ChatSwipeRow swipeRow;

    private boolean handleMessageSwipe(MotionEvent event) {
        int action = event.getActionMasked();
        float x = event.getRawX();
        float y = event.getRawY();
        if (action == MotionEvent.ACTION_DOWN) {
            cancelMessageSwipe();
            swipeConsumed = false;
            // The edges belong to Android Back and Prism's button-navigation fallback.
            if (page != Page.MESSAGES || list == null || selecting()
                    || event.getX() < dp(24) || event.getX() > root.getWidth() - dp(24)
                    || !inside(messagePane,x,y) || inside(composeButton,x,y)) return false;
            if (chatting) {
                if (thread < 0) return false;
                ChatSwipeRow target = findMessageBubble(x,y);
                if (target == null) return false;
                swipeRow = target;
            } else if (searchOpen || chips == null) return false;
            swipePane = messagePane;
            swipeStartX = x;
            swipeStartY = y;
            swipeTracking = true;
            if (!chatting) { categoryVelocity=VelocityTracker.obtain(); categoryVelocity.addMovement(event); }
            return false;
        }
        if (!swipeTracking) return swipeConsumed;
        if (action == MotionEvent.ACTION_CANCEL || event.getPointerCount() != 1 || swipePane != messagePane
                || selecting() || (swipeRow != null && swipeRow.getParent() != list)) {
            if (dragCategoryPage != null) settleCategoryDrag(false);
            cancelMessageSwipe();
            return swipeConsumed;
        }
        if (categoryVelocity != null) categoryVelocity.addMovement(event);
        float dx = x - swipeStartX;
        float dy = Math.abs(y - swipeStartY);
        float distance = Math.abs(dx);
        SwipeAction messageAction = swipeRow == null ? SwipeAction.OFF : messageSwipeAction(dx < 0);
        if (action == MotionEvent.ACTION_MOVE && !swipeConsumed) {
            float slop = ViewConfiguration.get(this).getScaledTouchSlop();
            if (dy > slop && dy * 1.5f >= distance) {
                cancelMessageSwipe();
                return false;
            }
            float claim=swipeRow==null ? slop : slop*1.5f;
            if (distance > claim && distance > dy * (swipeRow==null ? 1.35f : 1.5f)
                    && (swipeRow == null || messageAction != SwipeAction.OFF)) {
                if (swipeRow==null && !beginCategoryDrag(dx)) return false;
                MotionEvent cancel = MotionEvent.obtain(event);
                cancel.setAction(MotionEvent.ACTION_CANCEL);
                super.dispatchTouchEvent(cancel);
                cancel.recycle();
                swipeConsumed = true;
            }
        }
        if (swipeConsumed && action == MotionEvent.ACTION_MOVE) {
            if (swipeRow != null) swipeRow.revealSwipe(messageAction == SwipeAction.OFF ? 0f : dx,messageAction);
            else moveCategoryDrag(dx);
        }
        if (action == MotionEvent.ACTION_UP) {
            ChatSwipeRow target = swipeRow;
            float threshold = Math.max(dp(64),Math.min(dp(96),swipePane.getWidth() * .18f));
            boolean complete = swipeConsumed && distance >= threshold && distance > dy * 1.6f;
            boolean categoryComplete=false;
            if (target==null && dragCategoryPage!=null) {
                float velocity=0f;
                if (categoryVelocity!=null) {
                    categoryVelocity.computeCurrentVelocity(1000);
                    velocity=categoryVelocity.getXVelocity();
                }
                float width=messagePane.getWidth();
                float moved=Math.max(0f,-dragCategorySign*dx);
                categoryComplete=moved>=width*.28f
                    || moved>dp(32) && -dragCategorySign*velocity>dp(650);
            }
            cancelMessageSwipe();
            if (target==null && dragCategoryPage!=null) settleCategoryDrag(categoryComplete);
            else if (complete) {
                if (messageAction == SwipeAction.BIN) confirmDelete(Collections.singletonList(target.row),false);
                else if (messageAction == SwipeAction.ARCHIVE) archiveMessage(target.row);
            }
        }
        return swipeConsumed;
    }

    private boolean inside(View view,float x,float y) {
        if (view == null || !view.isShown()) return false;
        int[] position = new int[2];
        view.getLocationOnScreen(position);
        return x >= position[0] && x < position[0] + view.getWidth()
            && y >= position[1] && y < position[1] + view.getHeight();
    }

    private ChatSwipeRow findMessageBubble(float x,float y) {
        if (!inside(list,x,y)) return null;
        for (int i = 0; i < list.getChildCount(); i++) {
            View child = list.getChildAt(i);
            if (child instanceof ChatSwipeRow && inside(((ChatSwipeRow)child).card,x,y)) return (ChatSwipeRow)child;
        }
        return null;
    }

    private void cancelMessageSwipe() {
        if (swipeRow != null) swipeRow.revealSwipe(0f,SwipeAction.OFF);
        if (categoryVelocity != null) { categoryVelocity.recycle(); categoryVelocity=null; }
        swipeRow = null;
        swipePane = null;
        swipeTracking = false;
    }

    @Override public void onBackPressed() {
        if (selecting()) endSelection();
        else if (binList != null && binSelection != null && !binWorking) binList.choose(null);
        else if (page == Page.BIN_REVIEW) navigate(Page.BIN);
        else if (page == Page.OTP_CLEANUP || page == Page.CATEGORIES || page == Page.SWIPES) navigate(Page.CHAT);
        else if (page == Page.BACKUP && (transfer.preview!=null || transfer.locked || transfer.creating)) { transfer.clear(); screen(); }
        else if (page != Page.MESSAGES && page != Page.SETTINGS) navigate(Page.SETTINGS);
        else if (page == Page.SETTINGS) navigate(Page.MESSAGES);
        else if (chatting) inbox();
        else if (searchOpen) toggleSearch();
        else if (filter!=null) selectFilter(null);
        else super.onBackPressed();
    }
    private void toast(String s) { Toast.makeText(this,s,Toast.LENGTH_SHORT).show(); }

    private void replyUnavailable() {
        String caption="Sender can't accept replies. Contact them directly. ";
        SpannableString notice=new SpannableString(caption+"Learn more");
        notice.setSpan(new ForegroundColorSpan(accent),caption.length(),notice.length(),Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        notice.setSpan(new android.text.style.UnderlineSpan(),caption.length(),notice.length(),Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        TextView info=label("",14,muted);
        info.setText(notice);
        info.setGravity(Gravity.CENTER); info.setMinHeight(dp(56));
        info.setLineSpacing(dp(3),1f); pad(info,24,14); info.setFocusable(true);
        info.setOnClickListener(v -> {
            AlertDialog dialog=new AlertDialog.Builder(this)
                .setTitle("Why can’t I reply?")
                .setMessage("Businesses use short codes and sender IDs to send messages such as alerts and verification codes.\n\nYou can reply to numbers-only short codes when the service supports replies. Sender IDs with letters, such as MSGO07, can’t receive SMS replies. Use the sender’s official contact details instead.")
                .setPositiveButton("Got it",null).create();
            showRoundedDialog(dialog,false);
        });
        root.addView(info,new LinearLayout.LayoutParams(-1,-2));
    }

    private void composer() {
        LinearLayout bar = box(true); bar.setGravity(Gravity.BOTTOM); pad(bar,12,10); root.addView(bar);
        LinearLayout field = box(true); field.setGravity(Gravity.BOTTOM);
        GradientDrawable background = shape(surface,26);
        if (!dark) background.setStroke(dp(1),muted);
        field.setBackground(background); field.setPaddingRelative(dp(4),dp(2),dp(5),dp(2));
        flex(bar,field,true);

        draft = new EditText(this); draft.setHint("Text (SMS)");
        draft.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        draft.setImeOptions(android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        draft.setText(pendingBody); draft.setSelection(draft.length());
        draft.setMaxLines(5); draft.setMinHeight(dp(48));
        draft.setBackground(null); draft.setTextColor(fg); draft.setHintTextColor(muted);
        draft.setPaddingRelative(dp(12),dp(10),dp(6),dp(10)); flex(field,draft,true);
        simChip = label("",13,accent);
        simChip.setGravity(Gravity.CENTER); simChip.setTypeface(Typeface.DEFAULT_BOLD);
        simChip.setSingleLine(); simChip.setEllipsize(TextUtils.TruncateAt.END);
        simChip.setMinWidth(dp(56));
        simChip.setMaxWidth(dp(Math.max(86,Math.min(128,getResources().getConfiguration().screenWidthDp/3))));
        android.graphics.drawable.Drawable glyph = getDrawable(R.drawable.ic_sim).mutate();
        glyph.setBounds(0,0,dp(18),dp(18)); glyph.setTint(accent);
        simChip.setCompoundDrawablesRelative(glyph,null,null,null);
        simChip.setCompoundDrawablePadding(dp(4));
        android.graphics.drawable.Drawable pill = new android.graphics.drawable.InsetDrawable(
            shape(tint,18),0,dp(6),0,dp(6));
        simChip.setBackground(new android.graphics.drawable.RippleDrawable(
            android.content.res.ColorStateList.valueOf(0x30888888),pill,null));
        pad(simChip,9,0);
        simChip.setOnClickListener(v -> simOptions(true));
        simChip.setOnLongClickListener(v -> { simOptions(false); return true; });
        simChip.setFocusable(true);
        field.addView(simChip,new LinearLayout.LayoutParams(-2,dp(48)));

        FrameLayout sendControl=new FrameLayout(this);
        LinearLayout.LayoutParams sendSlot=new LinearLayout.LayoutParams(dp(52),dp(52));
        sendSlot.setMarginStart(dp(8)); sendSlot.bottomMargin=dp(2);
        bar.addView(sendControl,sendSlot);
        sendButton = icon(R.drawable.ic_send,"Send SMS; long press to schedule",dark ? Color.BLACK : Color.WHITE,accent,this::send);
        sendButton.setLayoutParams(new FrameLayout.LayoutParams(-1,-1));
        sendButton.setOnLongClickListener(v -> { scheduleDraft(); return true; });
        sendButton.setTooltipText("Long press to schedule SMS");
        sendControl.addView(sendButton);
        ImageView clockMark=new ImageView(this);
        clockMark.setImageResource(R.drawable.ic_clock);
        clockMark.setColorFilter(accent);
        clockMark.setBackground(shape(surface,12));
        clockMark.setPadding(dp(3),dp(3),dp(3),dp(3));
        clockMark.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        FrameLayout.LayoutParams clockSlot=new FrameLayout.LayoutParams(dp(18),dp(18),Gravity.END | Gravity.BOTTOM);
        sendControl.addView(clockMark,clockSlot);
        refreshSim();
        showPendingLines();
    }

    private void requestSimAccess() {
        if (getPreferences(MODE_PRIVATE).getBoolean("simAccessRequested",false)
                && !shouldShowRequestPermissionRationale(Manifest.permission.READ_PHONE_STATE)) {
            startActivity(new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package",getPackageName(),null)));
            return;
        }
        requestPermissions(new String[]{Manifest.permission.READ_PHONE_STATE,Manifest.permission.READ_PHONE_NUMBERS},
            SIM_PERMISSION);
    }

    private void showPendingLines() {
        if (!showLinesAfterPermission) return;
        showLinesAfterPermission = false;
        TextView anchor = simChip;
        anchor.post(() -> { if (resumed && anchor == simChip) simOptions(false); });
    }

    private int simChoice() {
        return thread < 0 ? draftSim : SmsLines.preferred(this,thread);
    }

    private void refreshSim() {
        lines = SmsLines.active(this,false);
        shownSim = SmsLines.resolve(this,lines,simChoice());
        SmsLines.Line selected = SmsLines.find(lines,shownSim);
        String title = selected != null ? selected.title() : shownSim >= 0 ? "Default" : "SIM";
        simChip.setText(selected == null ? title : selected.compactTitle());
        simChip.setContentDescription("Choose SMS SIM, " + (shownSim >= 0 ? title : "no SIM selected"));
        sendButton.setContentDescription((shownSim >= 0 ? "Send SMS with " + title : "Choose a SIM to send SMS")
            + ". Long press to schedule.");
    }

    private void chooseSim(int choice) {
        if (thread < 0) draftSim = choice;
        else SmsLines.remember(this,thread,choice);
        refreshSim();
        simChip.animate().cancel();
        simChip.setAlpha(0.5f);
        simChip.animate().alpha(1f).setDuration(getResources().getInteger(R.integer.transition_ms)).start();
        if (shownSim >= 0) toast("SMS · " + simChip.getText());
        else toast("Choose an active SIM for SMS.");
    }

    private void simOptions(boolean cycle) {
        if (!SmsLines.permitted(this)) {
            if (simChoice() == SmsLines.AUTO) requestSimAccess();
            else roundedMenu(simChip,Arrays.asList(
                new MenuAction("Allow SIM access",R.drawable.ic_sim,this::requestSimAccess),
                new MenuAction("Use default SIM",R.drawable.ic_send,() -> chooseSim(SmsLines.AUTO))));
            return;
        }
        int previous = shownSim;
        refreshSim();
        if (lines.isEmpty()) { toast("No active SIM found. Check your SIM settings."); return; }
        if (cycle && lines.size() == 2 && shownSim >= 0 && previous == shownSim) {
            chooseSim(lines.get(0).id == shownSim ? lines.get(1).id : lines.get(0).id);
            return;
        }
        List<MenuAction> actions = new ArrayList<>();
        for (SmsLines.Line line : SmsLines.active(this,true)) {
            String title = line.title() + (line.number.isEmpty() ? "" : "\n" + line.number);
            actions.add(new MenuAction(title,line.id == shownSim ? R.drawable.ic_checked_round : R.drawable.ic_sim,
                () -> chooseSim(line.id)));
        }
        if (simChoice() != SmsLines.AUTO)
            actions.add(new MenuAction("Use default SIM",R.drawable.ic_send,() -> chooseSim(SmsLines.AUTO)));
        if (!actions.isEmpty()) roundedMenu(simChip,actions);
    }

    private void send() { prepareSend(false); }

    private String inboxEmptyText() { return inboxEmptyText(filter); }
    private String inboxEmptyText(Category category) {
        if (searching()) return "No matching messages";
        if (category==Category.IMPORTANT) return "Tap an SMS and choose Mark important\nto star it here.";
        return category == null ? "Your SMS conversations appear here" : "No messages in " + category.label;
    }

    private void addFilters() {
        HorizontalScrollView strip = new HorizontalScrollView(this);
        strip.setHorizontalScrollBarEnabled(false);
        chips = box(true); pad(chips,12,6);
        strip.addView(chips); installControls(strip,false);
        for (Category category : INBOX_FILTERS) {
            Button chip = button(category == null ? "All" : category.label, () -> selectFilter(category));
            chip.setOnLongClickListener(v -> { confirmRead(category); return true; });
            chip.setStateListAnimator(null);
            chip.setLetterSpacing(0f); chip.setSingleLine();
            chip.setTypeface(Typeface.create("sans-serif-medium",Typeface.NORMAL));
            chip.setMinHeight(dp(48));
            chip.setMinWidth(0); chip.setMinimumWidth(0);
            chip.setTag(category);
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-2,-2);
            params.setMarginEnd(dp(7));
            chips.addView(chip,params);
        }
        styleFilters();
        strip.post(() -> { if (strip.isAttachedToWindow()) revealFilter(strip,false); });
    }

    private void selectFilter(Category category) {
        if (filter==category) return;
        cancelMessageSwipe();
        finishCategorySlide();
        endSelection();
        int oldIndex=Arrays.asList(INBOX_FILTERS).indexOf(displayedFilter);
        int newIndex=Arrays.asList(INBOX_FILTERS).indexOf(category);
        filter=category; syncBack();
        if (chips==null || list==null) { screen(); return; }
        filterMotionDirection=newIndex==oldIndex ? 0 : (newIndex>oldIndex ? 1 : -1)
            *(chips.getLayoutDirection()==View.LAYOUT_DIRECTION_RTL ? -1 : 1);
        styleFilters();
        revealFilter((HorizontalScrollView)chips.getParent(),true);
        scopeReady=false;
        load();
    }

    private void finishCategorySlide() {
        categoryAnimationGeneration++;
        if (messageContent != null) {
            messageContent.animate().cancel();
            messageContent.setTranslationX(0f);
        }
        if (dragCategoryPage != null) {
            dragCategoryPage.animate().cancel();
            ViewParent parent=dragCategoryPage.getParent();
            if (parent instanceof ViewGroup) ((ViewGroup)parent).removeView(dragCategoryPage);
            dragCategoryPage=null;
            dragCategoryTarget=null;
            dragCategorySign=0;
        }
        if (leavingCategoryPage != null) {
            leavingCategoryPage.animate().cancel();
            ViewParent parent=leavingCategoryPage.getParent();
            if (parent instanceof ViewGroup) ((ViewGroup)parent).removeView(leavingCategoryPage);
            leavingCategoryPage=null;
        }
    }

    private boolean beginCategoryDrag(float dx) {
        if (chips==null || messageContent==null || messagePane.getWidth()<=0
                || filterMotionDirection!=0 || leavingCategoryPage!=null) return false;
        int current=Arrays.asList(INBOX_FILTERS).indexOf(displayedFilter);
        int step=(dx<0 ? 1 : -1)*(chips.getLayoutDirection()==View.LAYOUT_DIRECTION_RTL ? -1 : 1);
        int next=current+step;
        if (next<0 || next>=INBOX_FILTERS.length) return false;
        Category target=INBOX_FILTERS[next];
        FrameLayout incoming=createMessageContent(false,false);
        ListView incomingList=(ListView)incoming.getChildAt(0);
        TextView incomingEmpty=(TextView)incoming.getChildAt(1);
        incomingEmpty.setText("Loading " +(target==null ? "All" : target.label)+"…");
        dragCategoryPage=incoming;
        dragCategoryTarget=target;
        dragCategorySign=dx<0 ? 1 : -1;
        incoming.setTranslationX(dragCategorySign*messagePane.getWidth());
        messagePane.addView(incoming,1,new FrameLayout.LayoutParams(-1,-1));
        if (swipePreviewGeneration==inboxGeneration && swipePreviewCorrections==correctionVersion) {
            List<Row> preview=swipePreviews.get(target);
            if (preview!=null) {
                incomingList.setAdapter(new MessageAdapter(false,homeKey(target),preview,target));
                incomingEmpty.setText(inboxEmptyText(target));
            }
        }
        return true;
    }

    private void moveCategoryDrag(float dx) {
        if (dragCategoryPage==null || messageContent==null) return;
        float width=messagePane.getWidth();
        float moved=Math.min(width,Math.max(0f,-dragCategorySign*dx));
        messageContent.setTranslationX(-dragCategorySign*moved);
        dragCategoryPage.setTranslationX(dragCategorySign*(width-moved));
    }

    private void settleCategoryDrag(boolean complete) {
        FrameLayout incoming=dragCategoryPage;
        if (incoming==null || messageContent==null) return;
        FrameLayout outgoing=messageContent;
        int sign=dragCategorySign, width=messagePane.getWidth();
        float moved=Math.abs(outgoing.getTranslationX());
        int generation=++categoryAnimationGeneration;
        android.view.animation.Interpolator ease=new android.view.animation.PathInterpolator(.22f,.06f,.12f,1f);
        long base=getResources().getInteger(R.integer.transition_ms);
        long duration=Math.max(120,Math.round(base*(complete ? 1f-moved/width : moved/width)));
        if (!complete) {
            if (moved<1 || !android.animation.ValueAnimator.areAnimatorsEnabled()) {
                outgoing.setTranslationX(0f);
                messagePane.removeView(incoming); dragCategoryPage=null; dragCategoryTarget=null; dragCategorySign=0;
                return;
            }
            outgoing.animate().translationX(0f).setDuration(duration).setInterpolator(ease).start();
            incoming.animate().translationX(sign*width).setDuration(duration).setInterpolator(ease)
                .withEndAction(() -> {
                    if (generation!=categoryAnimationGeneration || dragCategoryPage!=incoming) return;
                    messagePane.removeView(incoming); dragCategoryPage=null; dragCategoryTarget=null; dragCategorySign=0;
                }).start();
            return;
        }
        Category target=dragCategoryTarget;
        dragCategoryPage=null; dragCategoryTarget=null; dragCategorySign=0;
        messageContent=incoming;
        list=(ListView)incoming.getChildAt(0);
        empty=(TextView)incoming.getChildAt(1);
        filter=target; displayedFilter=target; filterMotionDirection=0;
        syncBack(); styleFilters();
        revealFilter((HorizontalScrollView)chips.getParent(),true);
        scopeReady=false;
        if (!android.animation.ValueAnimator.areAnimatorsEnabled()) {
            outgoing.setTranslationX(0f); incoming.setTranslationX(0f);
            messagePane.removeView(outgoing);
        } else {
            leavingCategoryPage=outgoing;
            incoming.animate().translationX(0f).setDuration(duration).setInterpolator(ease).start();
            outgoing.animate().translationX(-sign*width).setDuration(duration).setInterpolator(ease)
                .withEndAction(() -> {
                    if (generation!=categoryAnimationGeneration || leavingCategoryPage!=outgoing) return;
                    messagePane.removeView(outgoing); leavingCategoryPage=null;
                }).start();
        }
        load();
    }

    private void slideCategoryContent(List<Row> rows,String key) {
        int sign=filterMotionDirection;
        filterMotionDirection=0;
        finishCategorySlide();
        FrameLayout outgoing=messageContent;
        FrameLayout incoming=createMessageContent(false,true);
        messageContent=incoming;
        displayedFilter=filter;
        list.setAdapter(new MessageAdapter(false,key,rows));
        int width=messagePane.getWidth();
        messagePane.addView(incoming,1,new FrameLayout.LayoutParams(-1,-1));
        if (sign==0 || width<=0 || !android.animation.ValueAnimator.areAnimatorsEnabled()) {
            messagePane.removeView(outgoing);
            return;
        }
        leavingCategoryPage=outgoing;
        int generation=++categoryAnimationGeneration;
        incoming.setTranslationX(sign*width);
        long duration=getResources().getInteger(R.integer.transition_ms);
        android.view.animation.Interpolator ease=new android.view.animation.PathInterpolator(.22f,.06f,.12f,1f);
        incoming.animate().translationX(0f).setDuration(duration).setInterpolator(ease).start();
        outgoing.animate().translationX(-sign*width).setDuration(duration).setInterpolator(ease)
            .withEndAction(() -> {
                if (generation != categoryAnimationGeneration || leavingCategoryPage != outgoing) return;
                messagePane.removeView(outgoing);
                leavingCategoryPage=null;
            }).start();
    }

    private void revealFilter(HorizontalScrollView strip,boolean animate) {
        View active = chips.findViewWithTag(filter);
        int x = active == null ? 0 : active.getLeft() - (strip.getWidth()-active.getWidth())/2;
        if (animate) strip.smoothScrollTo(x,0); else strip.scrollTo(x,0);
    }

    private void styleFilters() {
        for (int i=0; i<chips.getChildCount(); i++) {
            Button chip = (Button) chips.getChildAt(i);
            boolean selected = chip.getTag() == filter;
            chip.setSelected(selected);
            chip.setTextColor(selected ? inboxBackground : fg);
            if (chip.getTag()==Category.IMPORTANT) starGlyph(chip,chip.getCurrentTextColor(),16);
            Category category=(Category)chip.getTag();
            int count=unreadTotals[indexOf(category)];
            chip.setContentDescription(chip.getText()+", "+count+" unread"+(count>0 ? ". Long press to mark as read." : ""));
            ReadBadge badge=count>0 ? new ReadBadge(count,selected ? inboxBackground : inboxAccent,
                selected ? inboxAccent : inboxBackground) : null;
            chip.setCompoundDrawablesRelative(chip.getCompoundDrawablesRelative()[0],null,badge,null);
            chip.setCompoundDrawablePadding(dp(6));
            android.graphics.drawable.Drawable fill=new android.graphics.drawable.InsetDrawable(
                shape(selected ? inboxAccent : inboxChip,23),0,dp(4),0,dp(4));
            chip.setBackground(new android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf(0x30888888),fill,null));
            chip.setPaddingRelative(dp(13),dp(9),dp(count>0 ? 9 : 13),dp(9));
        }
    }

    // Compound drawable keeps the category name and count in one accessible 48 dp target.
    private final class ReadBadge extends android.graphics.drawable.Drawable {
        final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
        final String text;
        final int fill,ink;
        ReadBadge(int count,int fill,int ink) {
            this.fill=fill; this.ink=ink; text=Integer.toString(count);
            paint.setTypeface(Typeface.DEFAULT_BOLD);
            paint.setTextSize(android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP,12,getResources().getDisplayMetrics()));
            int height=Math.max(dp(20),(int)Math.ceil(paint.descent()-paint.ascent())+dp(4));
            setBounds(0,0,Math.max(height,(int)Math.ceil(paint.measureText(text))+dp(12)),height);
            paint.setTextAlign(Paint.Align.CENTER);
        }
        @Override public void draw(Canvas c) {
            Rect b=getBounds();
            paint.setColor(fill);
            c.drawRoundRect(b.left,b.top,b.right,b.bottom,b.height()/2f,b.height()/2f,paint);
            paint.setColor(ink);
            c.drawText(text,b.exactCenterX(),b.exactCenterY()-(paint.ascent()+paint.descent())/2f,paint);
        }
        @Override public void setAlpha(int alpha) { paint.setAlpha(alpha); }
        @Override public void setColorFilter(ColorFilter filter) { paint.setColorFilter(filter); }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    private void archivePage(LinearLayout content) {
        Map<String,?> entries=archived.getAll();
        section(content,"Conversations (" + entries.size() + ")");
        for (Map.Entry<String,?> entry : entries.entrySet()) {
            String sender=(String)entry.getValue();
            settingsActionRow(content,senderName(sender),null,() -> {
                fromArchive=true; page=Page.MESSAGES; open(sender,Long.parseLong(entry.getKey()));
            },"Unarchive",() -> { archived.edit().remove(entry.getKey()).apply(); refreshReminders(); screen(); });
        }
        Map<String,?> saved=archivedMessages.getAll();
        if (saved.isEmpty()) {
            if (entries.isEmpty()) section(content,"Archive is empty");
            return;
        }
        final int seq=revision;
        reader.execute(() -> {
            List<Row> messages;
            try {
                messages=BinItem.loadArchived(this);
            } catch (RuntimeException unavailable) {
                runOnUiThread(() -> { if (seq==revision) section(content,"Could not read archived messages"); });
                return;
            }
            runOnUiThread(() -> {
                if (seq!=revision || isDestroyed()) return;
                if (!messages.isEmpty()) section(content,"Individual messages");
                else if (entries.isEmpty()) section(content,"Archive is empty");
                for (Row row:messages) {
                    String time=java.text.DateFormat.getDateTimeInstance().format(new Date(row.date));
                    settingsActionRow(content,senderName(row.address),time+"\n"+row.body,
                        () -> selectText(row),"Unarchive",() -> {
                            archivedMessages.edit().remove(row.key()).apply(); refreshReminders();
                            screen(); toast("Message unarchived");
                        });
                }
            });
        });
    }

    private void refreshReminders() {
        reader.execute(() -> {
            try { if (NotificationPrivacy.canRead(this)) SmsReminders.rescheduleAll(this); }
            catch (RuntimeException unavailable) { NotificationPrivacy.requestRefresh(); }
        });
    }

    private void archiveMessage(Row row) {
        archivedMessages.edit().putBoolean(row.key(),true).apply();
        reader.execute(() -> NotificationActions.dismissExpired(this,Collections.singletonList(row)));
        refreshReminders();
        homeFresh=false; previewKey=null;
        load(); toast("Message archived");
    }

    private void senderMenu(View anchor) {
        String sender=address, key=String.valueOf(thread);
        boolean blocked=Mailbox.blocked(this).contains(Mailbox.senderKey(this,sender));
        boolean stored=archived.contains(key);
        boolean pinned=ConversationPrefs.pinned(this,thread);
        boolean mutedConversation=ConversationPrefs.muted(this,thread);
        List<MenuAction> actions=new ArrayList<>();
        actions.add(new MenuAction(blocked ? "Unblock sender" : "Block sender", R.drawable.ic_block,
            () -> changeBlock(sender,!blocked)));
        actions.add(new MenuAction(pinned ? "Unpin conversation" : "Pin conversation",R.drawable.ic_pin,
            () -> setConversationPinned(thread,!pinned)));
        actions.add(new MenuAction(mutedConversation ? "Unmute notifications" : "Mute notifications",R.drawable.ic_mute,
            () -> setConversationMuted(thread,!mutedConversation)));
        actions.add(new MenuAction(stored ? "Unarchive conversation" : "Archive conversation", R.drawable.ic_archive, () -> {
            if (stored) archived.edit().remove(key).apply(); else {
                archived.edit().putString(key,sender).apply();
                reader.execute(() -> NotificationActions.dismissThread(this,Long.parseLong(key)));
            }
            refreshReminders();
            homeFresh=false; previewKey=null;
            inbox(); toast(stored ? "Conversation unarchived" : "Conversation archived");
        }));
        Row latest=scopeReady && !scope.isEmpty() ? scope.get(scope.size()-1) : null;
        actions.add(new MenuAction("Categorize latest SMS",R.drawable.ic_label,
            latest!=null ? () -> changeCategory(latest) : null));
        actions.add(new MenuAction("Delete conversation",R.drawable.ic_delete,
            scopeReady && !scope.isEmpty() ? () -> confirmDelete(new ArrayList<>(scope),true) : null));
        actions.add(new MenuAction("Sender default",R.drawable.ic_label,() -> changeSenderCategory(thread)));
        roundedMenu(anchor,actions);
    }

    private void setConversationPinned(long id,boolean value) {
        ConversationPrefs.setPinned(this,id,value);
        invalidateInbox(); previewKey=null;
        swipePreviews.clear(); swipePreviewGeneration=-1;
        toast(value ? "Conversation pinned" : "Conversation unpinned");
    }
    private void setConversationMuted(long id,boolean value) {
        ConversationPrefs.setMuted(this,id,value);
        if (value) reader.execute(() -> NotificationActions.dismissThread(this,id));
        toast(value ? "Notifications muted" : "Notifications unmuted");
    }

    private void categorySettings(LinearLayout content) {
        int count=CategoryRules.count(categoryChoices);
        infoPanel(content,count==1 ? "1 learned rule" : count+" learned rules",
            "Tap an SMS and choose Change category. Choose Similar SMS from this sender to apply your correction to matching past and future messages.",false);
        infoPanel(content,"On this device",
            "Prism saves a fingerprint of the wording and sender on this phone. To forget one rule, open a matching SMS, choose Similar SMS from this sender and save Automatic.",false);
        if (count>0) settingsAction(content,R.drawable.ic_restore,"Forget learned rules",
            "Keep stars, individual corrections and sender defaults",() -> {
                AlertDialog dialog=new AlertDialog.Builder(this).setTitle("Forget all learned rules?")
                    .setMessage("Prism will stop applying your corrections to similar messages. Individual corrections, stars and sender defaults will stay.")
                    .setNegativeButton("Cancel",null)
                    .setPositiveButton("Forget rules",(d,w) -> { CategoryRules.forget(categoryChoices); screen(); })
                    .create();
                showRoundedDialog(dialog,true);
            });
    }

    private void starGlyph(TextView view,int color,int size) {
        android.graphics.drawable.Drawable star=getDrawable(R.drawable.ic_star).mutate();
        star.setBounds(0,0,dp(size),dp(size)); star.setTint(color);
        view.setCompoundDrawablesRelative(star,null,null,null);
        view.setCompoundDrawablePadding(dp(5));
    }
    private MenuAction starAction(Row row) {
        boolean on=CategoryRules.starred(categoryChoices,row.key());
        return new MenuAction(on ? "Remove star" : "Mark important",R.drawable.ic_star,() -> {
            endSelection();
            CategoryRules.star(categoryChoices,row.key(),!on);
            toast(on ? "Removed from Important" : "Added to Important");
            load();
        });
    }

    private RadioButton categoryOption(RadioGroup group,String text) {
        RadioButton item=new RadioButton(this);
        item.setId(View.generateViewId()); item.setText(text);
        item.setTextColor(fg); item.setTextSize(15);
        GradientDrawable circle=shape(Color.TRANSPARENT,12);
        circle.setStroke(dp(2),muted);
        circle.setSize(dp(24),dp(24));
        android.graphics.drawable.Drawable checked=getDrawable(R.drawable.ic_checked_round).mutate();
        checked.setTint(accent);
        android.graphics.drawable.StateListDrawable marks=new android.graphics.drawable.StateListDrawable();
        marks.addState(new int[]{android.R.attr.state_checked},checked); marks.addState(new int[]{},circle);
        item.setButtonDrawable(marks);
        item.setPaddingRelative(dp(9),dp(7),dp(4),dp(7)); item.setMinHeight(dp(48));
        group.addView(item,new RadioGroup.LayoutParams(-1,-2));
        return item;
    }

    private RadioButton categoryTile(LinearLayout parent,Category category) {
        RadioButton option=new RadioButton(this);
        option.setText(category==null ? "Automatic" : category.label);
        option.setTag(category); option.setButtonDrawable(null);
        option.setTextSize(14); option.setGravity(Gravity.CENTER);
        option.setMinHeight(dp(48)); option.setTypeface(Typeface.create("sans-serif-medium",Typeface.NORMAL));
        android.graphics.drawable.StateListDrawable fill=new android.graphics.drawable.StateListDrawable();
        fill.addState(new int[]{android.R.attr.state_checked},shape(accent,15));
        fill.addState(new int[]{},shape(surface,15));
        option.setBackground(fill); pad(option,6,6);
        option.setTextColor(new android.content.res.ColorStateList(
            new int[][]{{android.R.attr.state_checked},{}},new int[]{dark ? Color.BLACK : Color.WHITE,fg}));
        LinearLayout.LayoutParams params=new LinearLayout.LayoutParams(0,-1,1f);
        params.setMargins(dp(3),dp(3),dp(3),dp(3)); parent.addView(option,params);
        return option;
    }

    private void changeCategory(Row row) {
        CategoryRules rules=new CategoryRules(categoryChoices);
        CategoryRules.Choice choice=rules.new Choice(row);
        Category exact=rules.exact(row);
        Category current=rules.resolved(row,Category.detect(row.address,row.body),
            exact!=null ? exact : choice.learned());
        Dialog dialog=new Dialog(this);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout panel=box(false); panel.setBackground(shape(sheetColor(),26)); pad(panel,16,14);
        TextView title=label("Change category",21,fg); title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setAccessibilityHeading(true); panel.addView(title);
        TextView summary=label(senderName(row.address)+" · "+current.label,14,fg);
        summary.setSingleLine(); summary.setEllipsize(TextUtils.TruncateAt.END); pad(summary,0,5);
        panel.addView(summary);
        ScrollView scroll=new ScrollView(this);
        scroll.setClipToOutline(true); scroll.setBackground(shape(bg,18));
        LinearLayout content=box(false); pad(content,8,8);
        TextView preview=label(row.body,14,muted); preview.setMaxLines(2); preview.setEllipsize(TextUtils.TruncateAt.END);
        pad(preview,8,6); content.addView(preview);
        RadioGroup scope=new RadioGroup(this); scope.setBackground(shape(surface,14)); pad(scope,10,0);
        RadioButton only=categoryOption(scope,"Only this SMS");
        RadioButton similar=categoryOption(scope,"Similar SMS from this sender");
        similar.setEnabled(choice.canLearn()); if (!choice.canLearn()) similar.setAlpha(0.52f);
        only.setChecked(true); content.addView(scope);
        TextView note=label("",13,muted); pad(note,8,9); content.addView(note);
        List<RadioButton> tiles=new ArrayList<>();
        LinearLayout pair=box(true); content.addView(pair);
        tiles.add(categoryTile(pair,null));
        for (int i=0;i<PURPOSES.length;i++) {
            if (i%2==0) { pair=box(true); content.addView(pair); }
            tiles.add(categoryTile(pair,PURPOSES[i]));
        }
        // Keep an explicit category selection if the user chooses the scope last.
        boolean[] changed={false};
        for (RadioButton option:tiles) option.setOnClickListener(v -> {
            changed[0]=true;
            for (RadioButton item:tiles) item.setChecked(item==option);
        });
        Runnable showScope=() -> {
            Category selection=similar.isChecked() ? choice.learned() : exact;
            if (!changed[0]) for (RadioButton item:tiles) item.setChecked(item.getTag()==selection);
            if (!choice.canLearn()) note.setText("Too little consistent wording to learn a rule. You can still change this SMS.");
            else if (similar.isChecked()) note.setText(choice.learned()!=null
                ? "Automatic forgets this rule. Other individual corrections stay in place."
                : "Applies to matching past and future SMS. Individual corrections take priority.");
            else note.setText(choice.learned()!=null ? "Automatic follows the learned rule for "+choice.learned().label+"."
                : "Automatic follows the sender default or Prism’s classification.");
        };
        scope.setOnCheckedChangeListener((group,id) -> showScope.run()); showScope.run();
        scroll.addView(content); panel.addView(scroll,new LinearLayout.LayoutParams(-1,-2,1f));
        LinearLayout actions=box(true); actions.setGravity(Gravity.END|Gravity.CENTER_VERTICAL);
        actions.setPadding(0,dp(12),0,0);
        Button cancel=button("Cancel",dialog::dismiss);
        textAction(cancel,accent);
        cancel.setMinHeight(dp(48)); cancel.setMinimumHeight(dp(48)); pad(cancel,11,8);
        actions.addView(cancel);
        Button save=button("Save",() -> {
            Category selected=null;
            for (RadioButton item:tiles) if (item.isChecked()) selected=(Category)item.getTag();
            if (similar.isChecked() && selected==null && choice.learned()==null) {
                toast("Choose a category for similar SMS"); return;
            }
            choice.save(categoryChoices,similar.isChecked(),selected);
            dialog.dismiss();
            if (similar.isChecked()) toast(selected==null ? "Learned rule removed" : "Saved for similar SMS from this sender");
            else toast(selected==null ? "Using automatic classification" : "Updated this SMS");
            load();
        });
        save.setBackground(buttonSurface(accent,22)); save.setTextColor(bg);
        LinearLayout.LayoutParams params=new LinearLayout.LayoutParams(dp(104),dp(48));
        params.setMarginStart(dp(10)); actions.addView(save,params); panel.addView(actions);
        dialog.setContentView(panel);
        Window window=dialog.getWindow(); secure(window);
        window.setBackgroundDrawableResource(android.R.color.transparent);
        window.setWindowAnimations(R.style.MessageMenuMotion);
        window.setLayout(Math.min(root.getWidth()-dp(24),dp(440)),ViewGroup.LayoutParams.WRAP_CONTENT);
        showDialogWindow(dialog);
    }

    private void changeSenderCategory(long id) {
        String key="sender:" + id;
        List<Category> options = new ArrayList<>(Arrays.asList(PURPOSES));
        options.remove(Category.OTP);
        String[] labels = new String[options.size()+1], values = new String[options.size()+1];
        labels[0]="Automatic"; values[0]="AUTO";
        for (int i=0; i<options.size(); i++) {
            labels[i+1]=options.get(i).label; values[i+1]=options.get(i).name();
        }
        int chosen=Math.max(0,Arrays.asList(values).indexOf(categoryChoices.getString(key,"AUTO")));
        AlertDialog dialog=new AlertDialog.Builder(this).setTitle("Sender default · OTPs stay separate")
            .setSingleChoiceItems(labels,chosen,(box,index) -> {
                categoryChoices.edit().putString(key,values[index]).apply();
                homeFresh=false; previewKey=null; box.dismiss(); load();
            }).setNegativeButton("Cancel",null).create();
        showRoundedDialog(dialog,false);
    }

    private void restorePredictions() {
        if (predictionsLoaded) return;
        predictionsLoaded = true;
        InboxCategoryCache.Snapshot saved = InboxCategoryCache.read(this, true);
        if (saved == null) return;
        savedCategoryTotals = saved.totals;
        predictions.restore(saved.predictions);
    }

    private Category classify(Row row,int position) {
        restorePredictions();
        return predictions.lookup(row,position);
    }
    private String homeKey() { return homeKey(filter); }
    private String homeKey(Category category) { return category + "|" + days + "|" + direction + "|" + query; }

    private final class MessageAdapter extends BaseAdapter {
        final boolean chat;
        final String key;
        final Category category;
        List<Row> rows;
        MessageAdapter(boolean chat,String key,List<Row> rows) { this(chat,key,rows,filter); }
        MessageAdapter(boolean chat,String key,List<Row> rows,Category category) {
            this.chat=chat; this.key=key; this.rows=rows; this.category=category;
        }
        public int getCount(){ return rows.size(); }
        public Row getItem(int i){ return rows.get(i); }
        public long getItemId(int i){ return getItem(i).messageId; }
        public boolean hasStableIds(){ return true; }
        @Override public int getViewTypeCount() { return chat ? 2 : 1; }
        @Override public int getItemViewType(int position) { return getItem(position).scheduled==null ? 0 : 1; }
        public View getView(int i,View old,ViewGroup parent) {
            Row row=getItem(i);
            if (!chat) return summary(row,category,old);
            if (row.scheduled==null) return bubble(row,old);
            if (old!=null && row.scheduled.id.equals(old.getTag())) return old;
            View queued=scheduledBubble(row.scheduled); queued.setTag(row.scheduled.id);
            return queued;
        }
    }

    private void rememberHome() {
        if (showingDiskPreview || list == null || !(list.getAdapter() instanceof MessageAdapter)) return;
        MessageAdapter adapter=(MessageAdapter)list.getAdapter();
        if (adapter.chat || adapter.rows.isEmpty()) return;
        int first=Math.max(0,list.getFirstVisiblePosition());
        boolean small = scopeReady && scope.size()<=PREVIEW_LIMIT;
        int start=small ? 0 : Math.max(0,first-8), end=Math.min(adapter.rows.size(),start+PREVIEW_LIMIT);
        if (first >= end) return;
        homePreview=new ArrayList<>(adapter.rows.subList(start,end));
        homeScope = small ? scope : null;
        previewKey=adapter.key; previewFirst=first-start;
        previewOffset=list.getChildCount()==0 ? 0 : list.getChildAt(0).getTop()-list.getPaddingTop();
    }

    private static Category correctionFor(Row row,CategoryRules rules,int version) {
        if (row.decisionVersion!=version) {
            row.correction=rules.correction(row);
            row.decisionVersion=version;
        }
        return row.correction;
    }
    private static int indexOf(Category category) { return category==null ? 0 : category.ordinal()+1; }

    private boolean inCategory(Row row,Category category,CategoryRules rules,int version,int position) {
        if (category==Category.IMPORTANT) return rules.starred(row);
        Category correction=correctionFor(row,rules,version);
        if (category==Category.PERSONAL) return rules.personal(row,correction);
        return rules.resolved(row,classify(row,position),correction)==category;
    }

    private boolean visibleInInbox(Row row, Set<String> hidden, Set<String> filed, Set<String> archivedThreads) {
        String key = row.key();
        return !hidden.contains(key) && !filed.contains(key)
            && (archivedThreads.isEmpty() || !archivedThreads.contains(Long.toString(row.thread)));
    }

    private void cacheSwipePreview(Category category,List<Row> rows,int generation,int corrections) {
        if (generation!=inboxGeneration || corrections!=correctionVersion) return;
        if (swipePreviewGeneration!=generation || swipePreviewCorrections!=corrections) {
            swipePreviews.clear();
            swipePreviewGeneration=generation;
            swipePreviewCorrections=corrections;
        }
        swipePreviews.put(category,new ArrayList<>(rows.subList(0,Math.min(PREVIEW_LIMIT,rows.size()))));
        if (dragCategoryPage!=null && dragCategoryTarget==category && swipeTracking) {
            ListView incoming=(ListView)dragCategoryPage.getChildAt(0);
            incoming.setAdapter(new MessageAdapter(false,homeKey(category),swipePreviews.get(category),category));
            ((TextView)dragCategoryPage.getChildAt(1)).setText(inboxEmptyText(category));
        }
    }

    private List<Row> previewRowsFor(Category category,List<Row> available,Set<String> hidden,
            Set<String> filed,Set<String> archivedThreads,CategoryRules rules,int corrections,int seq) {
        List<Row> rows=new ArrayList<>();
        boolean conversations=category==null || category==Category.PERSONAL;
        InboxProjection projection=new InboxProjection(rows,conversations,ConversationPrefs.pinnedThreads(this));
        int position=0;
        for (Row row:available) {
            if (seq!=revision) return Collections.emptyList();
            if (!visibleInInbox(row,hidden,filed,archivedThreads)) continue;
            if (category!=null && !inCategory(row,category,rules,corrections,position++)) continue;
            projection.add(row);
            if (!conversations && rows.size()>=PREVIEW_LIMIT) break;
        }
        projection.finish();
        return new ArrayList<>(rows.subList(0,Math.min(PREVIEW_LIMIT,rows.size())));
    }

    private void warmSwipePreviews(Category selected,List<Row> available,Set<String> hidden,
            Set<String> filed,Set<String> archivedThreads,int corrections,int generation,int seq) {
        int current=Arrays.asList(INBOX_FILTERS).indexOf(selected);
        CategoryRules rules=new CategoryRules(categoryChoices);
        for (int neighbor:new int[]{current-1,current+1}) {
            if (neighbor<0 || neighbor>=INBOX_FILTERS.length || seq!=revision) continue;
            Category category=INBOX_FILTERS[neighbor];
            List<Row> preview=previewRowsFor(category,available,hidden,filed,archivedThreads,rules,corrections,seq);
            if (seq!=revision) return;
            runOnUiThread(() -> {
                if (resumed && !isDestroyed()) cacheSwipePreview(category,preview,generation,corrections);
            });
        }
    }

    // Count before grouping by thread. Personal and Important can overlap a purpose.
    private void countUnread(List<Row> available, Set<String> hidden, Set<String> filed,
                             Set<String> archivedThreads, CategoryRules rules, int version, int generation, int seq) {
        restorePredictions();
        int[] totals=new int[Category.values().length+1];
        java.util.function.Consumer<Row> count=row -> {
            if (!row.unread || !visibleInInbox(row,hidden,filed,archivedThreads)) return;
            Category automatic=classify(row,totals[0]++);
            if (rules.starred(row)) totals[indexOf(Category.IMPORTANT)]++;
            Category correction=correctionFor(row,rules,version);
            if (rules.personal(row,correction)) totals[indexOf(Category.PERSONAL)]++;
            Category purpose=rules.resolved(row,automatic,correction);
            if (purpose!=Category.PERSONAL) totals[indexOf(purpose)]++;
        };
        if (available==null) SmsRepository.unread(this,() -> seq!=revision,count);
        else for (Row row:available) {
            if (seq!=revision) return;
            count.accept(row);
        }
        if (seq!=revision) return;
        runOnUiThread(() -> {
            if (seq!=revision || generation!=inboxGeneration || chips==null || !resumed) return;
            countedGeneration=generation;
            if (Arrays.equals(totals,unreadTotals)) return;
            unreadTotals=totals;
            HorizontalScrollView strip=(HorizontalScrollView)chips.getParent();
            boolean keepVisible=strip.getScrollX()==0 && filter!=null;
            styleFilters();
            if (keepVisible) strip.post(() -> { if (strip.isAttachedToWindow()) revealFilter(strip,false); });
        });
        // Publish the counts first, then prepare predictions for subsequent category swipes.
        if (available!=null) {
            int index=0;
            for (Row row:available) {
                if (seq!=revision) return;
                if (!row.unread && visibleInInbox(row,hidden,filed,archivedThreads)) classify(row,index);
                if (++index>=InboxCategoryCache.LIMIT) break;
            }
        }
        if (seq!=revision) return;
        predictions.publish();
        if (seq == revision && (predictions.dirty() || !Arrays.equals(totals, savedCategoryTotals))
                && Messages.isDefault(this) && granted(Manifest.permission.READ_SMS)
                && InboxCategoryCache.write(this, totals, predictions.snapshot())) {
            predictions.saved();
            savedCategoryTotals = totals;
        }
    }
    private void cancelCategoryWork() {
        if (pendingCategoryWork != null) {
            handler.removeCallbacks(pendingCategoryWork);
            pendingCategoryWork = null;
        }
    }

    private void classifyInboxAfterStartup(List<Row> available, Set<String> hidden,
            Set<String> filed, Set<String> archivedThreads,Category selected,boolean headersOnly,
            int version, int generation, int seq) {
        cancelCategoryWork();
        Runnable task = () -> {
            pendingCategoryWork = null;
            if (!resumed || seq != revision || generation != inboxGeneration) return;
            reader.execute(() -> {
                try {
                    List<Row> input=headersOnly ? SmsRepository.snapshot(this,() -> seq!=revision) : available;
                    if (seq!=revision) return;
                    if (headersOnly && input!=null) handler.post(() -> {
                        if (seq==revision && generation==inboxGeneration) inboxRows=input;
                    });
                    countUnread(input,hidden,filed,archivedThreads,new CategoryRules(categoryChoices),version,generation,seq);
                    if (input!=null && seq==revision)
                        warmSwipePreviews(selected,input,hidden,filed,archivedThreads,version,generation,seq);
                } catch (RuntimeException unavailable) { android.util.Log.w("PrismSMS","Category update deferred"); }
            });
        };
        if (SystemClock.uptimeMillis() >= categoriesAfter) {
            task.run();
        } else {
            pendingCategoryWork = task;
            handler.postAtTime(task, categoriesAfter);
        }
    }

    private void showCachedPreview(int seq, int generation, Set<String> hidden, Set<String> filed, Set<String> archivedThreads) {
        List<Row> rows = InboxPreview.read(this);
        if (rows.isEmpty()) return;
        rows.removeIf(row -> !visibleInInbox(row, hidden, filed, archivedThreads));
        if (rows.isEmpty()) return;
        runOnUiThread(() -> {
            if (seq != revision || generation != inboxGeneration || !resumed || list == null || scopeReady
                    || !Messages.isDefault(this) || !granted(Manifest.permission.READ_SMS)) return;
            showingDiskPreview = true;
            list.setAdapter(new MessageAdapter(false, homeKey(), rows));
        });
    }

    private void showUnreadTotal(int total) {
        if (chips == null || total == unreadTotals[0]) return;
        unreadTotals = unreadTotals.clone();
        unreadTotals[0] = total;
        styleFilters();
    }

    private void showSavedUnreadTotals(int seq) {
        InboxCategoryCache.Snapshot saved = InboxCategoryCache.read(this, false);
        runOnUiThread(() -> {
            if (seq != revision || !resumed || chips == null
                    || !Messages.isDefault(this) || !granted(Manifest.permission.READ_SMS)) return;
            showedSavedTotals = true;
            if (saved == null) return;
            unreadTotals = saved.totals;
            styleFilters();
        });
    }

    private void load() {
        if (!resumed || list == null) return;
        handler.removeCallbacks(refresh);
        cancelCategoryWork();
        final int seq = ++revision;
        final boolean chat = chatting;
        final int generation = inboxGeneration;
        final int decisions = correctionVersion;
        final List<Row> snapshot = chat ? null : inboxRows;
        final boolean count = !chat && chips != null && countedGeneration != generation;
        final long id = thread;
        final String who = address;
        final Category selected = filter;
        final String needle = query.toLowerCase(Locale.ROOT);
        final long since = days == 0 ? Long.MIN_VALUE : System.currentTimeMillis() - DAYS[days]*86400000L;
        final boolean matchesOnly = !chat && searching();
        final int dir = direction;
        final boolean all = !chat && selected == null && !matchesOnly;
        final boolean showDisk = all && filterMotionDirection == 0
            && !triedDiskPreview && list.getAdapter() == null;
        final boolean showCounts = !chat && chips != null && !showedSavedTotals;
        final boolean saveDisk = all && savedPreviewGeneration != generation;
        if (showDisk) triedDiskPreview = true;

        reader.execute(() -> {
            List<Row> rows = new ArrayList<>();
            Set<String> hidden = Mailbox.bin(this).getAll().keySet();
            Set<String> filed = archivedMessages.getAll().keySet();
            Set<String> archivedThreads = archived.getAll().keySet();
            List<Row> candidates = new ArrayList<>();
            boolean conversations=all || (!chat && !matchesOnly && selected==Category.PERSONAL);
            boolean headersOnly=all && snapshot==null;
            InboxProjection projection=new InboxProjection(rows,conversations,
                conversations ? ConversationPrefs.pinnedThreads(this) : Collections.emptySet());
            boolean categorize = !chat && selected != null;
            CategoryRules rules = categorize ? new CategoryRules(categoryChoices) : null;
            SmsRepository.Snapshot cache=new SmsRepository.Snapshot();
            String where = chat ? (id >= 0 ? "thread_id=?" : "address=?") : null;
            String[] args = chat ? new String[]{id >= 0 ? Long.toString(id) : who} : null;
            if (showCounts) showSavedUnreadTotals(seq);
            if (showDisk) showCachedPreview(seq, generation, hidden, filed, archivedThreads);
            int unread = 0;
            try (Cursor c=snapshot!=null ? null : SmsRepository.query(this,headersOnly,where,args,chat)) {
                int position=0,index=0;
                while (c!=null ? c.moveToNext() : index<snapshot.size()) {
                    if (seq!=revision) return;
                    Row row=c!=null ? SmsRepository.read(c,headersOnly) : snapshot.get(index++);
                    if (chat && !ChatRoute.same(this,who,row.address)) {
                        runOnUiThread(() -> {
                            if (seq!=revision || !resumed) return;
                            inbox(); toast("The sender changed. Open the conversation again.");
                        });
                        return;
                    }
                    if (!chat && !headersOnly && snapshot==null) cache.add(row);
                    if (chat ? hidden.contains(row.key()) || filed.contains(row.key())
                            : !visibleInInbox(row, hidden, filed, archivedThreads)) continue;
                    if (!chat && row.unread) unread++;
                    if (matchesOnly && !Mailbox.matches(row.address,row.body,row.date,row.type,needle,since,dir)) continue;
                    if (categorize && !inCategory(row,selected,rules,decisions,position++)) continue;
                    candidates.add(conversations && !headersOnly ? row.identity() : row);
                    projection.add(row);
                }
                if (seq!=revision) return;
                if (headersOnly) projection.loadPreviewBodies(this);
                projection.finish();
            } catch (RuntimeException e) {
                runOnUiThread(() -> {
                    if (seq!=revision) return;
                    if (!chat && filterMotionDirection!=0 && chips!=null) {
                        filter=displayedFilter;
                        filterMotionDirection=0;
                        syncBack(); styleFilters();
                        revealFilter((HorizontalScrollView)chips.getParent(),true);
                    } else if (empty!=null) {
                        empty.setText("Unable to load messages");
                    }
                    toast("Unable to read messages. Check SMS access.");
                }); return;
            }
            if (chat && who!=null && !who.isEmpty()) {
                try {
                    String recipientKey=Mailbox.senderKey(this,who);
                    for (ScheduledMessages.Item item:ScheduledMessages.all(this)) {
                        if (recipientKey.equals(Mailbox.senderKey(this,item.address))) {
                            if (item.outboxId>=0) rows.removeIf(r -> r.messageId==item.outboxId && r.date==item.outboxDate
                                && (r.type==Telephony.Sms.MESSAGE_TYPE_FAILED || r.type==Telephony.Sms.MESSAGE_TYPE_OUTBOX));
                            rows.add(new Row(id,item));
                        }
                    }
                } catch (RuntimeException unavailable) {
                    android.util.Log.w("PrismSMS","Scheduled chat messages unavailable",unavailable);
                }
            }
            final int totalUnread=unread;
            List<Row> available=chat || headersOnly ? null : snapshot!=null ? snapshot : cache.rows;
            boolean keepSnapshot=available!=null;
            runOnUiThread(() -> {
                if (seq != revision || !resumed || !NotificationPrivacy.canRead(this)) return;
                showingDiskPreview = false;
                scope = candidates; scopeReady = true;
                boolean changingFilter=!chat && filterMotionDirection!=0;
                if (!chat) {
                    if (!changingFilter) empty.setText(inboxEmptyText());
                    homeFresh=generation==inboxGeneration;
                    inboxRows=homeFresh && keepSnapshot ? available : null;
                    showUnreadTotal(totalUnread);
                    if (!matchesOnly && keepSnapshot) cacheSwipePreview(selected,rows,generation,decisions);
                }
                if (selecting()) {
                    Map<String,Row> refreshed = new HashMap<>();
                    for (Row r : rows) if (picked.containsKey(pickKey(r))) refreshed.put(pickKey(r),r);
                    picked.keySet().retainAll(refreshed.keySet());
                    picked.putAll(refreshed);
                }
                int first = changingFilter ? 0 : list.getFirstVisiblePosition();
                int offset = changingFilter || list.getChildCount()==0 ? 0 : list.getChildAt(0).getTop()-list.getPaddingTop();
                boolean atEnd = list.getLastVisiblePosition() >= list.getCount()-1;
                String key = chat ? null : homeKey();
                MessageAdapter adapter = list.getAdapter() instanceof MessageAdapter ? (MessageAdapter)list.getAdapter() : null;
                if (changingFilter) {
                    slideCategoryContent(rows,key);
                } else if (adapter != null && adapter.chat == chat && Objects.equals(adapter.key,key)) {
                    // At the top, let new messages appear. Preserve the anchor while browsing older rows.
                    boolean atTop = first == 0 && offset >= -list.getPaddingTop()
                        && (adapter.rows != homePreview || previewFirst == 0);
                    if (!chat && !atTop && first < adapter.getCount()) {
                        Row anchor = adapter.getItem(first);
                        for (int i=0;i<rows.size();i++) {
                            Row candidate=rows.get(i);
                            if (candidate.messageId==anchor.messageId || (threadInbox() && candidate.thread==anchor.thread)) {
                                first=i; break;
                            }
                        }
                    }
                    adapter.rows=rows; adapter.notifyDataSetChanged();
                } else list.setAdapter(new MessageAdapter(chat,key,rows));
                if (selectionControls != null && selectionControls.getVisibility() == View.VISIBLE) updateControls();
                if (chat && scrollToMessage >= 0) {
                    for (int i=0; i<rows.size(); i++) {
                        if (rows.get(i).messageId == scrollToMessage) { list.setSelectionFromTop(i,dp(8)); break; }
                    }
                    scrollToMessage = -1;
                } else if (chat && atEnd) list.setSelection(Math.max(0,rows.size()-1));
                else if (!changingFilter) list.setSelectionFromTop(first,offset);
                if (chat && id >= 0) readConversation(id,rows);
                if (homeFresh && count) {
                    classifyInboxAfterStartup(available, hidden, filed, archivedThreads,
                        selected,headersOnly,decisions, generation, seq);
                }
            });
            if (saveDisk && seq == revision && Messages.isDefault(this) && granted(Manifest.permission.READ_SMS)
                    && InboxPreview.write(this, rows)) {
                runOnUiThread(() -> {
                    if (generation == inboxGeneration) savedPreviewGeneration = generation;
                });
            }
            if (!chat && !matchesOnly && keepSnapshot && !count && seq==revision
                    && SystemClock.uptimeMillis()>=categoriesAfter)
                warmSwipePreviews(selected,available,hidden,filed,archivedThreads,decisions,generation,seq);
        });
    }
    private void readConversation(long id,List<Row> rows) {
        long through = rows.stream().filter(r -> r.unread).mapToLong(r -> r.messageId).max().orElse(-1);
        if (through < 0) return;
        // Back can restore this preview before Android delivers the provider change.
        for (Row row : homePreview) if (row.thread == id) { row.unread=false; row.unreadCount=0; }
        invalidateSms();
        reader.execute(() -> {
            if (!Messages.markRead(this,id,through)) runOnUiThread(() -> {
                if (resumed && !isDestroyed()) toast("Could not mark messages as read");
            });
        });
    }
    // Both children share the same slot. INVISIBLE keeps its measured height, including
    // on devices using larger fonts, so the first list row stays in place.
    private void installControls(View normal,boolean chat) {
        normalControls = normal;
        FrameLayout slot = new FrameLayout(this);
        selectionControls = box(true);
        selectionControls.setGravity(Gravity.CENTER_VERTICAL);
        pad(selectionControls,chat ? 16 : 12,chat ? 18 : 6);
        slot.addView(normal,new FrameLayout.LayoutParams(-1,-2,Gravity.CENTER_VERTICAL));
        slot.addView(selectionControls,new FrameLayout.LayoutParams(-1,-2,Gravity.CENTER_VERTICAL));
        selectionControls.setVisibility(View.INVISIBLE);
        root.addView(slot);
    }

    private boolean threadInbox() { return threadInbox(filter); }
    private boolean threadInbox(Category category) {
        return page == Page.MESSAGES && !chatting && (category == null || category==Category.PERSONAL) && !searching();
    }

    private String pickKey(Row row) {
        return threadInbox() ? "thread:" + row.thread : row.key();
    }

    private void updateControls() {
        syncBack();
        if (selectionControls == null) return;
        header.invalidate();
        normalControls.setVisibility(selecting() ? View.INVISIBLE : View.VISIBLE);
        selectionControls.setVisibility(selecting() ? View.VISIBLE : View.INVISIBLE);
        selectionControls.removeAllViews();
        if (composeButton != null) composeButton.setVisibility(selecting() ? View.INVISIBLE : View.VISIBLE);
        if (!selecting()) return;
        String count = picked.size() + " selected";
        if (chatting) {
            selectionControls.addView(icon(R.drawable.ic_back,"Exit selection",fg,Color.TRANSPARENT,this::endSelection));
            TextView title = label(count,16,fg); title.setSingleLine(); flex(selectionControls,title,true);
            selectionControls.addView(icon(R.drawable.ic_copy,"Copy selected messages",accent,surface,
                () -> copyMessages(new ArrayList<>(picked.values()))));
            selectionControls.addView(icon(R.drawable.ic_forward,"Forward selected messages",accent,surface,
                () -> forward(new ArrayList<>(picked.values()))));
        } else {
            CheckBox master = new CheckBox(this);
            boolean all = scopeReady && picked.size() == list.getCount();
            master.setEnabled(scopeReady); master.setChecked(all); master.setText(count);
            master.setTextSize(14); master.setTextColor(fg); master.setSingleLine();
            master.setMinHeight(dp(48));
            master.setButtonTintList(android.content.res.ColorStateList.valueOf(accent));
            master.setContentDescription(count + (all ? ", deselect all" : ", select all"));
            master.setOnClickListener(v -> {
                picked.clear();
                if (!all) for (int i = 0; i < list.getCount(); i++) {
                    Row r = (Row)list.getItemAtPosition(i);
                    picked.put(pickKey(r),r);
                }
                selectionChanged();
            });
            flex(selectionControls,master,true);
            ImageButton more = icon(R.drawable.ic_more,"More selection actions",fg,Color.TRANSPARENT,() -> {});
            more.setOnClickListener(v -> {
                List<Row> targets = new ArrayList<>(picked.values());
                List<MenuAction> actions = new ArrayList<>();
                if (!targets.isEmpty()) actions.add(new MenuAction(threadInbox() ? "Copy latest SMS" : "Copy",
                    R.drawable.ic_copy,() -> copyMessages(targets)));
                if (targets.size()==1) {
                    actions.add(new MenuAction("Change category",R.drawable.ic_label,() -> {
                        endSelection(); changeCategory(targets.get(0));
                    }));
                    actions.add(starAction(targets.get(0)));
                }
                actions.add(new MenuAction("Exit selection",R.drawable.ic_back,this::endSelection));
                roundedMenu(more,actions);
            });
            selectionControls.addView(more);
        }
        ImageButton trash = icon(R.drawable.ic_delete,threadInbox() ? "Delete selected conversations" : "Delete selected messages",
            accent,surface,this::deleteSelection);
        trash.setEnabled(!threadInbox() || scopeReady);
        trash.setAlpha(trash.isEnabled() ? 1f : 0.4f);
        selectionControls.addView(trash);
    }

    private void selectionChanged() {
        updateControls();
        if (list != null && list.getAdapter() instanceof BaseAdapter) {
            int first = list.getFirstVisiblePosition();
            int top = list.getChildCount() == 0 ? 0 : list.getChildAt(0).getTop() - list.getPaddingTop();
            ((BaseAdapter) list.getAdapter()).notifyDataSetChanged();
            list.setSelectionFromTop(first,top);
        }
    }

    private void endSelection() {
        if (!selecting()) return;
        picked.clear(); selectionChanged();
    }

    private void toggle(Row row) {
        if (!chatting && list != null && list.getAdapter() instanceof MessageAdapter
                && !homeKey().equals(((MessageAdapter)list.getAdapter()).key)) return;
        String key = pickKey(row);
        if (picked.remove(key) == null) picked.put(key,row);
        selectionChanged();
    }

    private void messageMenu(View anchor,Row row) {
        List<Row> one=Collections.singletonList(row);
        roundedMenu(anchor,Arrays.asList(
            new MenuAction("Forward",R.drawable.ic_forward,() -> forward(one)),
            new MenuAction("Select text",R.drawable.ic_select_text,() -> selectText(row)),
            new MenuAction("Copy",R.drawable.ic_copy,() -> copyMessages(one)),
            new MenuAction("Change category",R.drawable.ic_label,() -> changeCategory(row)),
            new MenuAction(SmsReminders.has(this,row.key()) ? "Change reminder" : "Remind me",R.drawable.ic_reminder,() -> remind(row)),
            starAction(row),
            new MenuAction("Archive message",R.drawable.ic_archive,() -> archiveMessage(row)),
            new MenuAction("Delete",R.drawable.ic_delete,() -> confirmDelete(one,false))));
    }

    private static final class MenuAction {
        final String title;
        final int glyph;
        final Runnable run;
        MenuAction(String title,int glyph,Runnable run) {
            this.title=title; this.glyph=glyph; this.run=run;
        }
    }

    private void roundedMenu(View anchor,List<MenuAction> actions) {
        ListPopupWindow menu = new ListPopupWindow(this);
        menu.setAnchorView(anchor); menu.setModal(true);
        menu.setInputMethodMode(ListPopupWindow.INPUT_METHOD_NOT_NEEDED);
        menu.setWidth(Math.min(dp(272),root.getWidth()-dp(24)));
        menu.setDropDownGravity(Gravity.END);
        GradientDrawable panel=shape(sheetColor(),24);
        menu.setBackgroundDrawable(panel); menu.setAnimationStyle(R.style.MessageMenuMotion);
        menu.setAdapter(new ArrayAdapter<MenuAction>(this,android.R.layout.simple_list_item_1,actions) {
            @Override public boolean areAllItemsEnabled() { return false; }
            @Override public boolean isEnabled(int position) { return getItem(position).run!=null; }
            @Override public View getView(int position,View old,ViewGroup parent) {
                MenuAction action=getItem(position);
                TextView item=label(action.title,16,fg);
                item.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
                item.setMinHeight(dp(48));
                pad(item,16,8);
                android.graphics.drawable.Drawable glyph=getDrawable(action.glyph).mutate();
                glyph.setBounds(0,0,dp(20),dp(20)); glyph.setTint(fg);
                item.setCompoundDrawablesRelative(glyph,null,null,null);
                item.setCompoundDrawablePadding(dp(14));
                item.setEnabled(isEnabled(position));
                if (!item.isEnabled()) item.setAlpha(0.5f);
                return item;
            }
        });
        menu.setOnItemClickListener((parent,view,position,id) -> {
            menu.dismiss();
            Runnable run=actions.get(position).run;
            if (run!=null) run.run();
        });
        menu.show();
        ListView items=menu.getListView(); items.setDivider(null);
        items.setBackground(shape(sheetColor(),24)); items.setClipToOutline(true); pad(items,6,8);
        menu.show();
    }

    private int sheetColor() { return dark ? mix(surface,accent,.14f) : 0xffe2e5ee; }

    private Dialog readingSheet(String title,String detail,View body,String action,Runnable proceed) {
        Dialog sheet=new Dialog(this);
        sheet.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout panel=box(false); pad(panel,20,18); panel.setBackground(shape(sheetColor(),26));
        TextView heading=label(title,22,fg); heading.setTypeface(Typeface.DEFAULT,Typeface.BOLD); panel.addView(heading);
        TextView context=label(detail,14,muted); pad(context,0,8); panel.addView(context);
        ScrollView scroll=new ScrollView(this) {
            @Override protected void onMeasure(int width,int height) {
                int max=Math.min(MeasureSpec.getSize(height),(int)(root.getHeight()*0.5f));
                super.onMeasure(width,MeasureSpec.makeMeasureSpec(max,MeasureSpec.AT_MOST));
            }
        };
        scroll.setBackground(shape(bg,16)); scroll.addView(body); panel.addView(scroll);
        LinearLayout buttons=box(true); buttons.setGravity(Gravity.END); pad(buttons,0,8);
        if (proceed!=null) {
            Button cancel=button("Cancel",sheet::dismiss);
            textAction(cancel,accent); buttons.addView(cancel);
        }
        Button confirm=button(action,() -> { sheet.dismiss(); if (proceed!=null) proceed.run(); });
        LinearLayout.LayoutParams params=new LinearLayout.LayoutParams(-2,-2); params.setMarginStart(dp(8));
        buttons.addView(confirm,params); panel.addView(buttons);
        sheet.setContentView(panel); Window window=sheet.getWindow(); secure(window);
        window.setBackgroundDrawableResource(android.R.color.transparent);
        window.setWindowAnimations(R.style.MessageMenuMotion);
        window.setLayout(Math.min(root.getWidth()-dp(24),dp(460)),-2);
        showDialogWindow(sheet); return sheet;
    }

    private TextView selectable(String text,int size) {
        TextView field=new TextView(this) {
            @Override public boolean onTextContextMenuItem(int action) {
                if (action!=android.R.id.copy) return super.onTextContextMenuItem(action);
                int a=getSelectionStart(),b=getSelectionEnd();
                if (a<0 || b<0 || a==b) return false;
                copySensitive(getText().subSequence(Math.min(a,b),Math.max(a,b)).toString());
                clearFocus();
                return true;
            }
        };
        field.setText(text); field.setTextColor(fg); field.setTextSize(size);
        field.setTextIsSelectable(true);
        return field;
    }

    private void selectText(Row row) {
        TextView text=selectable(row.body,18); pad(text,16,16);
        text.setLineSpacing(dp(3),1f);
        readingSheet("Select text",senderName(row.address)+" · Long-press and drag the handles",
            text,"Done",null);
    }

    private void previewLink(String url) {
        java.net.URI parsed=Reading.webAddress(url);
        if (parsed==null) { toast("This web address cannot be opened"); return; }
        String target=parsed.toASCIIString();
        TextView link=selectable(target,15); link.setTextDirection(View.TEXT_DIRECTION_LTR);
        pad(link,14,12);
        readingSheet("Open website?",parsed.getHost(),link,"Open browser",() -> {
            Uri uri=Uri.parse(target);
            Intent browser=Intent.makeMainSelectorActivity(Intent.ACTION_MAIN,Intent.CATEGORY_APP_BROWSER);
            browser.setAction(Intent.ACTION_VIEW); browser.setData(uri);
            try { startActivity(browser); }
            catch (ActivityNotFoundException missing) {
                try { startActivity(new Intent(Intent.ACTION_VIEW,uri).addCategory(Intent.CATEGORY_BROWSABLE)); }
                catch (ActivityNotFoundException unavailable) { toast("No browser is available"); }
            }
        });
    }

    private String joinedBodies(List<Row> rows) {
        ArrayList<Row> sorted = new ArrayList<>(rows);
        sorted.sort(Comparator.comparingLong((Row r) -> r.date).thenComparingLong(r -> r.messageId));
        ArrayList<String> bodies = new ArrayList<>();
        for (Row r : sorted) bodies.add(r.body);
        return TextUtils.join("\n\n",bodies);
    }

    private void forward(List<Row> rows) {
        String text = joinedBodies(rows);
        if (text.length() > 60000) { toast("Select fewer messages to forward in one draft."); return; }
        Runnable compose = () -> {
            endSelection();
            enterComposer("",-1,text);
            screen(); recipient.requestFocus();
        };
        if (!drafts.text(Drafts.NEW).isEmpty()) {
            AlertDialog dialog=new AlertDialog.Builder(this).setMessage("Replace the unsent draft in New message with the selected messages?")
                .setNegativeButton("Cancel",null).setPositiveButton("Replace draft",(d,w) -> compose.run()).create();
            showRoundedDialog(dialog,false);
        } else compose.run();
    }

    private void copyMessages(List<Row> rows) {
        String text;
        if (rows.size()==1) text=rows.get(0).body;
        else {
            List<Row> ordered=new ArrayList<>(rows);
            ordered.sort(Comparator.comparingLong((Row r)->r.date).thenComparingLong(r->r.messageId));
            java.text.DateFormat format=java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM,java.text.DateFormat.SHORT);
            List<String> blocks=new ArrayList<>();
            for (Row row:ordered) {
                String author=row.type==Telephony.Sms.MESSAGE_TYPE_INBOX ? senderName(row.address) : "You";
                blocks.add(author+" · "+format.format(new Date(row.date))+"\n"+row.body);
            }
            text=TextUtils.join("\n\n─────\n\n",blocks);
        }
        if (copySensitive(text)) endSelection();
    }

    private boolean copySensitive(String text) {
        if (!NotificationPrivacy.canRead(this) || !NotificationPrivacy.unlocked(this)) return false;
        if (text.length() > 120000) { toast("Select fewer messages to copy at once."); return false; }
        ClipData clip = ClipData.newPlainText("SMS",text);
        PersistableBundle extras = new PersistableBundle();
        extras.putBoolean("android.content.extra.IS_SENSITIVE",true);
        clip.getDescription().setExtras(extras);
        getSystemService(android.content.ClipboardManager.class).setPrimaryClip(clip);
        if (Build.VERSION.SDK_INT < 33) toast("Copied");
        return true;
    }

    private void deleteSelection() {
        if (!threadInbox()) {
            confirmDelete(new ArrayList<>(picked.values()),false);
            return;
        }
        if (!scopeReady) return;
        // Freeze membership before confirming. New arrivals must stay in the inbox.
        List<Row> messages = new ArrayList<>();
        for (Row r : scope) if (picked.containsKey(pickKey(r))) messages.add(r);
        confirmDelete(messages,true);
    }

    private String messageCount(int n) { return n == 1 ? "1 message" : n + " messages"; }

    private void confirmDelete(List<Row> rows,boolean conversations) {
        if (rows.isEmpty()) return;
        Set<Long> threads = new HashSet<>();
        if (conversations) for (Row row : rows) threads.add(row.thread);
        String count = conversations ? (threads.size() == 1 ? "1 conversation" : threads.size() + " conversations")
            : messageCount(rows.size());
        String archivedKey = String.valueOf(rows.get(0).thread);
        boolean emptyArchive = chatting && archived.contains(archivedKey) && scopeReady && rows.size() == scope.size();
        boolean leavingChat = chatting && (conversations || emptyArchive);
        LinearLayout panel=box(false); pad(panel,20,16);
        TextView title=label("Move " + count + " to Bin?",19,fg);
        title.setTextColor(fg);
        title.setTypeface(Typeface.create("sans-serif-medium",Typeface.NORMAL));
        title.setGravity(Gravity.END);
        title.setPaddingRelative(0,0,dp(14),0);
        title.setAccessibilityHeading(true);
        panel.addView(title,new LinearLayout.LayoutParams(-1,-2));
        LinearLayout actions=box(true); actions.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        boolean stack=getResources().getConfiguration().fontScale>=1.5f
            || (getResources().getConfiguration().screenWidthDp<340
                && getResources().getConfiguration().fontScale>=1.25f);
        if (stack) actions.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams actionRow=new LinearLayout.LayoutParams(-1,-2);
        actionRow.topMargin=dp(10); panel.addView(actions,actionRow);
        AlertDialog dialog=new AlertDialog.Builder(this).setView(panel).create();
        Button cancel=button("Cancel",dialog::dismiss); textAction(cancel,accent);
        LinearLayout.LayoutParams cancelParams=new LinearLayout.LayoutParams(-2,dp(48));
        if (stack) cancelParams.gravity=Gravity.END;
        actions.addView(cancel,cancelParams);
        Button move=button("Move to Bin",() -> {
            dialog.dismiss();
            endSelection();
            reader.execute(() -> {
                boolean moved = Mailbox.move(this,rows,conversations);
                if (moved && emptyArchive) archived.edit().remove(archivedKey).apply();
                runOnUiThread(() -> {
                    if (isDestroyed()) return;
                    toast(moved ? "Moved to Bin" : "Could not save to Bin");
                    if (!moved) return;
                    homeFresh = false; previewKey = null;
                    if (leavingChat && chatting && rows.get(0).thread == thread) inbox();
                    else if (page == Page.ARCHIVE) screen();
                    else load();
                });
            });
        });
        move.setTextColor(dangerInk());
        move.setBackground(buttonSurface(destructiveFill(),18));
        LinearLayout.LayoutParams moveParams=new LinearLayout.LayoutParams(-2,dp(48));
        if (stack) { moveParams.gravity=Gravity.END; moveParams.topMargin=dp(2); }
        else moveParams.setMarginStart(dp(8));
        actions.addView(move,moveParams);
        showRoundedDialog(dialog,false);
    }

    private int destructiveFill() {
        return amoled ? 0xff363636 : dark ? 0xff562d37 : 0xffffe2e6;
    }

    private void showRoundedDialog(AlertDialog dialog, boolean destructive) {
        Window window = dialog.getWindow(); secure(window);
        window.setBackgroundDrawable(new android.graphics.drawable.InsetDrawable(shape(sheetColor(),26),dp(16)));
        window.setWindowAnimations(R.style.MessageMenuMotion);
        showDialogWindow(dialog);
        window.setLayout(Math.min(getResources().getDisplayMetrics().widthPixels-dp(32),dp(420)),
            WindowManager.LayoutParams.WRAP_CONTENT);
        TextView message=dialog.findViewById(android.R.id.message);
        if (message!=null) message.setLineSpacing(dp(2),1f);
        compactDialogButtons(dialog);
        Button cancel = dialog.getButton(AlertDialog.BUTTON_NEGATIVE);
        if (cancel!=null) textAction(cancel,accent);
        Button neutral = dialog.getButton(AlertDialog.BUTTON_NEUTRAL);
        if (neutral!=null) textAction(neutral,accent);
        Button confirm = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        if (confirm == null) return;
        if (destructive) textAction(confirm,dangerInk());
        else {
            confirm.setTextColor(bg);
            confirm.setBackgroundTintList(null);
            confirm.setBackground(buttonSurface(accent,18));
        }
    }

    private void compactDialogButtons(AlertDialog dialog) {
        for (int which : new int[]{AlertDialog.BUTTON_POSITIVE,AlertDialog.BUTTON_NEGATIVE,AlertDialog.BUTTON_NEUTRAL}) {
            Button action=dialog.getButton(which);
            if (action==null) continue;
            action.setAllCaps(false);
            action.setTextSize(14);
            action.setTypeface(Typeface.create("sans-serif-medium",Typeface.NORMAL));
            action.setIncludeFontPadding(true); action.setGravity(Gravity.CENTER);
            action.setSingleLine(true); action.setEllipsize(TextUtils.TruncateAt.END);
            action.setStateListAnimator(null); action.setElevation(0f);
            action.setMinHeight(dp(48)); action.setMinimumHeight(dp(48));
            action.setMinWidth(dp(64)); action.setMinimumWidth(dp(64));
            pad(action,10,8);
        }
    }

    private boolean searching() { return !query.isEmpty() || days != 0 || direction != 0; }

    private void toggleSearch() {
        endSelection();
        if (searchInput != null)
            getSystemService(android.view.inputmethod.InputMethodManager.class)
                .hideSoftInputFromWindow(searchInput.getWindowToken(),0);
        searchOpen = !searchOpen; focusSearch = searchOpen;
        if (!searchOpen) { query = ""; days = 0; direction = 0; }
        screen();
    }

    private void addSearchBar() {
        LinearLayout wrap = box(false); wrap.setPadding(dp(12),0,dp(12),dp(8));
        LinearLayout bar = box(true); bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPaddingRelative(dp(14),dp(4),dp(6),dp(4));
        GradientDrawable pill = shape(surface,30); if (!dark) pill.setStroke(dp(1),accent); bar.setBackground(pill);
        wrap.addView(bar); installControls(wrap,false);
        EditText input = new EditText(this); searchInput = input;
        input.setSingleLine(); input.setTextSize(16); input.setTextColor(fg); input.setHintTextColor(muted);
        input.setBackgroundColor(Color.TRANSPARENT);
        input.setHint(filter == null ? "Search SMS" : "Search " + filter.label); input.setText(query);
        input.setContentDescription("Search sender or message"); input.setSelection(input.length());
        input.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH);
        input.setOnEditorActionListener((v,action,event) -> {
            if (action != android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH) return false;
            handler.removeCallbacks(refresh); load();
            getSystemService(android.view.inputmethod.InputMethodManager.class)
                .hideSoftInputFromWindow(input.getWindowToken(),0); return true;
        });
        input.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s,int start,int count,int after) {}
            public void afterTextChanged(Editable e) {}
            public void onTextChanged(CharSequence s,int start,int before,int count) {
                query = s.toString(); revision++;
                if (empty != null) empty.setText(inboxEmptyText());
                handler.removeCallbacks(refresh); handler.postDelayed(refresh,150);
            }
        });
        flex(bar,input,true);
        addSearchFilter(bar,R.drawable.ic_clock,"Time period",WINDOWS,days,index -> days = index);
        addSearchFilter(bar,R.drawable.ic_direction,"Direction",DIRECTIONS,direction,index -> direction = index);
        if (focusSearch) {
            focusSearch = false;
            if (android.animation.ValueAnimator.areAnimatorsEnabled()) {
                threadProgress = 0f;
                android.animation.ValueAnimator reveal = android.animation.ValueAnimator.ofFloat(0f,1f);
                reveal.setDuration(getResources().getInteger(R.integer.transition_ms));
                reveal.setInterpolator(new android.view.animation.DecelerateInterpolator());
                reveal.addUpdateListener(a -> {
                    threadProgress = (Float)a.getAnimatedValue(); header.invalidate();
                    bar.setAlpha(threadProgress); bar.setTranslationY(-dp(7)*(1-threadProgress));
                });
                reveal.start();
            }
            input.requestFocus(); input.post(() -> {
                if (input.isAttachedToWindow()) getSystemService(android.view.inputmethod.InputMethodManager.class)
                    .showSoftInput(input,android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT);
            });
        } else threadProgress = 1f;
    }

    private void addSearchFilter(LinearLayout bar,int glyph,String title,String[] choices,int initial,
                                 java.util.function.IntConsumer save) {
        ImageButton control = icon(glyph,title,initial == 0 ? fg : accent,tint,() -> {});
        control.setTag(initial);
        control.setContentDescription(title + ", " + choices[initial]);
        control.setSelected(initial != 0);
        control.setOnClickListener(v -> {
            AlertDialog dialog=new AlertDialog.Builder(this).setTitle(title)
            .setSingleChoiceItems(choices,(Integer)control.getTag(),(picker,index) -> {
                save.accept(index); control.setTag(index); control.setSelected(index != 0);
                control.setColorFilter(index == 0 ? fg : accent);
                control.setContentDescription(title + ", " + choices[index]); picker.dismiss();
                if (empty != null) empty.setText(inboxEmptyText());
                handler.removeCallbacks(refresh); load();
            }).setNegativeButton("Cancel",null).create();
            showRoundedDialog(dialog,false);
        });
        bar.addView(control);
    }

    private void settingsActionRow(LinearLayout parent,String title,String detail,Runnable open,
                                   String actionLabel,Runnable action) {
        Configuration config=getResources().getConfiguration();
        boolean compact = open != null && detail == null;
        boolean stack=!compact && (config.screenWidthDp<380 || config.fontScale>1.2f);
        LinearLayout row=box(!stack);
        row.setGravity(stack ? Gravity.START : Gravity.CENTER_VERTICAL);
        row.setBackground(shape(surface,18)); pad(row,14,compact ? 6 : 12);
        LinearLayout text=box(false);
        TextView name=label(title,16,fg);
        name.setMaxLines(compact ? 1 : 2); name.setEllipsize(TextUtils.TruncateAt.END);
        text.addView(name);
        if (detail!=null && !detail.isEmpty()) {
            TextView preview=label(detail,14,muted);
            preview.setMaxLines(2); preview.setEllipsize(TextUtils.TruncateAt.END);
            preview.setPadding(0,dp(4),0,0); text.addView(preview);
        }
        if (open!=null) {
            text.setMinimumHeight(dp(48)); text.setGravity(Gravity.CENTER_VERTICAL);
            text.setOnClickListener(v -> open.run()); text.setFocusable(true);
            text.setContentDescription("Open " + title);
        }
        if (stack) row.addView(text,new LinearLayout.LayoutParams(-1,-2));
        else flex(row,text,true);
        LinearLayout.LayoutParams actionParams=new LinearLayout.LayoutParams(-2,-2);
        if (stack) { actionParams.topMargin=dp(10); actionParams.gravity=Gravity.END; }
        else actionParams.setMarginStart(dp(16));
        Button control=button(actionLabel,action);
        if (compact) {
            control.setTextSize(14); pad(control,12,4);
            actionParams.setMarginStart(dp(10));
        }
        control.setContentDescription(actionLabel + ", " + title);
        row.addView(control,actionParams);
        LinearLayout.LayoutParams itemParams=new LinearLayout.LayoutParams(-1,-2);
        itemParams.topMargin=dp(12); parent.addView(row,itemParams);
    }

    private void blockedPage(LinearLayout content) {
        content.addView(button("Block a number",() -> {
            EditText input = new EditText(this); input.setSingleLine(); input.setHint("Number or SMS sender ID");
            AlertDialog dialog=new AlertDialog.Builder(this).setTitle("Block sender").setView(input).setNegativeButton("Cancel",null)
                .setPositiveButton("Continue",(d,w) -> changeBlock(input.getText().toString().trim(),true)).create();
            showRoundedDialog(dialog,false);
        }));
        ArrayList<String> senders = new ArrayList<>();
        for (Object value : Mailbox.blocked(this).getAll().values()) senders.add(value.toString());
        Collections.sort(senders,String.CASE_INSENSITIVE_ORDER);
        if (senders.isEmpty()) { section(content,"No blocked senders"); return; }
        for (String sender : senders) {
            settingsActionRow(content,sender,null,null,"Unblock",() -> changeBlock(sender,false));
        }
    }

    private void changeBlock(String sender,boolean block) {
        String key = Mailbox.senderKey(this,sender);
        if (key.isEmpty() || sender.length()>100) { toast("Enter a number or sender ID"); return; }
        AlertDialog dialog=new AlertDialog.Builder(this).setTitle((block ? "Block " : "Unblock ") + sender + "?")
            .setMessage(block ? "Prism will discard future SMS from this sender. Existing messages stay in your inbox."
                : "New SMS from this sender will appear again.")
            .setNegativeButton("Cancel",null).setPositiveButton(block ? "Block" : "Unblock",(d,w) -> {
                SharedPreferences.Editor editor = Mailbox.blocked(this).edit();
                if (block) editor.putString(key,sender); else editor.remove(key);
                editor.apply(); toast(block ? "Sender blocked" : "Sender unblocked");
                if (page == Page.BLOCKED) screen();
            }).create();
        showRoundedDialog(dialog,block);
    }

    private void chooseRetention() {
        int retention = Mailbox.period(this);
        AlertDialog.Builder picker=new AlertDialog.Builder(this).setTitle("Keep messages in Bin")
            .setSingleChoiceItems(Mailbox.PERIODS,retention,(d,index) -> {
                d.dismiss();
                Runnable save = () -> reader.execute(() -> {
                    Mailbox.setPeriod(this,index);
                    runOnUiThread(() -> { if (resumed && page==Page.BIN) screen(); });
                });
                if (index < retention && !Mailbox.bin(this).getAll().isEmpty()) {
                    AlertDialog confirm=new AlertDialog.Builder(this).setMessage("Some messages may be deleted now.")
                        .setNegativeButton("Cancel",null).setPositiveButton("Apply", (confirmation,w) -> save.run()).create();
                    showRoundedDialog(confirm,true);
                }
                else save.run();
            }).setNegativeButton("Cancel",null);
        if (binList!=null && binList.getCount()>0)
            picker.setNeutralButton("Empty Bin",(d,w) -> binList.confirmErase(true));
        AlertDialog dialog=picker.create();
        showRoundedDialog(dialog,false);
    }

    private int dangerInk() { return amoled ? Color.WHITE : dark ? 0xffffb7bd : 0xffa5162a; }

    private CheckBox binCheck() {
        CheckBox check = new CheckBox(this);
        android.graphics.drawable.Drawable on = getDrawable(R.drawable.ic_checked_round).mutate();
        GradientDrawable off = shape(Color.TRANSPARENT,6);
        off.setSize(dp(20),dp(20)); off.setStroke(dp(2),accent);
        android.graphics.drawable.StateListDrawable marks = new android.graphics.drawable.StateListDrawable();
        marks.addState(new int[]{android.R.attr.state_checked},on);
        marks.addState(new int[0],new android.graphics.drawable.InsetDrawable(off,dp(2)));
        check.setButtonDrawable(marks);
        check.setButtonTintList(android.content.res.ColorStateList.valueOf(accent));
        check.setMinHeight(dp(48)); check.setPaddingRelative(dp(6),0,0,0);
        return check;
    }

    private void fitBinLabel(TextView label,int maxSp) {
        label.setMaxLines(1);
        label.setEllipsize(TextUtils.TruncateAt.END);
        label.setAutoSizeTextTypeUniformWithConfiguration(12,Math.max(13,maxSp),1,
            android.util.TypedValue.COMPLEX_UNIT_SP);
    }

    private Button binButton(String text,int glyph,boolean destructive,Runnable action) {
        Button control = button(text,action);
        control.setMinimumWidth(0); control.setMinWidth(0); pad(control,10,7);
        fitBinLabel(control,15);
        if (destructive) {
            control.setTextColor(dangerInk());
            control.setBackground(buttonSurface(amoled ? 0xff393939 : dark ? 0xff54242f : 0xffffe6e8,18));
        }
        android.graphics.drawable.Drawable icon = getDrawable(glyph).mutate();
        icon.setBounds(0,0,dp(18),dp(18)); icon.setTint(control.getCurrentTextColor());
        control.setCompoundDrawablesRelative(icon,null,null,null);
        control.setCompoundDrawablePadding(dp(6));
        return control;
    }

    private final class BinList extends BaseAdapter {
        private final TextView title;
        private final Button timer, restore;
        private final ImageButton select, delete;
        private final LinearLayout actions = box(true);
        private final ListView view = new ListView(Main.this);
        private List<BinItem> items = Collections.emptyList();

        BinList(TextView title) {
            this.title = title;
            String duration = Mailbox.PERIODS[Mailbox.period(Main.this)];
            timer = binButton("Keep for " + duration,R.drawable.ic_clock,false,Main.this::chooseRetention);
            android.graphics.drawable.Drawable expand=getDrawable(R.drawable.ic_expand_more).mutate();
            expand.setBounds(0,0,dp(18),dp(18)); expand.setTint(timer.getCurrentTextColor());
            timer.setCompoundDrawablesRelative(timer.getCompoundDrawablesRelative()[0],null,expand,null);
            timer.setContentDescription("Keep messages for " + duration + ". Choose retention or Empty Bin.");
            select = icon(R.drawable.ic_select_messages,"Select messages",accent,surface,() -> {
                if (binWorking || items.isEmpty()) return;
                if (binSelection==null) choose(new HashSet<>());
                else choose(binSelection.size()==items.size() ? null : tokens());
            });
            restore = binButton("Restore",R.drawable.ic_restore,false,() -> changeBin(new HashSet<>(binSelection),false));
            delete = icon(R.drawable.ic_delete,"Delete selected forever",dangerInk(),surface,() -> confirmErase(false));
            pad(actions,18,6); root.addView(actions);
            view.setDivider(null); view.setItemsCanFocus(true);
            view.setPadding(dp(18),0,dp(18),dp(16)); view.setClipToPadding(false);
            controls();
        }

        public int getCount() { return items.size(); }
        public BinItem getItem(int index) { return items.get(index); }
        public long getItemId(int index) { return getItem(index).latest().messageId; }
        public boolean hasStableIds() { return true; }
        public View getView(int index,View old,ViewGroup parent) { return binRow(getItem(index),old); }

        private Set<String> tokens() {
            Set<String> tokens = new HashSet<>();
            for (BinItem item : items) tokens.add(item.token);
            return tokens;
        }

        void show(List<BinItem> loaded) {
            items = loaded;
            if (items.isEmpty()) binSelection = null;
            else if (binSelection != null && !binSelection.isEmpty()) {
                binSelection.retainAll(tokens());
                if (binSelection.isEmpty()) binSelection = null;
            }
            controls();
            if (items.isEmpty()) {
                TextView hint = label("Bin is empty",16,muted);
                hint.setTextColor(muted); hint.setGravity(Gravity.CENTER); flex(root,hint,false);
                return;
            }
            view.setAdapter(this); flex(root,view,false);
        }

        void toggle(BinItem item) {
            if (binWorking) return;
            Set<String> chosen = binSelection == null ? new HashSet<>() : binSelection;
            if (!chosen.add(item.token)) chosen.remove(item.token);
            choose(chosen.isEmpty() ? null : chosen);
        }

        void choose(Set<String> selection) {
            binSelection = selection;
            controls();
            int first = view.getFirstVisiblePosition();
            int offset = view.getChildCount() == 0 ? 0 : view.getChildAt(0).getTop()-view.getPaddingTop();
            notifyDataSetChanged();
            if (first >= 0) view.setSelectionFromTop(first,offset);
        }

        private void controls() {
            int count = binSelection==null ? 0 : binSelection.size();
            title.setText(count>0 ? count + " selected" : "Bin");
            fitBinLabel(title,count>0 ? 22 : 28);
            actions.removeAllViews();
            timer.setEnabled(!binWorking);
            restore.setEnabled(!binWorking && count>0);
            delete.setEnabled(!binWorking && count>0);
            select.setEnabled(!binWorking && !items.isEmpty());
            select.setContentDescription(binSelection==null ? "Select messages"
                : count==items.size() ? "Clear selection" : "Select all messages");
            select.setTooltipText(select.getContentDescription());
            if (count>0) {
                actions.addView(restore,new LinearLayout.LayoutParams(0,-2,1f));
                LinearLayout.LayoutParams erase=new LinearLayout.LayoutParams(dp(48),dp(48));
                erase.setMarginStart(dp(10)); actions.addView(delete,erase);
            } else {
                actions.addView(timer,new LinearLayout.LayoutParams(0,-2,1f));
            }
            LinearLayout.LayoutParams selectSpace=new LinearLayout.LayoutParams(dp(48),dp(48));
            selectSpace.setMarginStart(dp(10)); actions.addView(select,selectSpace);
        }

        private void confirmErase(boolean emptying) {
            // Freeze the scope before opening the dialog, including for Empty Bin.
            Set<String> targets = emptying ? tokens() : new HashSet<>(binSelection);
            if (targets.isEmpty() || binWorking) return;
            String quantity=targets.size()==1 ? "1 item" : targets.size()+" items";
            String heading=emptying ? "Empty Bin?" : "Delete " + quantity + " forever?";
            String explanation=emptying ? "Permanently delete every item in the Bin."
                : targets.size()==1 ? "This item can’t be restored." : "These items can’t be restored.";
            LinearLayout panel=box(false); pad(panel,20,18);
            TextView title=label(heading,19,fg);
            title.setTextColor(fg); title.setTypeface(Typeface.create("sans-serif-medium",Typeface.NORMAL));
            title.setAccessibilityHeading(true);
            panel.addView(title);
            TextView detail=label(explanation,14,muted);
            detail.setTextColor(muted); detail.setLineSpacing(dp(2),1f);
            LinearLayout.LayoutParams detailSpace=new LinearLayout.LayoutParams(-1,-2);
            detailSpace.topMargin=dp(8); panel.addView(detail,detailSpace);
            boolean stack=getResources().getConfiguration().fontScale>=1.5f
                || getResources().getConfiguration().screenWidthDp<340;
            LinearLayout actions=box(!stack); actions.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
            LinearLayout.LayoutParams actionSpace=new LinearLayout.LayoutParams(-1,-2);
            actionSpace.topMargin=dp(14); panel.addView(actions,actionSpace);
            AlertDialog dialog=new AlertDialog.Builder(Main.this).setView(panel).create();
            Button cancel=button("Cancel",dialog::dismiss); textAction(cancel,accent);
            LinearLayout.LayoutParams cancelSpace=new LinearLayout.LayoutParams(-2,dp(48));
            if (stack) cancelSpace.gravity=Gravity.END;
            actions.addView(cancel,cancelSpace);
            Button delete=button(emptying ? "Empty Bin" : "Delete forever",() -> {
                dialog.dismiss(); changeBin(targets,true);
            });
            delete.setTextColor(dangerInk()); delete.setBackground(buttonSurface(destructiveFill(),18));
            LinearLayout.LayoutParams erase=new LinearLayout.LayoutParams(-2,dp(48));
            if (stack) { erase.gravity=Gravity.END; erase.topMargin=dp(4); }
            else erase.setMarginStart(dp(8));
            actions.addView(delete,erase);
            showRoundedDialog(dialog,false);
        }
    }

    private void loadBin(String token,java.util.function.Consumer<List<BinItem>> show) {
        int seq = revision;
        reader.execute(() -> {
            List<BinItem> items;
            try { items = BinItem.load(this,token); }
            catch (RuntimeException unavailable) {
                runOnUiThread(() -> {
                    if (seq == revision && !isDestroyed()) section(root,"Could not open Bin. Check SMS access.");
                });
                return;
            }
            runOnUiThread(() -> { if (seq == revision && !isDestroyed()) show.accept(items); });
        });
    }

    private String binDeadline(BinItem item) {
        Date expires = new Date(Mailbox.expires(item.moved,Mailbox.period(this)));
        return "Will be permanently deleted after "
            + android.text.format.DateFormat.getMediumDateFormat(this).format(expires);
    }

    private void restoreBin(BinItem item) {
        changeBin(Collections.singleton(item.token),false);
    }

    private void changeBin(Set<String> targets,boolean erase) {
        if (binWorking || targets.isEmpty()) return;
        int seq = revision;
        binWorking = true;
        if (binList != null) {
            binList.controls();
            binList.title.setText(erase ? "Deleting…" : "Restoring…");
        }
        reader.execute(() -> {
            int completed;
            try {
                completed = erase ? Mailbox.deletePermanently(this,targets) : Mailbox.restore(this,targets);
            } catch (RuntimeException unavailable) {
                completed = -1;
            }
            int count = completed;
            runOnUiThread(() -> {
                binWorking = false;
                if (isDestroyed()) return;
                homeFresh = false; previewKey = null;
                if (seq != revision) return;
                if (count < 0) toast("Could not finish. Check SMS access and try again.");
                else if (erase && count == 0 && !Messages.isDefault(this)) toast("Set Prism as the default SMS app to delete messages.");
                else if (count == 0) toast(erase ? "Could not delete the selection. Check the Bin." : "Selection no longer available.");
                else if (count != targets.size()) toast((erase ? "Deleted " : "Restored ") + count + " of " + targets.size() + " items.");
                else toast(count + (count == 1 ? " item" : " items") + (erase ? " permanently deleted" : " restored"));
                binSelection = null;
                navigate(Page.BIN);
            });
        });
    }

    private View binRow(BinItem item,View old) {
        Row latest = item.latest();
        String sender = senderName(latest.address);
        boolean editing = binSelection != null;
        boolean checked = editing && binSelection.contains(item.token);
        LinearLayout slot=old instanceof LinearLayout ? (LinearLayout)old : box(false);
        pad(slot,0,6);
        LinearLayout card;
        if (slot.getChildCount()==0) { card=box(false); slot.addView(card); }
        else { card=(LinearLayout)slot.getChildAt(0); card.removeAllViews(); }
        pad(card,16,12);
        GradientDrawable panel = shape(surface,20);
        if (checked && !dark) panel.setStroke(dp(2),accent);
        card.setBackground(new android.graphics.drawable.RippleDrawable(
            android.content.res.ColorStateList.valueOf(0x30888888),panel,shape(Color.WHITE,20)));
        card.setOnLongClickListener(v -> { binList.toggle(item); return true; });
        card.setOnClickListener(v -> {
            if (binWorking) return;
            if (binSelection != null) binList.toggle(item);
            else { reviewToken = item.token; navigate(Page.BIN_REVIEW); }
        });
        card.setSelected(checked);
        card.setFocusable(true);
        LinearLayout top = box(true); top.setGravity(Gravity.CENTER_VERTICAL); card.addView(top);
        TextView name = label(sender,17,fg);
        name.setTypeface(Typeface.DEFAULT_BOLD); name.setSingleLine(); name.setEllipsize(TextUtils.TruncateAt.END);
        flex(top,name,true);
        ImageView arrow = new ImageView(this);
        arrow.setVisibility(editing ? View.INVISIBLE : View.VISIBLE);
        arrow.setImageResource(R.drawable.ic_back); arrow.setRotation(180); arrow.setColorFilter(muted);
        arrow.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        top.addView(arrow,new LinearLayout.LayoutParams(dp(20),dp(20)));
        TextView preview = label(item.conversation ? "Conversation · " + messageCount(item.rows.size())
            : latest.body.replaceAll("\\s+"," ").trim(),15,fg);
        preview.setMaxLines(2); preview.setEllipsize(TextUtils.TruncateAt.END); pad(preview,0,4);
        card.addView(preview);
        LinearLayout footer = box(true); footer.setGravity(Gravity.CENTER_VERTICAL); card.addView(footer);
        TextView deadline = label(binDeadline(item),13,muted);
        deadline.setTextColor(muted); deadline.setPaddingRelative(0,0,dp(10),0); flex(footer,deadline,true);
        String description = (item.conversation ? "conversation with " : "message from ") + sender;
        if (editing) {
            CheckBox check = binCheck();
            check.setChecked(checked);
            check.setContentDescription((checked ? "Deselect " : "Select ") + description);
            check.setOnClickListener(v -> binList.toggle(item));
            FrameLayout target = new FrameLayout(this);
            target.addView(check,new FrameLayout.LayoutParams(dp(48),dp(48),Gravity.END));
            footer.addView(target,new LinearLayout.LayoutParams(dp(88),dp(48)));
        } else {
            Button restore = button("Restore",() -> restoreBin(item));
            pad(restore,8,4); fitBinLabel(restore,15);
            restore.setContentDescription("Restore " + description);
            footer.addView(restore,new LinearLayout.LayoutParams(dp(88),dp(48)));
        }
        return slot;
    }

    private String fullTime(long time) {
        return java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM,java.text.DateFormat.SHORT)
            .format(new Date(time));
    }

    private void binReview() {
        header.addView(icon(R.drawable.ic_back,"Back to Bin",fg,Color.TRANSPARENT,this::onBackPressed));
        TextView name = label("Bin",20,fg); name.setTypeface(Typeface.DEFAULT_BOLD);
        name.setSingleLine(); name.setEllipsize(TextUtils.TruncateAt.END); pad(name,8,0);
        if (reviewToken == null) { flex(header,name,true); section(root,"Item no longer available"); return; }
        loadBin(reviewToken,items -> {
            if (items.isEmpty()) { flex(header,name,true); section(root,"Item no longer available"); return; }
            BinItem item = items.get(0);
            Row latest = item.latest();
            header.addView(avatar(latest.address,36));
            name.setText(senderName(latest.address)); flex(header,name,true);
            if (item.conversation) {
                // Keep the live inbox observer, mark-read logic and composer out of Bin review.
                lines = SmsLines.active(this,false);
                ListView history = new ListView(this);
                history.setDivider(null); history.setItemsCanFocus(true);
                history.setClipToPadding(false); history.setPadding(0,dp(8),0,dp(8));
                history.setStackFromBottom(true);
                history.setAdapter(new MessageAdapter(true,null,item.rows));
                flex(root,history,false);
            } else {
                ScrollView scroll = new ScrollView(this); pad(scroll,16,6);
                LinearLayout card = box(false); pad(card,16,16); card.setBackground(shape(surface,20));
                String kind = latest.type == Telephony.Sms.MESSAGE_TYPE_INBOX ? "Received"
                    : latest.type == Telephony.Sms.MESSAGE_TYPE_SENT ? "Sent"
                    : latest.type == Telephony.Sms.MESSAGE_TYPE_FAILED ? "Failed" : "Outgoing";
                TextView time = label(kind + " · " + fullTime(latest.date),13,muted);
                time.setTextColor(muted); time.setPadding(0,0,0,dp(12)); card.addView(time);
                TextView body = selectable(latest.body,17); body.setLineSpacing(dp(3),1f); card.addView(body);
                scroll.addView(card); flex(root,scroll,false);
            }
            LinearLayout footer = box(false); pad(footer,16,12);
            TextView deadline = label(binDeadline(item),14,muted); deadline.setTextColor(muted);
            deadline.setGravity(Gravity.CENTER); deadline.setPadding(0,0,0,dp(8)); footer.addView(deadline);
            footer.addView(button(item.conversation ? "Restore conversation" : "Restore message",() -> restoreBin(item)));
            root.addView(footer);
        });
    }

    private String stamp(long date) {
        return android.text.format.DateUtils.getRelativeTimeSpanString(date,System.currentTimeMillis(),60000).toString();
    }
    private final class InboxHolder {
        final LinearLayout root=box(true),line=box(true);
        final TextView name=label("",17,fg),time=label("",12,inboxMuted),preview=label("",15,inboxMuted);
        final TextView count=label("",12,inboxBackground);
        final ImageView pin=conversationMark(R.drawable.ic_pin,"Pinned conversation");
        final ImageView mute=conversationMark(R.drawable.ic_mute,"Notifications muted");
        final FrameLayout badge=new FrameLayout(Main.this);
        InboxHolder() {
            root.setTag(this); root.setGravity(Gravity.CENTER_VERTICAL);
            root.addView(badge,new LinearLayout.LayoutParams(dp(46),dp(46)));
            LinearLayout text=box(false); pad(text,12,0); flex(root,text,true);
            line.setGravity(Gravity.CENTER_VERTICAL); text.addView(line);
            name.setSingleLine(); name.setEllipsize(TextUtils.TruncateAt.END);
            flex(line,name,true); line.addView(pin); line.addView(mute);
            time.setPaddingRelative(dp(8),0,0,0); line.addView(time);
            LinearLayout detail=box(true); detail.setGravity(Gravity.CENTER_VERTICAL);
            detail.setPadding(0,dp(3),0,0); text.addView(detail);
            preview.setSingleLine(); preview.setEllipsize(TextUtils.TruncateAt.END); flex(detail,preview,true);
            count.setGravity(Gravity.CENTER); count.setTypeface(Typeface.DEFAULT_BOLD);
            count.setMinWidth(dp(21)); count.setMinHeight(dp(21)); pad(count,6,1);
            count.setBackground(shape(inboxAccent,18));
            LinearLayout.LayoutParams params=new LinearLayout.LayoutParams(-2,-2);
            params.setMarginStart(dp(8)); detail.addView(count,params);
        }
    }
    private View summary(Row r,Category category,View old) {
        InboxHolder holder=old!=null && old.getTag() instanceof InboxHolder ? (InboxHolder)old.getTag() : new InboxHolder();
        LinearLayout row=holder.root;
        row.setBackground(dark && r.unread ? new android.graphics.drawable.InsetDrawable(
            shape(mix(inboxBackground,inboxAccent,amoled ? .09f : .11f),18),dp(8),dp(3),dp(8),dp(3)) : null);
        pad(row,18,12);
        boolean checked=selecting() && picked.containsKey(pickKey(r));
        row.setSelected(checked); holder.badge.removeAllViews();
        String selectionName=senderName(r.address);
        holder.badge.setContentDescription((checked ? "Deselect " : "Select ") + selectionName);
        holder.badge.setFocusable(true);
        holder.badge.setOnClickListener(v -> toggle(r));
        holder.badge.setOnLongClickListener(v -> { toggle(r); return true; });
        if (checked) {
            TextView check=label("✓",22,dark ? Color.BLACK : Color.WHITE);
            check.setGravity(Gravity.CENTER); check.setBackground(shape(accent,24));
            holder.badge.addView(check,new FrameLayout.LayoutParams(-1,-1));
        } else holder.badge.addView(avatar(r.address,46),new FrameLayout.LayoutParams(-1,-1));
        boolean conversation=threadInbox(category);
        holder.name.setText(senderName(r.address));
        holder.name.setCompoundDrawablesRelative(null,null,null,null);
        if (CategoryRules.starred(categoryChoices,r.key())) starGlyph(holder.name,inboxAccent,16);
        holder.name.setTypeface(r.unread ? Typeface.DEFAULT_BOLD : Typeface.create("sans-serif-medium",Typeface.NORMAL));
        holder.pin.setVisibility(conversation && ConversationPrefs.pinned(this,r.thread) ? View.VISIBLE : View.GONE);
        holder.mute.setVisibility(conversation && ConversationPrefs.muted(this,r.thread) ? View.VISIBLE : View.GONE);
        holder.time.setText(stamp(r.date)); holder.time.setTextColor(r.unread ? inboxAccent : inboxMuted);
        holder.time.setTypeface(r.unread ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        holder.preview.setTextColor(r.unread ? fg : inboxMuted);
        holder.preview.setTypeface(r.unread ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        String textDraft=conversation ? drafts.preview(this,r.thread,r.address) : "";
        if (textDraft.isEmpty()) holder.preview.setText(r.body);
        else {
            SpannableString styled=new SpannableString("Draft · "+textDraft);
            styled.setSpan(new ForegroundColorSpan(amoled ? Color.WHITE : dark ? 0xffff8086 : 0xffbd1831),
                0,5,Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            styled.setSpan(new StyleSpan(Typeface.BOLD),0,5,Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            holder.preview.setText(styled);
        }
        holder.count.setVisibility(r.unread ? View.VISIBLE : View.GONE);
        holder.count.setText(Integer.toString(r.unreadCount));
        holder.count.setContentDescription(r.unreadCount+" unread");
        row.setOnClickListener(v -> {
            if (selecting()) { toggle(r); return; }
            scrollToMessage=conversation ? -1 : r.messageId;
            open(r.address,r.thread);
        });
        row.setOnLongClickListener(v -> { if (!showingDiskPreview) toggle(r); return true; });
        return row;
    }
    private ImageView conversationMark(int icon,String description) {
        ImageView mark=new ImageView(this); mark.setImageResource(icon); mark.setColorFilter(inboxAccent);
        mark.setContentDescription(description);
        LinearLayout.LayoutParams params=new LinearLayout.LayoutParams(dp(15),dp(15));
        params.setMarginStart(dp(5)); mark.setLayoutParams(params); return mark;
    }
    private final class ChatSwipeRow extends LinearLayout {
        Row row;
        final LinearLayout card;
        final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private float offset;
        private SwipeAction revealed = SwipeAction.OFF;
        private android.graphics.drawable.Drawable symbol;

        ChatSwipeRow(Row row, LinearLayout card) {
            super(Main.this);
            this.row = row;
            this.card = card;
            setOrientation(VERTICAL);
        }

        void revealSwipe(float distance, SwipeAction action) {
            float limit = Math.min(card.getWidth() * .7f,dp(104));
            offset = Math.max(-limit,Math.min(distance,limit));
            if (revealed != action) {
                revealed = action;
                symbol = action == SwipeAction.OFF ? null : getDrawable(action.icon).mutate();
                if (symbol != null) symbol.setTint(action == SwipeAction.BIN ? dangerInk() : accent);
            }
            card.setTranslationX(offset);
            invalidate();
        }

        @Override protected void dispatchDraw(Canvas canvas) {
            if (symbol != null && Math.abs(offset) > 0f) {
                float left = offset > 0 ? card.getLeft() : card.getRight() + offset;
                float right = offset > 0 ? card.getLeft() + offset : card.getRight();
                paint.setColor(revealed == SwipeAction.BIN ? destructiveFill() : tint);
                canvas.drawRoundRect(left,card.getTop(),right,card.getBottom(),dp(14),dp(14),paint);
                if (right - left >= dp(28)) {
                    int x = Math.round((left + right) / 2) - dp(10);
                    int y = (card.getTop() + card.getBottom()) / 2 - dp(10);
                    symbol.setBounds(x,y,x + dp(20),y + dp(20));
                    symbol.draw(canvas);
                }
            }
            super.dispatchDraw(canvas);
        }
    }

    private void scheduledMenu(View anchor,ScheduledMessages.Item item) {
        List<MenuAction> actions=new ArrayList<>();
        actions.add(new MenuAction(item.failed ? "Retry now" : "Send now",R.drawable.ic_send,
            () -> scheduledAction(item,true)));
        actions.add(new MenuAction("Reschedule",R.drawable.ic_clock,() -> scheduledAction(item,false)));
        actions.add(new MenuAction("Cancel scheduled SMS",R.drawable.ic_delete,() -> confirmCancelScheduled(item)));
        roundedMenu(anchor,actions);
    }

    private void confirmCancelScheduled(ScheduledMessages.Item item) {
        AlertDialog dialog=new AlertDialog.Builder(this).setTitle("Cancel scheduled SMS?")
            .setNegativeButton("Keep",null)
            .setPositiveButton("Cancel send",(d,w) -> {
                if (ScheduledMessages.cancel(this,item.id)) toast("Scheduled message canceled");
                else toast("Message is no longer scheduled");
            }).create();
        showRoundedDialog(dialog,true);
    }

    private View scheduledBubble(ScheduledMessages.Item item) {
        LinearLayout outer=box(false); pad(outer,12,5); outer.setGravity(Gravity.END);
        LinearLayout card=box(false); pad(card,14,11);
        int first=mix(surface,accent,dark ? .16f : .11f);
        int last=mix(surface,accent,dark ? .08f : .05f);
        GradientDrawable balloon=new GradientDrawable(GradientDrawable.Orientation.TL_BR,new int[]{first,last});
        balloon.setCornerRadius(dp(20));
        card.setBackground(new android.graphics.drawable.RippleDrawable(
            android.content.res.ColorStateList.valueOf(dark ? 0x28ffffff : 0x1f000000),balloon,null));
        LinearLayout heading=box(true); heading.setGravity(Gravity.CENTER_VERTICAL);
        ImageView timer=new ImageView(this); timer.setImageResource(R.drawable.ic_clock);
        timer.setColorFilter(item.failed ? dangerInk() : accent);
        timer.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        heading.addView(timer,new LinearLayout.LayoutParams(dp(16),dp(16)));
        TextView title=label(item.review ? "Review before sending" : item.failed ? "Not sent" : "Scheduled",13,item.failed ? dangerInk() : accent);
        title.setTextColor(item.failed ? dangerInk() : accent);
        title.setTypeface(Typeface.create("sans-serif-medium",Typeface.NORMAL));
        title.setPaddingRelative(dp(6),0,0,0); heading.addView(title);
        card.addView(heading);
        TextView body=label(item.body,17,fg);
        body.setTextColor(fg); body.setLineSpacing(dp(2),1f);
        body.setMaxWidth(Math.max(dp(160),getResources().getDisplayMetrics().widthPixels-dp(104)));
        body.setPadding(0,dp(7),0,0); card.addView(body);
        TextView time=label(item.review ? "Tap to review this message" : item.failed ? "Check your SIM · Tap for options" : "Sends " + fullTime(item.at),12,muted);
        time.setTextColor(muted); time.setPadding(0,dp(8),0,0); card.addView(time);
        outer.addView(card,new LinearLayout.LayoutParams(-2,-2));
        card.setContentDescription((item.failed ? "Scheduled SMS not sent. " : "Scheduled SMS. ")
            +item.body+". "+(item.failed ? "Tap for options." : "Sends "+fullTime(item.at)+". Tap for options."));
        card.setOnClickListener(v -> scheduledMenu(card,item));
        card.setOnLongClickListener(v -> { scheduledMenu(card,item); return true; });
        return outer;
    }

    private View bubble(Row r) { return bubble(r,null); }
    private View bubble(Row r,View old) {
        boolean incoming = r.type == Telephony.Sms.MESSAGE_TYPE_INBOX;
        ChatSwipeRow outer=old instanceof ChatSwipeRow && old!=swipeRow ? (ChatSwipeRow)old : new ChatSwipeRow(r,box(false));
        LinearLayout card=outer.card;
        CodeText body=card.getChildCount()>0 ? (CodeText)card.getChildAt(0) : new CodeText(r.body);
        if (!r.body.contentEquals(body.getText())) body.bind(r.body);
        body.held=false;
        card.animate().cancel(); outer.revealSwipe(0f,SwipeAction.OFF);
        card.setOnLongClickListener(null); body.setOnLongClickListener(null);
        if (card.getParent()!=null) ((ViewGroup)card.getParent()).removeView(card);
        outer.removeAllViews(); card.removeAllViews();
        outer.row=r; pad(card,14,9); pad(outer,12,5); outer.setGravity(incoming ? Gravity.START : Gravity.END);
        GradientDrawable balloon = shape(incoming ? surface : dark ? mix(tint,accent,.12f) : accent,20);
        int round = dp(20), tip = dp(5);
        boolean tipOnLeft = incoming != (getResources().getConfiguration().getLayoutDirection() == View.LAYOUT_DIRECTION_RTL);
        balloon.setCornerRadii(new float[]{round,round,round,round,
            tipOnLeft ? round : tip,tipOnLeft ? round : tip,tipOnLeft ? tip : round,tipOnLeft ? tip : round});
        card.setBackground(balloon);

        boolean checked = picked.containsKey(pickKey(r));
        if (checked) {
            LinearLayout group = box(true);
            group.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
            group.setGravity(Gravity.CENTER_VERTICAL);
            CheckBox mark = new CheckBox(this);
            mark.setChecked(true);
            mark.setButtonDrawable(null);
            android.graphics.drawable.Drawable glyph = getDrawable(R.drawable.ic_checked_round).mutate();
            glyph.setTint(accent);
            mark.setForeground(glyph);
            mark.setForegroundGravity(Gravity.CENTER);
            mark.setContentDescription("Deselect message");
            mark.setOnClickListener(v -> toggle(r));
            group.addView(mark,new LinearLayout.LayoutParams(dp(48),dp(48)));
            group.addView(card,new LinearLayout.LayoutParams(-2,-2));
            if (!incoming) outer.setPadding(dp(12),dp(5),dp(36),dp(5));
            outer.addView(group,new LinearLayout.LayoutParams(-2,-2));
        } else {
            outer.addView(card,new LinearLayout.LayoutParams(-2,-2));
        }
        boolean reviewing = page == Page.BIN_REVIEW;
        if (reviewing) {
            card.setOnClickListener(v -> selectText(r));
            body.tapAction = () -> selectText(r);
        } else {
            card.setOnLongClickListener(v -> { toggle(r); return true; });
            body.setOnLongClickListener(v -> { toggle(r); return true; });
            card.setOnClickListener(v -> { if (selecting()) toggle(r); else messageMenu(card,r); });
            body.tapAction = () -> { if (selecting()) toggle(r); else messageMenu(body,r); };
        }
        body.setMaxWidth(Math.max(dp(160),getResources().getDisplayMetrics().widthPixels-dp(checked ? 120 : 94)));
        int bubbleInk = incoming || dark ? fg : Color.WHITE;
        body.setTextColor(bubbleInk);
        // Size the bubble from the wrapped text. MATCH_PARENT can reflow it at a
        // narrower width while keeping the height from the first measurement.
        card.addView(body,new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,ViewGroup.LayoutParams.WRAP_CONTENT));
        String status = r.type == Telephony.Sms.MESSAGE_TYPE_FAILED ? "Failed · " : r.type == Telephony.Sms.MESSAGE_TYPE_OUTBOX ? "Sending · " : r.type == Telephony.Sms.MESSAGE_TYPE_SENT ? "Sent · " : "";
        SmsLines.Line used = SmsLines.find(lines,r.simId);
        String route = incoming ? "" : "SMS · ";
        if (used != null && (!incoming || lines.size() > 1)) route += used.slot + " · ";
        TextView meta = label(status+route+(reviewing ? fullTime(r.date) : stamp(r.date)),12,muted);
        if (CategoryRules.starred(categoryChoices,r.key())) starGlyph(meta,accent,15);
        meta.setTextColor(muted);
        meta.setPadding(dp(5),dp(3),dp(5),0);
        outer.addView(meta,new LinearLayout.LayoutParams(-2,-2));
        return outer;
    }
    private final class CodeText extends TextView {
        Runnable tapAction;
        float downX,downY; boolean held;
        CodeText(String text) {
            super(Main.this);
            setTextSize(17); setTextColor(fg); setTextIsSelectable(false); setClickable(true);
            setSingleLine(false); setEllipsize(null);
            setLineSpacing(dp(2),1f);
            bind(text);
        }
        void bind(String text) {
            SpannableString styled = new SpannableString(text);
            java.util.regex.Matcher amounts=Reading.AMOUNT.matcher(text);
            while (amounts.find()) styled.setSpan(new StyleSpan(Typeface.BOLD),amounts.start(),amounts.end(),0);
            android.text.util.Linkify.addLinks(styled,android.text.util.Linkify.WEB_URLS);
            for (android.text.style.URLSpan span:styled.getSpans(0,styled.length(),android.text.style.URLSpan.class)) {
                int from=styled.getSpanStart(span),to=styled.getSpanEnd(span); String url=span.getURL();
                styled.removeSpan(span);
                if (Reading.webAddress(url)==null) continue;
                styled.setSpan(new android.text.style.ClickableSpan() {
                    @Override public void onClick(View view) { if (!selecting()) previewLink(url); }
                    @Override public void updateDrawState(TextPaint paint) { paint.setUnderlineText(true); }
                },from,to,Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
            java.util.regex.Matcher match = Otp.matchCode(text);
            if (match != null) {
                int start = match.start(1), end = match.end(1);
                String digits = Otp.digits(match.group(1));
                styled.setSpan(new StyleSpan(Typeface.BOLD),start,end,Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                styled.setSpan(new android.text.style.ClickableSpan() {
                    @Override public void onClick(View view) { if (!selecting()) Messages.copyCode(Main.this,digits); }
                    @Override public void updateDrawState(TextPaint paint) { paint.setUnderlineText(true); }
                },start,end,Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
            setText(styled,BufferType.SPANNABLE);
        }
        @Override public boolean performAccessibilityAction(int action, Bundle args) {
            if (action == android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK && tapAction != null) {
                tapAction.run(); return true;
            }
            return super.performAccessibilityAction(action,args);
        }
        @Override public boolean performLongClick() { held=true; return super.performLongClick(); }
        @Override public boolean onTouchEvent(android.view.MotionEvent e) {
            if (e.getActionMasked()==MotionEvent.ACTION_DOWN) { downX=e.getX(); downY=e.getY(); held=hasSelection(); }
            boolean result = super.onTouchEvent(e);
            if (e.getActionMasked()==MotionEvent.ACTION_UP && tapAction != null && !held && !hasSelection()
                    && e.getEventTime()-e.getDownTime()<ViewConfiguration.getLongPressTimeout()
                    && Math.hypot(e.getX()-downX,e.getY()-downY)<ViewConfiguration.get(Main.this).getScaledTouchSlop()) {
                float x = e.getX()-getTotalPaddingLeft()+getScrollX();
                float y = e.getY()-getTotalPaddingTop()+getScrollY();
                Spanned rich=(Spanned)getText();
                if (!selecting()) {
                    // Hit-test the drawn spans directly, including a code on a wrapped line.
                    for (android.text.style.ClickableSpan target : rich.getSpans(0,rich.length(),
                            android.text.style.ClickableSpan.class)) {
                        Path glyphs = new Path();
                        getLayout().getSelectionPath(rich.getSpanStart(target),rich.getSpanEnd(target),glyphs);
                        Region hit = new Region();
                        hit.setPath(glyphs,new Region(0,0,getLayout().getWidth(),getLayout().getHeight()));
                        if (hit.contains((int)x,(int)y)) { target.onClick(this); return true; }
                    }
                }
                tapAction.run();
            }
            return result;
        }
    }
}


