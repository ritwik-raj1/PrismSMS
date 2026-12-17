package app.prism.sms;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.DatePickerDialog;
import android.app.Dialog;
import android.app.TimePickerDialog;
import android.content.SharedPreferences;
import android.content.Context;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.widget.ImageView;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import java.util.Calendar;
import java.util.Date;

/** Small destination for the Remind action; Android forbids receiver-to-Activity notification trampolines. */
public final class ReminderPicker extends Activity {
    private long thread,messageId,date;

    static void open(Context c,Row row) {
        c.startActivity(new Intent(c,ReminderPicker.class)
            .putExtras(NotificationActions.identity(row.thread,row.messageId,row.date)));
    }
    private Row current() {
        try {
            if (!NotificationPrivacy.unlocked(this)) return null;
            Row row=NotificationActions.lookup(this,thread,messageId,date);
            return row==null || NotificationActions.hidden(this,row) ? null : row;
        } catch (RuntimeException unavailable) { return null; }
    }
    @Override protected void onResume() {
        super.onResume();
        if (!NotificationPrivacy.canRead(this)) finish();
    }
    private Row message;
    private int sheet,ink,secondary,accent,optionFill;
    private boolean dark,amoled;

    @Override public void onCreate(Bundle state) {
        SharedPreferences preferences=getSharedPreferences("Main",MODE_PRIVATE);
        int mode=preferences.getInt("appearance",2);
        dark=mode==1 || mode==2 && (getResources().getConfiguration().uiMode
            & Configuration.UI_MODE_NIGHT_MASK)==Configuration.UI_MODE_NIGHT_YES;
        int choice=preferences.getInt("palette_"+mode,0);
        amoled=dark && choice==4;
        setTheme(amoled ? R.style.PrismReminderAmoled
            : dark ? R.style.PrismReminderDark : R.style.PrismReminderLight);
        super.onCreate(state);
        if (!dark && choice==4) choice=preferences.getInt("palette_0",0);
        if (preferences.getBoolean("screenPrivacy",false))
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        accent=Palette.colors(this,dark,choice,0)[0];
        sheet=amoled ? 0xff111111 : dark ? 0xff282731 : 0xfffcfbff;
        ink=dark ? Color.WHITE : 0xff20212a;
        secondary=dark ? 0xffbfc0c9 : 0xff616477;
        optionFill=Palette.mix(sheet,accent,dark ? .07f : .045f);
        thread=getIntent().getLongExtra(NotificationActions.THREAD,-1);
        messageId=getIntent().getLongExtra(NotificationActions.MESSAGE,-1);
        date=getIntent().getLongExtra(NotificationActions.DATE,-1);
        message=current();
        if (message==null) {
            Toast.makeText(this,"This SMS is no longer available",Toast.LENGTH_SHORT).show();
            finish(); return;
        }
        showOptions();
    }

    private int dp(int value) { return Math.round(value*getResources().getDisplayMetrics().density); }
    private GradientDrawable shape(int color,int radius) {
        GradientDrawable drawable=new GradientDrawable();
        drawable.setColor(color); drawable.setCornerRadius(dp(radius)); return drawable;
    }
    private TextView text(String value,int size,int color,boolean bold) {
        TextView view=new TextView(this);
        view.setText(value); view.setTextSize(size); view.setTextColor(color);
        if (bold) view.setTypeface(Typeface.create("sans-serif-medium",Typeface.NORMAL));
        return view;
    }
    private String when(long at) {
        Date date=new Date(at);
        return android.text.format.DateFormat.getDateFormat(this).format(date)+" · "
            +android.text.format.DateFormat.getTimeFormat(this).format(date);
    }
    private long tomorrowNine() {
        Calendar day=Calendar.getInstance(); day.add(Calendar.DAY_OF_MONTH,1);
        day.set(Calendar.HOUR_OF_DAY,9); day.set(Calendar.MINUTE,0);
        day.set(Calendar.SECOND,0); day.set(Calendar.MILLISECOND,0);
        return day.getTimeInMillis();
    }

    private void showOptions() {
        LinearLayout card=new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(18),dp(18),dp(18),dp(14));
        GradientDrawable background=new GradientDrawable(GradientDrawable.Orientation.TL_BR,
            new int[]{sheet,Palette.mix(sheet,accent,dark ? .045f : .025f)});
        background.setCornerRadius(dp(24)); card.setBackground(background);
        LinearLayout heading=new LinearLayout(this);
        heading.setGravity(Gravity.CENTER_VERTICAL);
        ImageView symbol=new ImageView(this); symbol.setImageResource(R.drawable.ic_reminder);
        symbol.setColorFilter(accent); symbol.setPadding(dp(8),dp(8),dp(8),dp(8));
        symbol.setBackground(shape(Palette.mix(sheet,accent,.15f),14));
        heading.addView(symbol,new LinearLayout.LayoutParams(dp(38),dp(38)));
        TextView title=text(SmsReminders.has(this,message.key()) ? "Change reminder" : "Remind me",21,ink,true);
        LinearLayout.LayoutParams titleParams=new LinearLayout.LayoutParams(0,-2,1f);
        titleParams.setMarginStart(dp(11)); heading.addView(title,titleParams);
        card.addView(heading);
        TextView from=text("About the SMS from "+People.lookup(this,message.address),13,secondary,false);
        from.setSingleLine(); from.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams fromParams=new LinearLayout.LayoutParams(-1,-2);
        fromParams.topMargin=dp(8); fromParams.bottomMargin=dp(15);
        card.addView(from,fromParams);

        long now=System.currentTimeMillis();
        option(card,"In 1 hour",when(now+SmsReminders.HOUR),R.drawable.ic_clock,
            () -> save(System.currentTimeMillis()+SmsReminders.HOUR));
        option(card,"In 3 hours",when(now+3*SmsReminders.HOUR),R.drawable.ic_clock,
            () -> save(System.currentTimeMillis()+3*SmsReminders.HOUR));
        long tomorrow=tomorrowNine();
        option(card,"Tomorrow morning",when(tomorrow),R.drawable.ic_reminder,
            () -> save(tomorrowNine()));
        option(card,"Choose date & time","Pick a time that works for you",R.drawable.ic_clock,this::pickDateTime);
        if (SmsReminders.has(this,message.key())) {
            TextView remove=text("Remove reminder",14,secondary,true);
            remove.setGravity(Gravity.CENTER);
            remove.setMinHeight(dp(48));
            remove.setBackground(new RippleDrawable(ColorStateList.valueOf(0x30888888),
                shape(Color.TRANSPARENT,14),null));
            remove.setOnClickListener(v -> remove());
            LinearLayout.LayoutParams removeParams=new LinearLayout.LayoutParams(-1,-2);
            removeParams.topMargin=dp(5); card.addView(remove,removeParams);
        }
        setContentView(card);
        Window window=getWindow();
        window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        WindowManager.LayoutParams params=window.getAttributes();
        params.width=Math.min(dp(420),getResources().getDisplayMetrics().widthPixels-dp(32));
        params.height=WindowManager.LayoutParams.WRAP_CONTENT;
        params.gravity=Gravity.CENTER; params.dimAmount=.4f;
        window.setAttributes(params);
        window.setWindowAnimations(R.style.MessageMenuMotion);
        setFinishOnTouchOutside(true);
    }

    private void option(LinearLayout parent,String title,String description,int icon,Runnable action) {
        LinearLayout row=new LinearLayout(this); row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(12),dp(7),dp(12),dp(7));
        row.setMinimumHeight(dp(60));
        row.setBackground(new RippleDrawable(ColorStateList.valueOf(0x24888888),
            shape(optionFill,16),null));
        ImageView symbol=new ImageView(this); symbol.setImageResource(icon);
        symbol.setColorFilter(accent); symbol.setPadding(dp(7),dp(7),dp(7),dp(7));
        symbol.setBackground(shape(Palette.mix(optionFill,accent,.12f),12));
        row.addView(symbol,new LinearLayout.LayoutParams(dp(34),dp(34)));
        LinearLayout labels=new LinearLayout(this); labels.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams labelsParams=new LinearLayout.LayoutParams(0,-2,1f);
        labelsParams.setMarginStart(dp(12)); row.addView(labels,labelsParams);
        labels.addView(text(title,15,ink,true));
        TextView detail=text(description,12,secondary,false);
        detail.setSingleLine(); detail.setEllipsize(android.text.TextUtils.TruncateAt.END);
        labels.addView(detail);
        row.setContentDescription(title+", "+description);
        row.setOnClickListener(v -> action.run());
        LinearLayout.LayoutParams params=new LinearLayout.LayoutParams(-1,-2);
        params.bottomMargin=dp(6); parent.addView(row,params);
    }

    private void save(long at) {
        if (at<System.currentTimeMillis()+30000) {
            Toast.makeText(this,"Choose a time at least 30 seconds from now",Toast.LENGTH_SHORT).show();
            return;
        }
        Row current=current();
        if (current==null) {
            Toast.makeText(this,"This SMS is no longer available",Toast.LENGTH_SHORT).show(); finish(); return;
        }
        try {
            SmsReminders.set(this,current,at);
        } catch (RuntimeException unavailable) {
            Toast.makeText(this,"Could not set this reminder",Toast.LENGTH_SHORT).show();
            return;
        }
        try { NotificationActions.updateReminderNotice(this,current,"Reminder set · "+when(at)); }
        catch (RuntimeException unavailable) { android.util.Log.w("PrismSMS","Reminder notification update deferred",unavailable); }
        Toast.makeText(this,"Reminder set for "+when(at),Toast.LENGTH_SHORT).show();
        finish();
    }

    private void remove() {
        if (current()==null) { finish(); return; }
        boolean removed;
        try { removed=SmsReminders.cancel(this,message.key()); }
        catch (RuntimeException unavailable) {
            Toast.makeText(this,"Could not remove this reminder",Toast.LENGTH_SHORT).show();
            return;
        }
        if (removed) {
            try { NotificationActions.updateReminderNotice(this,message,"Reminder removed"); }
            catch (RuntimeException unavailable) { android.util.Log.w("PrismSMS","Reminder notification update deferred",unavailable); }
            Toast.makeText(this,"Reminder removed",Toast.LENGTH_SHORT).show();
        }
        finish();
    }

    private void pickDateTime() {
        Calendar initial=Calendar.getInstance();
        SmsReminders.Item previous=SmsReminders.get(this,message.key());
        if (previous!=null && previous.at>System.currentTimeMillis()) initial.setTimeInMillis(previous.at);
        DatePickerDialog date=new DatePickerDialog(this,(picker,year,month,day) -> {
            TimePickerDialog time=new TimePickerDialog(this,(clock,hour,minute) -> {
                Calendar selected=Calendar.getInstance();
                selected.set(year,month,day,hour,minute,0); selected.set(Calendar.MILLISECOND,0);
                save(selected.getTimeInMillis());
            },initial.get(Calendar.HOUR_OF_DAY),initial.get(Calendar.MINUTE),
                android.text.format.DateFormat.is24HourFormat(this));
            time.setTitle("Choose time"); showPicker(time);
        },initial.get(Calendar.YEAR),initial.get(Calendar.MONTH),initial.get(Calendar.DAY_OF_MONTH));
        date.getDatePicker().setMinDate(System.currentTimeMillis()-1000);
        date.setTitle("Choose reminder date"); showPicker(date);
    }

    private void showPicker(Dialog dialog) {
        if ((getWindow().getAttributes().flags & WindowManager.LayoutParams.FLAG_SECURE)!=0)
            dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        dialog.show();
        if (dialog instanceof AlertDialog) {
            AlertDialog picker=(AlertDialog)dialog;
            for (int which:new int[]{AlertDialog.BUTTON_POSITIVE,AlertDialog.BUTTON_NEGATIVE}) {
                Button action=picker.getButton(which);
                if (action==null) continue;
                action.setAllCaps(false); action.setTextSize(14);
                action.setTypeface(Typeface.create("sans-serif-medium",Typeface.NORMAL));
                action.setIncludeFontPadding(true); action.setSingleLine(true);
                action.setMinimumHeight(dp(48)); action.setMinHeight(dp(48));
                action.setPadding(dp(10),dp(8),dp(10),dp(8));
                action.setStateListAnimator(null); action.setElevation(0f);
                action.setTextColor(accent);
                action.setBackground(new RippleDrawable(ColorStateList.valueOf(0x30888888),
                    shape(Color.TRANSPARENT,16),null));
            }
        }
        Window window=dialog.getWindow();
        if (window!=null) {
            window.setBackgroundDrawable(new InsetDrawable(shape(sheet,24),dp(12)));
            window.setWindowAnimations(R.style.MessageMenuMotion);
        }
    }
}
