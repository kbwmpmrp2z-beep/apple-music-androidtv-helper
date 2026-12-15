package home.ovladac.tv;

import android.service.notification.NotificationListenerService;

/**
 * Prázdný posluchač oznámení: jen klíč k MediaSessionManager.getActiveSessions (přehrávání Apple Music).
 * Oznámení nečte. Povolení: adb shell cmd notification allow_listener home.ovladac.tv/.MediaListener
 */
public class MediaListener extends NotificationListenerService {}
