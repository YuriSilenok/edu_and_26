package com.example.pocom5;

import android.app.admin.DeviceAdminReceiver;
import android.app.admin.DevicePolicyManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.widget.Toast;

/**
 * Приёмник команд «администратор устройства» (Device Admin).
 *
 * Главная роль — защита от удаления:
 *  - пока приложение активно как администратор, Android НЕ позволяет удалить
 *    его штатно: в системном диалоге удаления требуется сначала отключить
 *    администратора;
 *  - onDisableRequested(...) показывает предупреждение системы, которое нельзя
 *    обойти без отключения админа.
 *
 * Если же устройство назначено Device Owner'ом (через adb, см. README), то
 * удаление блокируется полностью командой setUninstallBlocked() без диалогов.
 */
public class AdminReceiver extends DeviceAdminReceiver {

    /**
     * Родитель пытается отключить администратора, чтобы удалить приложение.
     * Требуется подтверждение в системном диалоге.
     */
    @Override
    public CharSequence onDisableRequested(Context context, Intent intent) {
        return "Без отключения этой защиты приложение нельзя удалить.\n\n"
                + "Если вы хотите снять защиту — войдите в «Родительский режим» "
                + "внутри приложения по паролю и нажмите «Снять защиту».";
    }

    @Override
    public void onDisabled(Context context, Intent intent) {
        Toast.makeText(context, "Защита снята: приложение теперь можно удалить", Toast.LENGTH_LONG).show();
    }

    /**
     * Вызывается системой после того, как Device Owner (полный родительский
     * контроль) успешно назначен через adb. Включаем полную блокировку удаления.
     */
    @Override
    public void onProfileProvisioningComplete(Context context, Intent intent) {
        DevicePolicyManager dpm =
                (DevicePolicyManager) context.getSystemService(Context.DEVICE_POLICY_SERVICE);
        if (dpm != null && dpm.isDeviceOwnerApp(context.getPackageName())) {
            ComponentName admin = new ComponentName(context, AdminReceiver.class);
            dpm.setUninstallBlocked(admin, context.getPackageName(), true);
        }
    }
}