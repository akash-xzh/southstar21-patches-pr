package app.southstar21.patches.instagram.misc.bridge

import app.morphe.patcher.Fingerprint
import app.morphe.patcher.extensions.InstructionExtensions.addInstruction
import app.morphe.patcher.patch.bytecodePatch
import app.southstar21.patches.instagram.shared.Constants.COMPATIBILITY_INSTAGRAM_LITE

private const val LITE_BRIDGE_CLASS = "Lapp/southstar21/extension/instagram/bridge/InstagramBridge;"

internal object LiteAppOnCreateFingerprint : Fingerprint(
    definingClass = "Lcom/facebook/lite/ClientApplicationSplittedShell;",
    name = "onCreate",
    parameters = listOf(),
    returnType = "V",
)

@Suppress("unused")
val instagramLiteBridgePatch = bytecodePatch(
    name = "Instagram Lite bridge (localhost)",
    description = "Starts a local 127.0.0.1:48918 HTTP bridge inside Instagram Lite for follow, post like, and reel like.",
) {
    compatibleWith(COMPATIBILITY_INSTAGRAM_LITE)
    extendWith("extensions/instagram.mpe")
    dependsOn(instagramLiteBridgeKeepAlivePatch)

    execute {
        LiteAppOnCreateFingerprint.method.addInstruction(
            0,
            "invoke-static { p0 }, $LITE_BRIDGE_CLASS->installAndKeepAlive(Landroid/content/Context;)V",
        )
    }
}
