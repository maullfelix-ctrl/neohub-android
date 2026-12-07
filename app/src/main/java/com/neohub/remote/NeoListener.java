package com.neohub.remote;

import android.service.notification.NotificationListenerService;

/**
 * Exists so Android can give NeoHub "Notification access": that is the permission that lets an
 * app see what other apps are playing (and pause them). NeoHub doesn't read notifications.
 */
public class NeoListener extends NotificationListenerService {
}
