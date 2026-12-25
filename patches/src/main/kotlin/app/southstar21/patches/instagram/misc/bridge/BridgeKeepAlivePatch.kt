package app.southstar21.patches.instagram.misc.bridge

import app.morphe.patcher.patch.Compatibility
import app.morphe.patcher.patch.resourcePatch
import app.southstar21.patches.instagram.shared.Constants.COMPATIBILITY_INSTAGRAM
import app.southstar21.patches.instagram.shared.Constants.COMPATIBILITY_INSTAGRAM_LITE
import org.w3c.dom.Element

private const val BRIDGE_SERVICE = "app.southstar21.extension.instagram.bridge.BridgeService"
private const val BRIDGE_WAKE_RECEIVER = "app.southstar21.extension.instagram.bridge.BridgeWakeReceiver"
private const val ACTION_WAKE_START = "app.southstar21.bridge.START"
private const val ACTION_WAKE_STOP = "app.southstar21.bridge.STOP"
private const val ACTION_SET_DEVICE = "app.southstar21.bridge.SET_DEVICE"

/**
 * Declares the bridge's foreground service in the patched app's manifest.
 *
 * <p>ColorOS caps how many apps can be locked in recents, and that cap is what used to decide
 * whether the bridge survived the app leaving the foreground. A foreground service is exempt from
 * it, so the process stays resident with a low-importance ongoing notification and the localhost
 * bridge keeps answering. The service class itself ships in the extension dex.
 */
private fun bridgeKeepAlivePatch(appName: String, compatibility: Compatibility) = resourcePatch(
    name = "$appName bridge keep-alive",
    description = "Keeps the localhost bridge running in the background with a foreground service.",
) {
    compatibleWith(compatibility)

    execute {
        document("AndroidManifest.xml").use { doc ->
            val application = doc.getElementsByTagName("application").item(0) as? Element
                ?: error("AndroidManifest.xml has no <application>")

            var hasService = false
            val services = doc.getElementsByTagName("service")
            for (i in 0 until services.length) {
                val existing = services.item(i) as? Element ?: continue
                if (existing.getAttribute("android:name") == BRIDGE_SERVICE) {
                    hasService = true
                    break
                }
            }
            if (!hasService) {
                val service = doc.createElement("service")
                service.setAttribute("android:name", BRIDGE_SERVICE)
                service.setAttribute("android:exported", "false")
                service.setAttribute("android:foregroundServiceType", "dataSync")
                service.setAttribute("android:stopWithTask", "false")
                application.appendChild(service)
            }

            var hasReceiver = false
            val receivers = doc.getElementsByTagName("receiver")
            for (i in 0 until receivers.length) {
                val existing = receivers.item(i) as? Element ?: continue
                val rName = existing.getAttribute("android:name")
                if (rName == BRIDGE_WAKE_RECEIVER) {
                    hasReceiver = true
                }
                // Isolate Meta's cross-app family_device_id / phone_id sync so clones never share phone_id
                var isPhoneIdReceiver = rName.contains("PhoneId", ignoreCase = true)
                if (!isPhoneIdReceiver) {
                    val actions = existing.getElementsByTagName("action")
                    for (j in 0 until actions.length) {
                        val act = actions.item(j) as? Element ?: continue
                        if (act.getAttribute("android:name") == "com.facebook.GET_PHONE_ID") {
                            isPhoneIdReceiver = true
                            break
                        }
                    }
                }
                if (isPhoneIdReceiver) {
                    existing.setAttribute("android:enabled", "false")
                    existing.setAttribute("android:exported", "false")
                }
            }
            if (!hasReceiver) {
                val receiver = doc.createElement("receiver")
                receiver.setAttribute("android:name", BRIDGE_WAKE_RECEIVER)
                receiver.setAttribute("android:enabled", "true")
                receiver.setAttribute("android:exported", "true")
                val filter = doc.createElement("intent-filter")
                val action = doc.createElement("action")
                action.setAttribute("android:name", ACTION_WAKE_START)
                filter.appendChild(action)
                val stopAction = doc.createElement("action")
                stopAction.setAttribute("android:name", ACTION_WAKE_STOP)
                filter.appendChild(stopAction)
                val deviceAction = doc.createElement("action")
                deviceAction.setAttribute("android:name", ACTION_SET_DEVICE)
                filter.appendChild(deviceAction)
                receiver.appendChild(filter)
                application.appendChild(receiver)
            }
        }
    }
}

internal val instagramBridgeKeepAlivePatch = bridgeKeepAlivePatch("Instagram", COMPATIBILITY_INSTAGRAM)

internal val instagramLiteBridgeKeepAlivePatch =
    bridgeKeepAlivePatch("Instagram Lite", COMPATIBILITY_INSTAGRAM_LITE)
