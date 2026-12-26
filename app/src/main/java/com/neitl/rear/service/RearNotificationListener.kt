package com.neitl.rear.service

import android.service.notification.NotificationListenerService

/**
 * Lightweight NotificationListenerService enabling standard Android MediaSessionManager
 * access to active media players (Yandex Music, VK Music, Spotify, YouTube, etc.)
 * without root or Shizuku.
 */
class RearNotificationListener : NotificationListenerService()
