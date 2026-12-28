package com.longqi.r2chandle;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;

/** Lets a test notification be posted while the screen is off:
 *  am broadcast -a com.longqi.r2cled.TEST_LED -n com.longqi.r2cled/.TestReceiver */
public class TestReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        NotificationManager nm = context.getSystemService(NotificationManager.class);
        if (nm == null) return;
        if ("com.longqi.r2cled.CANCEL_LED".equals(intent.getAction())) {
            nm.cancel(1001);
            return;
        }
        NotificationChannel ch = new NotificationChannel(
                "led_test", "呼吸灯测试", NotificationManager.IMPORTANCE_DEFAULT);
        ch.enableLights(true);
        ch.setLightColor(Color.CYAN);
        nm.createNotificationChannel(ch);
        Notification n = new Notification.Builder(context, "led_test")
                .setSmallIcon(android.R.drawable.presence_online)
                .setContentTitle("R2C 呼吸灯测试")
                .setContentText("息屏看呼吸灯颜色和节奏")
                .setLights(Color.CYAN, 1000, 1000)
                .setAutoCancel(true)
                .build();
        n.flags |= Notification.FLAG_SHOW_LIGHTS;
        nm.notify(1001, n);
    }
}
