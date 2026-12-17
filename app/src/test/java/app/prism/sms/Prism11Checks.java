package app.prism.sms;

import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;
import android.Manifest;
import android.app.*;
import android.app.role.RoleManager;
import android.content.*;
import android.net.Uri;
import android.view.*;
import android.widget.*;
import java.lang.reflect.*;
import java.util.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowAlertDialog;

@RunWith(RobolectricTestRunner.class) @Config(sdk=35)
public class Prism11Checks {
    private Main ui;
    private Application app;
    private String first="+12025550123", second="+12025550124";
    @Before public void init() {
        app=RuntimeEnvironment.getApplication();
        shadowOf(app).grantPermissions(Manifest.permission.READ_SMS,Manifest.permission.RECEIVE_SMS,Manifest.permission.SEND_SMS,
            Manifest.permission.POST_NOTIFICATIONS);
        shadowOf(app.getSystemService(RoleManager.class)).addHeldRole(RoleManager.ROLE_SMS);
        ui=Robolectric.buildActivity(Main.class).create().get();
    }

    private Object call(String name,Class<?>[] types,Object... params) throws Exception {
        Method method=Main.class.getDeclaredMethod(name,types);
        method.setAccessible(true); return method.invoke(ui,params);
    }
    private Object get(String key) throws Exception {
        Field f=Main.class.getDeclaredField(key); f.setAccessible(true); return f.get(ui);
    }
    private void open(String address,long thread) throws Exception {
        call("open",new Class<?>[]{String.class,long.class},address,thread);
    }
    private TextView find(View v,String exact) {
        if (v instanceof TextView && exact.contentEquals(((TextView)v).getText())) return (TextView)v;
        if (v instanceof ViewGroup) {
            ViewGroup group=(ViewGroup)v;
            for(int i=0;i<group.getChildCount();i++) {
                TextView found=find(group.getChildAt(i),exact);
                if(found!=null) return found;
            }
        }
        return null;
    }
    @Test public void senderIdShowsLearnMoreInPlaceOfComposer() throws Exception {
        open("JB-JIOINF-S",17);
        assertNull(get("draft"));
        TextView hint=find((View)get("root"),"Sender can't accept replies. Contact them directly. Learn more");
        assertNotNull(hint); assertTrue(hint.performClick());
        AlertDialog dialog=ShadowAlertDialog.getLatestAlertDialog();
        String explanation=((TextView)dialog.findViewById(android.R.id.message)).getText().toString();
        assertTrue(explanation.contains("MSGO07"));
        assertTrue(explanation.contains("\n\n"));
        dialog.dismiss();
        open("12345",18);
        assertTrue(get("draft") instanceof EditText);
        open(first,19);
        assertTrue(get("draft") instanceof EditText);
        open("MSGO07",20);
        assertNull(get("draft"));
    }
    @Test public void exportedIntentCannotChooseInternalHistory() {
        Intent intent=new Intent(app,Main.class).setAction(Intent.ACTION_SENDTO)
            .setData(Uri.parse("smsto:12345?body=A%20test"))
            .putExtra("address",first).putExtra("thread",7L).putExtra("messageId",45L)
            .putExtra("date",100L).putExtra("openScheduled",true).putExtra("openReminder",true);
        ChatRoute route=ChatRoute.parse(app,intent);
        assertNotNull(route); assertEquals("12345",route.address); assertEquals("A test",route.body);
        assertEquals(-1,route.thread); assertFalse(route.scheduled); assertFalse(route.reminder);
        assertNull(ChatRoute.parse(app,intent.setAction("app.prism.sms.OPEN_MESSAGE")));
        intent.setClassName(app,app.getPackageName()+".ChatEntry");
        assertTrue(ChatRoute.parse(app,intent).scheduled);
    }
    @Test public void draftsAreIsolatedWhenSwitchingAndClearing() throws Exception {
        open(first,7); ((EditText)get("draft")).setText("first draft");
        open(second,8); ((EditText)get("draft")).setText("second draft");
        open(first,7); assertEquals("first draft",((EditText)get("draft")).getText().toString());
        ((EditText)get("draft")).setText("");
        open(second,8); assertEquals("second draft",((EditText)get("draft")).getText().toString());
        open(first,7); assertEquals("",((EditText)get("draft")).getText().toString());
    }
    @Test public void selectedSubstringCopyUsesSensitiveFlag() throws Exception {
        TextView text=(TextView)call("selectable",new Class<?>[]{String.class,int.class},"only this part",18);
        android.text.Selection.setSelection((android.text.Spannable)text.getText(),5,9);
        assertTrue(text.onTextContextMenuItem(android.R.id.copy));
        ClipData data=ui.getSystemService(ClipboardManager.class).getPrimaryClip();
        assertEquals("this",data.getItemAt(0).getText().toString());
        assertTrue(data.getDescription().getExtras().getBoolean("android.content.extra.IS_SENSITIVE"));
    }
    @Test public void backupStartsProtectedAndScreenPrivacyFollowsPreferences() throws Exception {
        assertEquals(true,get("protectExport"));
        ui.getPreferences(0).edit().putBoolean("screenPrivacy",true).commit();
        call("updateScreenPrivacy",new Class<?>[]{});
        assertNotEquals(0,ui.getWindow().getAttributes().flags & WindowManager.LayoutParams.FLAG_SECURE);
        ui.getPreferences(0).edit().putBoolean("screenPrivacy",false).commit();
        call("updateScreenPrivacy",new Class<?>[]{});
        assertEquals(0,ui.getWindow().getAttributes().flags & WindowManager.LayoutParams.FLAG_SECURE);
    }
    @Test public void projectionDoesNotMutateReadFlagsAndCountsAllUnread() {
        List<Row> rows=new ArrayList<>();
        InboxProjection projection=new InboxProjection(rows,true,Collections.singleton(1L));
        Row latest=new Row(2,20,200,first,"read",1,0,0);
        projection.add(latest);
        projection.add(new Row(2,19,190,first,"older",1,0,1));
        projection.add(new Row(2,18,180,first,"oldest",1,0,1));
        projection.add(new Row(1,17,170,second,"pinned",1,0,1));
        projection.finish();
        assertEquals(2,rows.size()); assertEquals(1L,rows.get(0).thread);
        assertEquals(2,rows.get(1).unreadCount); assertFalse(latest.unread);
    }
    @Test public void predictionCacheSurvivesSequentialScanAtCapacity() {
        int size=12000;
        Map<String,Category> old=new LinkedHashMap<>();
        List<Row> rows=new ArrayList<>();
        for(int i=1;i<=size;i++) {
            Row row=new Row(1,i,i,first,"unclassified",1,0,0);
            rows.add(row);old.put(row.predictionKey(),Category.ORDERS);
        }
        PredictionCache cache=new PredictionCache(size); cache.restore(old);
        cache.lookup(new Row(2,12001,12001,second,"new",1,0,1),0);
        for(int i=0;i<size-1;i++) assertEquals(Category.ORDERS,cache.lookup(rows.get(i),i+1));
        cache.publish(); assertEquals(size,cache.snapshot().size());
        assertFalse(cache.snapshot().containsKey(rows.get(size-1).predictionKey()));
    }
    @Test public void snapshotStopsRetainingLargeBodiesAtLimit() {
        SmsRepository.Snapshot cache=new SmsRepository.Snapshot();
        String large=new String(new char[50000]);
        for (int i=0;i<40;i++) cache.add(new Row(1,i,i,first,large,1,0,0));
        assertNotNull(cache.rows);
        cache.add(new Row(1,41,41,first,large,1,0,0));
        assertNull(cache.rows);
    }

    @Test public void recycledPreviewShowsOnlyNewSenderAndUnreadState() throws Exception {
        Row older=new Row(7,23,200,first,"first preview",1,0,12);
        Row newer=new Row(8,24,201,second,"second preview",1,0,0);
        Class<?>[] signature={Row.class,Category.class,View.class};
        View initial=(View)call("summary",signature,older,null,null);
        assertNotNull(find(initial,"first preview"));
        assertEquals(View.VISIBLE,find(initial,"12").getVisibility());
        View next=(View)call("summary",signature,newer,null,initial);
        assertSame(initial,next);
        assertNull(find(next,"first preview")); assertNull(find(next,first));
        assertNotNull(find(next,"second preview"));
        assertNull(find(next,"12"));
        next.performClick();
        assertEquals(second,get("address"));
        assertEquals(8L,get("thread"));
    }

    @Test public void tappingSenderAvatarSelectsAndDeselectsWithoutOpeningChat() throws Exception {
        Row incoming=new Row(7,23,200,first,"Preview",1,0,1);
        View summary=(View)call("summary",new Class<?>[]{Row.class,Category.class,View.class},incoming,null,null);
        View avatar=((ViewGroup)summary).getChildAt(0);
        assertEquals("Select "+first,avatar.getContentDescription());
        assertTrue(avatar.performClick());
        assertEquals(1,((Map<?,?>)get("picked")).size());
        assertEquals(-1L,get("thread"));
        summary=(View)call("summary",new Class<?>[]{Row.class,Category.class,View.class},incoming,null,summary);
        avatar=((ViewGroup)summary).getChildAt(0);
        assertEquals("Deselect "+first,avatar.getContentDescription());
        assertTrue(avatar.performClick());
        assertEquals(0,((Map<?,?>)get("picked")).size());
    }

    @Test public void recycledChatResetsOtpAndSwipeState() throws Exception {
        open(first,7);
        String otp="Your OTP is 004 281. Do not share it.";
        Class<?>[] signature={Row.class,View.class};
        View initial=(View)call("bubble",signature,new Row(7,23,200,first,otp,1,0,1),null);
        TextView otpText=find(initial,otp);
        assertNotNull(otpText);
        android.text.Spanned styled=(android.text.Spanned)otpText.getText();
        android.text.style.ClickableSpan[] codes=styled.getSpans(0,otp.length(),android.text.style.ClickableSpan.class);
        assertEquals(1,codes.length);
        codes[0].onClick(otpText);
        assertEquals("004281",ui.getSystemService(ClipboardManager.class).getPrimaryClip().getItemAt(0).getText().toString());
        ((View)otpText.getParent()).setTranslationX(45);
        View next=(View)call("bubble",signature,new Row(7,24,210,first,"new text",2,0,0),initial);
        assertSame(initial,next); assertNull(find(next,otp));
        TextView body=find(next,"new text");
        assertEquals(0f,((View)body.getParent()).getTranslationX(),0.01f);
        assertEquals(0,((android.text.Spanned)body.getText()).getSpans(0,8,android.text.style.ClickableSpan.class).length);
    }
}
