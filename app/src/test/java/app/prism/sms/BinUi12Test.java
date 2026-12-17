package app.prism.sms;

import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;
import android.Manifest;
import android.app.Application;
import android.app.AlertDialog;
import android.app.role.RoleManager;
import android.view.View;
import android.view.ViewGroup;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.lang.reflect.*;
import java.util.*;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowAlertDialog;

@RunWith(RobolectricTestRunner.class) @Config(sdk=35)
public class BinUi12Test {
    private static Object field(Object owner,String name) throws Exception {
        Field member=owner.getClass().getDeclaredField(name);
        member.setAccessible(true);
        return member.get(owner);
    }
    private static Object call(Object owner,String name,Class<?>[] types,Object... args) throws Exception {
        Method method=owner.getClass().getDeclaredMethod(name,types);
        method.setAccessible(true);
        return method.invoke(owner,args);
    }
    private static int count(View view,Class<?> kind) {
        int total=kind.isInstance(view) ? 1 : 0;
        if (view instanceof ViewGroup) {
            ViewGroup group=(ViewGroup)view;
            for(int i=0;i<group.getChildCount();i++) total+=count(group.getChildAt(i),kind);
        }
        return total;
    }
    @Test public void binUsesOneSelectionControlAndShowsActionsOnlyForSelectedItems() throws Exception {
        Application app=RuntimeEnvironment.getApplication();
        shadowOf(app).grantPermissions(Manifest.permission.READ_SMS,Manifest.permission.SEND_SMS,
            Manifest.permission.RECEIVE_SMS);
        shadowOf(app.getSystemService(RoleManager.class)).addHeldRole(RoleManager.ROLE_SMS);
        Main ui=Robolectric.buildActivity(Main.class).create().start().resume().get();
        try {
            Class<?> page=Class.forName("app.prism.sms.Main$Page");
            @SuppressWarnings("unchecked")
            Object bin=Enum.valueOf((Class<Enum>)page,"BIN");
            call(ui,"navigate",new Class<?>[]{page},bin);
            Object list=field(ui,"binList");
            Constructor<BinItem> constructor=BinItem.class.getDeclaredConstructor(String.class,Object.class);
            constructor.setAccessible(true);
            BinItem first=constructor.newInstance("one",Long.valueOf(System.currentTimeMillis()));
            BinItem second=constructor.newInstance("two",Long.valueOf(System.currentTimeMillis()));
            first.rows.add(new Row(1,11,100,"+12025550123","One",1,-1,0));
            second.rows.add(new Row(2,12,101,"+12025550124","Two",1,-1,0));
            call(list,"show",new Class<?>[]{List.class},Arrays.asList(first,second));
            LinearLayout actions=(LinearLayout)field(list,"actions");
            View select=(View)field(list,"select");
            assertNull(field(ui,"binSelection"));
            assertEquals(2,actions.getChildCount());
            assertEquals("Select messages",select.getContentDescription());
            assertEquals("Keep for 30 days",((TextView)actions.getChildAt(0)).getText().toString());
            assertEquals(0,count((View)field(ui,"header"),CheckBox.class));
            View row=(View)call(ui,"binRow",new Class<?>[]{BinItem.class,View.class},first,null);
            assertEquals(0,count(row,CheckBox.class));
            select.performClick();
            assertEquals(0,((Set<?>)field(ui,"binSelection")).size());
            View editing=(View)call(ui,"binRow",new Class<?>[]{BinItem.class,View.class},first,row);
            assertEquals(1,count(editing,CheckBox.class));
            call(list,"toggle",new Class<?>[]{BinItem.class},first);
            assertEquals(1,((Set<?>)field(ui,"binSelection")).size());
            assertEquals(3,actions.getChildCount());
            assertEquals("Restore",((TextView)actions.getChildAt(0)).getText().toString());
            assertEquals("Delete selected forever",actions.getChildAt(1).getContentDescription());
            assertEquals("Select all messages",select.getContentDescription());
            String deadline=(String)call(ui,"binDeadline",new Class<?>[]{BinItem.class},first);
            assertTrue(deadline.startsWith("Will be permanently deleted after "));
            call(list,"confirmErase",new Class<?>[]{boolean.class},false);
            AlertDialog confirmation=ShadowAlertDialog.getLatestAlertDialog();
            assertNotNull(confirmation);
            assertNotEquals(View.VISIBLE,confirmation.getButton(AlertDialog.BUTTON_POSITIVE).getVisibility());
            assertNotEquals(View.VISIBLE,confirmation.findViewById(android.R.id.message).getVisibility());
            assertTrue(confirmation.isShowing());
            confirmation.dismiss();
            select.performClick();
            assertEquals(2,((Set<?>)field(ui,"binSelection")).size());
            select.performClick();
            assertNull(field(ui,"binSelection"));
            assertEquals(2,actions.getChildCount());
        } finally { ui.finish(); }
    }
}
