# `com.google.ambient.streaming` — manifest inventory

Version 1.0.1393 (versionCode 100144700), minSdk 33, targetSdk 37 (Android 17 "DEV").
This app is a **privileged system app**: it holds signature/privileged permissions
(`CREATE_VIRTUAL_DEVICE`, `WRITE_SECURE_SETTINGS`, `INTERACT_ACROSS_USERS`,
`BLUETOOTH_PRIVILEGED`, `READ_PRIVILEGED_PHONE_STATE` …). It only runs signed with
the platform/Google key — relevant only to the **phone side**, not the Linux receiver.

## Services (the architecture in one list)
```
  com.google.ambient.streaming.appstreaming.cast.StreamingSessionManagerService
  com.google.ambient.streaming.multidevicesync.devicelink.ipc.DeviceLinkService
  com.google.ambient.streaming.appstreaming.services.ExoCompanionDeviceService
  com.google.ambient.streaming.multidevicesync.devicelink.dtdi.foreground.ForegroundDiscoveryService
  com.google.ambient.streaming.multidevicesync.devicelink.testcontroller.service.DeviceLinkMoblyTestControllerService
  com.google.ambient.streaming.api.ExoNearbySignalingService
  com.google.ambient.streaming.service.CdsNotificationListenerService
  com.google.ambient.streaming.appstreaming.notification.NotificationExtractionService
  com.google.ambient.streaming.appstreaming.cast.CastMirroringService
  com.google.ambient.streaming.multidevicesync.companion.CrossDeviceServicesCompanionDeviceService
```

## Streaming-relevant permissions
```
  android.permission.ACCESS_WIFI_STATE
  android.permission.ADD_ALWAYS_UNLOCKED_DISPLAY
  android.permission.ADD_MIRROR_DISPLAY
  android.permission.ADD_TRUSTED_DISPLAY
  android.permission.BLUETOOTH_ADMIN
  android.permission.BLUETOOTH_ADVERTISE
  android.permission.BLUETOOTH_CONNECT
  android.permission.BLUETOOTH_PRIVILEGED
  android.permission.BLUETOOTH_SCAN
  android.permission.CAPTURE_AUDIO_OUTPUT
  android.permission.CAPTURE_VOICE_COMMUNICATION_OUTPUT
  android.permission.COMPANION_APPROVE_WIFI_CONNECTIONS
  android.permission.CREATE_VIRTUAL_DEVICE
  android.permission.DELIVER_COMPANION_MESSAGES
  android.permission.MANAGE_WIFI_INTERFACES
  android.permission.MANAGE_WIFI_NETWORK_SELECTION
  android.permission.MEDIA_ROUTING_CONTROL
  android.permission.MODIFY_HANDOFF_SETTINGS
  android.permission.NEARBY_WIFI_DEVICES
  android.permission.OVERRIDE_WIFI_CONFIG
  android.permission.READ_HANDOFF_SETTINGS
  android.permission.READ_REMOTE_TASKS
  android.permission.READ_WIFI_CREDENTIAL
  android.permission.REQUEST_COMPANION_PROFILE_APP_STREAMING
  android.permission.REQUEST_COMPANION_PROFILE_COMPUTER
  android.permission.REQUEST_COMPANION_RUN_IN_BACKGROUND
  android.permission.REQUEST_COMPANION_SELF_MANAGED
  android.permission.REQUEST_TASK_HANDOFF
```

## Native libraries (arm64 split)
```
libjingle_peerconnection_so.so   6.8M   WebRTC (media, Exo path)
libopenscreen_jni.so             1.8M   Open Screen (Cast discovery/streaming)
libappcast_openscreen_jni.so     0.5M   Open Screen Cast receiver/sender (AppCast path)
libsendicondetection.so           20M   on-device ML (UI/icon detection)
libleveldbjni.so                       local KV store
```
