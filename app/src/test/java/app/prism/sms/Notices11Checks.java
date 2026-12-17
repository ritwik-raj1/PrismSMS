package app.prism.sms;

import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;
import android.Manifest;
import android.app.*;
import android.app.role.RoleManager;
import android.content.*;
import android.database.*;
import android.net.Uri;
import android.service.notification.StatusBarNotification;
import java.util.*;
import org.json.JSONObject;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowContentResolver;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=35)
public class Notices11Checks {
    private Application app;
    private NotificationManager manager;
    private ClipboardManager clipboard;
    private RoleManager roles;
    private final Map<Long,Row> records=new HashMap<>();
    private boolean unavailable;
    private static final String PHONE="+12025550123", BUSINESS="JB-EXAMPL-S", OTP="OTP for login: 004-281.";

    @Before public void setUp() {
        app=RuntimeEnvironment.getApplication();
        shadowOf(app).grantPermissions(Manifest.permission.READ_SMS,Manifest.permission.POST_NOTIFICATIONS);
        roles=app.getSystemService(RoleManager.class);
        shadowOf(roles).addHeldRole(RoleManager.ROLE_SMS);
        manager=app.getSystemService(NotificationManager.class);
        manager.cancelAll();
        clipboard=app.getSystemService(ClipboardManager.class);
        clipboard.clearPrimaryClip();
        shadowOf(app.getSystemService(KeyguardManager.class)).setIsDeviceLocked(false);
        ShadowContentResolver.registerProviderInternal("sms",new ContentProvider() {
            public boolean onCreate(){return true;}
            public String getType(Uri u){return null;}
            public Uri insert(Uri u,ContentValues v){throw new AssertionError(u);}
            public int update(Uri u,ContentValues v,String s,String[] a){throw new AssertionError(u);}
            public int delete(Uri u,String s,String[] a){throw new AssertionError(u);}
            public Cursor query(Uri uri,String[] cols,String where,String[] args,String order) {
                if (unavailable) throw new SecurityException("Temporary read error");
                Row row=records.get(ContentUris.parseId(uri));
                MatrixCursor cursor=new MatrixCursor(cols);
                if (row!=null) cursor.addRow(new Object[]{row.thread,row.date,row.address,row.body,
                    row.type,row.unread ? 0 : 1,row.messageId,row.simId});
                return cursor;
            }
        });
    }

    private Row row(long id,long age,String address,String body) {
        Row result=new Row(7,id,System.currentTimeMillis()-age,address,body,1,1,1);
        records.put(id,result);
        return result;
    }
    private Notification get(int id) {
        for (StatusBarNotification entry:manager.getActiveNotifications()) {
            assertFalse(entry.getTag().contains(PHONE));
            assertFalse(entry.getTag().contains(BUSINESS));
            if (entry.getId()==id) return entry.getNotification();
        }
        return null;
    }
    private Notification.Action button(Notification notice,String name) {
        assertNotNull(notice);
        for (Notification.Action action:notice.actions) if (name.contentEquals(action.title)) return action;
        throw new AssertionError("Missing "+name);
    }
    private Intent saved(Notification.Action action) {
        return shadowOf(action.actionIntent).getSavedIntent();
    }
    private void legacy(Row row,boolean fired) throws Exception {
        JSONObject json=new JSONObject().put("address",row.address).put("body","Legacy secret")
            .put("thread",row.thread).put("messageId",row.messageId)
            .put("at",System.currentTimeMillis()-500).put("fired",fired);
        SmsReminders.preferences(app).edit().putString(row.key(),json.toString()).apply();
    }

    @Test public void otpComesFromLiveSmsAndRequiresRecentUnlockedUnreadIdentity() {
        Row sms=row(101,1000,BUSINESS,OTP);
        NotificationActions.postMessage(app,sms);
        Notification.Action copy=button(get(1),"Copy OTP");
        assertTrue(copy.isAuthenticationRequired());
        assertTrue(shadowOf(copy.actionIntent).isImmutable());
        Intent tap=saved(copy);
        assertFalse(tap.getExtras().toString().contains("004281"));
        assertFalse(tap.getExtras().toString().contains(OTP));
        assertNull(NotificationActions.handleTap(app,tap));
        assertEquals("004281",clipboard.getPrimaryClip().getItemAt(0).getText().toString());
        assertTrue(clipboard.getPrimaryClipDescription().getExtras().getBoolean("android.content.extra.IS_SENSITIVE"));
        clipboard.clearPrimaryClip();
        shadowOf(app.getSystemService(KeyguardManager.class)).setIsDeviceLocked(true);
        assertNotNull(NotificationActions.handleTap(app,tap));
        shadowOf(app.getSystemService(KeyguardManager.class)).setIsDeviceLocked(false);
        sms.unread=false;
        assertNotNull(NotificationActions.handleTap(app,tap));
        sms.unread=true;
        Mailbox.bin(app).edit().putLong(sms.key(),1).apply();
        assertNotNull(NotificationActions.handleTap(app,tap));
        Mailbox.bin(app).edit().clear().apply();
        row(101,2000,BUSINESS,"Replacement");
        assertNotNull(NotificationActions.handleTap(app,tap));
        NotificationActions.postMessage(app,row(102,SmsReminders.HOUR,BUSINESS,OTP));
        assertNotNull(NotificationActions.handleTap(app,saved(button(get(1),"Copy OTP"))));
        assertFalse(clipboard.hasPrimaryClip());
    }

    @Test public void replacementProtectsNewAlertFromStaleReadReplyAndBinAction() {
        Row first=row(10,2000,PHONE,"First"),second=row(11,1000,PHONE,"Second");
        NotificationActions.postMessage(app,first);
        Notification.Action reply=button(get(1),"Reply");
        assertTrue(reply.isAuthenticationRequired());
        assertFalse(shadowOf(reply.actionIntent).isImmutable());
        assertNotNull(NotificationActions.activeRow(app,saved(reply)));
        Intent read=saved(button(get(1),"Mark as read"));
        NotificationActions.postMessage(app,second);
        assertNull(NotificationActions.activeRow(app,saved(reply)));
        assertNotNull(NotificationActions.handleTap(app,read));
        NotificationActions.update(app,first,"Old","Stale reply");
        NotificationActions.dismissExpired(app,Collections.singletonList(first));
        assertEquals("Second",get(1).extras.getCharSequence(Notification.EXTRA_TEXT));
        assertNull(get(1).extras.getCharSequenceArray(Notification.EXTRA_REMOTE_INPUT_HISTORY));
        NotificationActions.dismissExpired(app,Collections.singletonList(second));
        assertNull(get(1));
    }

    @Test public void previewModesHideBodiesAndReplyHistoryAndClearWhenRestricted() {
        Row sms=row(13,1000,PHONE,"Private text");
        NotificationPrivacy.setMode(app,2);
        NotificationActions.postMessage(app,sms);
        assertEquals(sms.body,get(1).extras.getCharSequence(Notification.EXTRA_BIG_TEXT));
        Intent target=shadowOf(get(1).contentIntent).getSavedIntent();
        assertEquals(app.getPackageName()+".ChatEntry",target.getComponent().getClassName());
        assertTrue(shadowOf(get(1).contentIntent).isImmutable());
        assertEquals(sms.date,target.getLongExtra("date",-1));
        NotificationPrivacy.setMode(app,1);
        assertNull(get(1));
        NotificationActions.postMessage(app,sms);
        NotificationActions.update(app,sms,"Submitted","Reply text");
        assertEquals(PHONE,get(1).extras.getCharSequence(Notification.EXTRA_TITLE));
        assertNotEquals(sms.body,get(1).extras.getCharSequence(Notification.EXTRA_TEXT));
        assertNull(get(1).extras.getCharSequence(Notification.EXTRA_BIG_TEXT));
        assertNull(get(1).extras.getCharSequenceArray(Notification.EXTRA_REMOTE_INPUT_HISTORY));
        NotificationPrivacy.setMode(app,0);
        NotificationActions.postMessage(app,row(14,1000,BUSINESS,OTP));
        Notification n=get(1);
        assertEquals("New message",n.extras.getCharSequence(Notification.EXTRA_TITLE));
        assertNotEquals(OTP,n.extras.getCharSequence(Notification.EXTRA_TEXT));
        assertEquals(Notification.VISIBILITY_PRIVATE,n.visibility);
        for (Notification.Action a:n.actions) {
            assertFalse("Copy OTP".contentEquals(a.title));
            assertNull(a.getRemoteInputs());
        }
        assertFalse(NotificationReply.canReply("MSGO07"));
        assertTrue(NotificationReply.canReply("55888"));
    }

    @Test public void roleLossScrubsLegacyCopiesAndRegainRereadsLiveSms() throws Exception {
        Row sms=row(17,1000,PHONE,"Provider text");
        legacy(sms,true);
        NotificationActions.postMessage(app,sms);
        shadowOf(roles).removeHeldRole(RoleManager.ROLE_SMS);
        NotificationPrivacy.accessLost(app);
        assertEquals(0,manager.getActiveNotifications().length);
        assertTrue(SmsReminders.all(app).isEmpty());
        String json=SmsReminders.preferences(app).getString(sms.key(),null);
        assertNotNull(json);
        assertFalse(json.contains(PHONE));
        assertFalse(json.contains("Legacy secret"));
        assertTrue(NotificationPrivacy.needsRefresh());
        assertFalse(NotificationPrivacy.needsRefresh());
        shadowOf(roles).addHeldRole(RoleManager.ROLE_SMS);
        SmsReminders.rescheduleAll(app);
        assertEquals(sms.body,get(3).extras.getCharSequence(Notification.EXTRA_TEXT));
        assertEquals(sms.body,SmsReminders.all(app).get(0).body);
        assertTrue(shadowOf(get(3).contentIntent).getSavedIntent().getBooleanExtra("openReminder",false));
        unavailable=true;
        SmsReminders.rescheduleAll(app);
        assertNull(get(3));
        assertEquals(1,SmsReminders.count(app));
        unavailable=false;
        records.clear();
        SmsReminders.rescheduleAll(app);
        assertEquals(0,SmsReminders.count(app));
        assertNull(get(3));
    }

    @Test public void reminderActionsCannotAffectRescheduledItems() throws Exception {
        Row sms=row(19,1000,BUSINESS,OTP);
        NotificationPrivacy.setMode(app,0);
        legacy(sms,false);
        SmsReminders.removeLegacyText(app);
        SmsReminders.fire(app,sms.key());
        Notification n=get(3);
        assertNotNull(n);
        assertFalse(n.extras.getCharSequence(Notification.EXTRA_TITLE).toString().contains(BUSINESS));
        assertNotEquals(OTP,n.extras.getCharSequence(Notification.EXTRA_BIG_TEXT));
        Notification.Action done=button(n,"Done");
        assertTrue(done.isAuthenticationRequired());
        long at=saved(done).getLongExtra("at",-1);
        assertTrue(at>0);
        SmsReminders.handleAction(app,sms.key(),at,ReminderReceiver.SNOOZE);
        assertNull(get(3));
        SmsReminders.handleAction(app,sms.key(),at,ReminderReceiver.DONE);
        assertTrue(SmsReminders.has(app,sms.key()));
        assertFalse(SmsReminders.get(app,sms.key()).fired);
        SmsReminders.set(app,sms,System.currentTimeMillis()+2*SmsReminders.HOUR);
        String metadata=SmsReminders.preferences(app).getString(sms.key(),null);
        assertFalse(metadata.contains(BUSINESS));
        assertFalse(metadata.contains(OTP));
        assertTrue(SmsReminders.cancel(app,sms.key()));
    }

    @Test public void reminderRejectsReusedIdAndPreservesRecordsOnPermissionRevocation() throws Exception {
        Row first=row(21,5000,PHONE,"First");
        legacy(first,true);
        shadowOf(app).denyPermissions(Manifest.permission.READ_SMS);
        SmsReminders.rescheduleAll(app);
        assertEquals(1,SmsReminders.count(app));
        assertNull(get(3));
        shadowOf(app).grantPermissions(Manifest.permission.READ_SMS);
        row(21,1000,PHONE,"Replacement");
        SmsReminders.rescheduleAll(app);
        assertEquals(0,SmsReminders.count(app));
        assertNull(get(3));
    }
}
