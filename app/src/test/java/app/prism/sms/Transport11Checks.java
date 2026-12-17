package app.prism.sms;

import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

import android.Manifest;
import android.app.Application;
import android.app.role.RoleManager;
import android.content.ContentProvider;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.provider.Telephony;
import java.lang.reflect.Method;
import java.util.Collections;
import org.json.JSONObject;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowContentResolver;
import org.robolectric.shadows.ShadowSubscriptionManager;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=35)
public class Transport11Checks {
    private static final int SIM=17;
    private static final long ROW=42L;
    private static final String PHONE="+12025550123", BODY="Synthetic appointment";
    private Application app;
    private long date,future;
    private int type,updates;

    @Before public void setup() {
        app=RuntimeEnvironment.getApplication();
        shadowOf(app).grantPermissions(Manifest.permission.READ_SMS,Manifest.permission.SEND_SMS,
            Manifest.permission.POST_NOTIFICATIONS);
        shadowOf(app).denyPermissions(Manifest.permission.READ_PHONE_STATE, Manifest.permission.READ_CONTACTS);
        shadowOf(app.getSystemService(RoleManager.class)).addHeldRole(RoleManager.ROLE_SMS);
        ShadowSubscriptionManager.setDefaultSmsSubscriptionId(SIM);
        ScheduledMessages.preferences(app).edit().clear().commit();
        app.getSharedPreferences("multipart",0).edit().clear().commit();
        date=System.currentTimeMillis();
        future=date+3600000;
        type=Telephony.Sms.MESSAGE_TYPE_OUTBOX;
        ShadowContentResolver.registerProviderInternal("sms",new ContentProvider() {
            public boolean onCreate() { return true; }
            public String getType(Uri uri) { return null; }
            public Uri insert(Uri uri,ContentValues values) { throw new AssertionError("Unexpected submission"); }
            public int delete(Uri uri,String where,String[] args) { throw new AssertionError(uri); }
            public Cursor query(Uri uri,String[] columns,String where,String[] args,String sort) {
                assertEquals(ROW,ContentUris.parseId(uri));
                MatrixCursor cursor=new MatrixCursor(columns);
                MatrixCursor.RowBuilder row=cursor.newRow();
                for (String column:columns) row.add(column.equals("date") ? date : type);
                return cursor;
            }
            public int update(Uri uri,ContentValues values,String where,String[] args) {
                assertEquals("_id=? AND date=? AND type=?",where);
                assertArrayEquals(new String[]{""+ROW,""+date,""+Telephony.Sms.MESSAGE_TYPE_OUTBOX},args);
                if (type!=Telephony.Sms.MESSAGE_TYPE_OUTBOX) return 0;
                type=values.getAsInteger("type");
                updates++;
                return 1;
            }
        });
    }

    private String add() { return ScheduledMessages.add(app,PHONE,BODY,future,SIM); }

    private ScheduledMessages.Item only() {
        assertEquals(1,ScheduledMessages.count(app));
        return ScheduledMessages.all(app).get(0);
    }

    @Test public void deniedPhonePermissionNeverSubstitutesAnotherSim() {
        assertFalse(SmsLines.permitted(app));
        assertEquals(SIM,SmsLines.resolve(app,Collections.emptyList(),SIM));
        assertEquals(SIM,SmsLines.resolve(app,Collections.emptyList(),SmsLines.AUTO));
        ShadowSubscriptionManager.setDefaultSmsSubscriptionId(SIM+1);
        assertEquals(SmsLines.AUTO,SmsLines.resolve(app,Collections.emptyList(),SIM));
        SmsLines.setAppDefault(app,SIM);
        assertEquals(SmsLines.AUTO,SmsLines.resolve(app,Collections.emptyList(),SmsLines.AUTO));
    }

    @Test public void alphanumericRecipientCannotBeScheduled() {
        try { ScheduledMessages.add(app,"MSGO07",BODY,future,SIM); fail("Recipient accepted"); }
        catch (IllegalArgumentException expected) {}
        assertEquals(0,ScheduledMessages.count(app));
    }

    @Test public void legacyAndTransferredSchedulesRequireReview() throws Exception {
        JSONObject data=new JSONObject().put("address",PHONE).put("body",BODY)
            .put("sim",SIM).put("at",date-1).put("phase","QUEUED").put("row",ROW).put("date",date);
        ScheduledMessages.preferences(app).edit().putString("legacy",data.toString())
            .putString("foreign",data.put("install","another-installation").toString()).commit();
        ScheduledMessages.fire(app,"legacy");
        ScheduledMessages.fire(app,"foreign");
        assertEquals(2,ScheduledMessages.count(app));
        for (ScheduledMessages.Item item:ScheduledMessages.all(app)) {
            assertTrue(item.review);
            assertEquals(-1,item.outboxId);
            assertEquals(0,item.outboxDate);
            assertEquals(BODY,item.body);
        }
    }

    @Test public void rescheduleInvalidatesOldAlarmAndActions() {
        String id=add();
        assertTrue(ScheduledMessages.reschedule(app,id,future+1000));
        String changed=only().id;
        assertNotEquals(id,changed);
        ScheduledMessages.fire(app,id);
        ScheduledMessages.manualAction(app,id,ScheduledSendReceiver.CANCEL);
        ScheduledMessages.fire(app,changed);
        assertFalse(ScheduledMessages.cancel(app,id));
        assertEquals(changed,only().id);
        assertFalse(only().failed);
        assertTrue(ScheduledMessages.cancel(app,changed));
        assertEquals(0,ScheduledMessages.count(app));
    }

    @Test public void roleLossPausesAutomaticSending() {
        String id=add();
        shadowOf(app.getSystemService(RoleManager.class)).removeHeldRole(RoleManager.ROLE_SMS);
        ScheduledMessages.fire(app,id);
        assertTrue(only().review);
        assertNotEquals(id,only().id);
        shadowOf(app.getSystemService(RoleManager.class)).addHeldRole(RoleManager.ROLE_SMS);
        ScheduledMessages.fire(app,only().id);
        assertTrue(only().review);
    }

    @Test public void committedSubmissionCannotBeClaimedAgainOrCancelled() throws Exception {
        String id=add();
        ScheduledMessages.Item item=only();
        ScheduledMessages.claim(app,item,ROW,date,1);
        assertEquals(0,ScheduledMessages.count(app));
        assertFalse(ScheduledMessages.cancel(app,id));
        assertFalse(ScheduledMessages.reschedule(app,id,future+1));
        try { ScheduledMessages.claim(app,item,ROW+1,date,1); fail("Second submission"); }
        catch (IllegalStateException expected) {}
        ScheduledMessages.complete(app,id,ROW,date+1,true);
        ScheduledMessages.complete(app,id,ROW+1,date,true);
        assertTrue(ScheduledMessages.preferences(app).contains(id));
        type=Telephony.Sms.MESSAGE_TYPE_SENT;
        ScheduledMessages.fire(app,id);
        assertFalse(ScheduledMessages.preferences(app).contains(id));
    }

    // Exercise the serialized callback body without a device, a radio, or asynchronous broadcasts.
    private void part(String id,int part,long when,boolean success) throws Exception {
        Uri uri=ContentUris.withAppendedId(Telephony.Sms.Outbox.CONTENT_URI,ROW).buildUpon()
            .appendQueryParameter("part",""+part).appendQueryParameter("date",""+when).build();
        Intent callback=new Intent().setData(uri).putExtra("parts",2).putExtra("schedule",id);
        Method record=Sent.class.getDeclaredMethod("record",Context.class,Intent.class,Uri.class,boolean.class);
        record.setAccessible(true);
        record.invoke(null,app,callback,uri,success);
    }

    @Test public void onlyDistinctSuccessfulPartsCompleteSubmission() throws Exception {
        String id=add();
        ScheduledMessages.claim(app,only(),ROW,date,2);
        part(id,0,date-1,false);
        part(id,1,date,true);
        part(id,1,date,true);
        assertEquals(0,updates);
        assertTrue(ScheduledMessages.preferences(app).contains(id));
        part(id,0,date,true);
        part(id,0,date,false);
        assertEquals(1,updates);
        assertEquals(Telephony.Sms.MESSAGE_TYPE_SENT,type);
        assertFalse(ScheduledMessages.preferences(app).contains(id));
    }

    @Test public void partialFailureRequiresReviewAndCannotBecomeSent() throws Exception {
        String id=add();
        ScheduledMessages.claim(app,only(),ROW,date,2);
        part(id,0,date,true);
        part(id,1,date,false);
        part(id,1,date,true);
        assertEquals(1,updates);
        assertEquals(Telephony.Sms.MESSAGE_TYPE_FAILED,type);
        assertTrue(only().review);
        assertNotEquals(id,only().id);
        assertEquals(ROW,only().outboxId);
        assertEquals(date,only().outboxDate);
    }

    @Test public void timeoutRequiresReviewButLateConfirmationResolvesIt() throws Exception {
        date-=16*60000L;
        String id=add();
        ScheduledMessages.claim(app,only(),ROW,date,2);
        ScheduledMessages.fire(app,id);
        assertTrue(only().review);
        assertNotEquals(id,only().id);
        part(id,0,date,true);
        part(id,1,date,true);
        assertEquals(0,ScheduledMessages.count(app));
        assertEquals(Telephony.Sms.MESSAGE_TYPE_SENT,type);
    }
}
