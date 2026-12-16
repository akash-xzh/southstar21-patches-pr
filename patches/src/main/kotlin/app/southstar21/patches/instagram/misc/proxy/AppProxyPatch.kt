package app.southstar21.patches.instagram.misc.proxy

import app.morphe.patcher.extensions.InstructionExtensions.addInstruction
import app.morphe.patcher.extensions.InstructionExtensions.instructions
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.bytecodePatch
import app.southstar21.patches.instagram.misc.extension.markPatchIncluded
import app.southstar21.patches.instagram.misc.extension.sharedExtensionPatch
import app.southstar21.patches.instagram.shared.Constants.COMPATIBILITY_INSTAGRAM
import com.android.tools.smali.dexlib2.iface.Method
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.reference.StringReference

private const val PATCH_NAME = "App-only proxy"
private const val APP_PROXY_CLASS = "Lapp/southstar21/extension/instagram/proxy/AppProxy;"
private const val TIGON_SERVICE_LAYER = "Lcom/instagram/api/tigon/TigonServiceLayer;"
private const val TIGON_MNS_HOLDER = "Lcom/facebook/tigon/tigonmns/TigonMNSServiceHolder;"
private const val PROXY_READ = "getProxyHostAndPort"
private const val PROXY_HOST_PROPERTY = "https.proxyHost"

private fun refuse(detail: String): Nothing = throw PatchException("$PATCH_NAME: $detail")

@Suppress("unused")
val appProxyPatch = bytecodePatch(
    name = PATCH_NAME,
    description = "Sends Instagram through an HTTP proxy (host:port) without changing the proxy for other apps or the phone.",
) {
    compatibleWith(COMPATIBILITY_INSTAGRAM)
    dependsOn(sharedExtensionPatch)

    execute {
        val layer = classDefByOrNull(TIGON_SERVICE_LAYER)
            ?: refuse("the build has no $TIGON_SERVICE_LAYER")
        val reads = layer.methods.filter { it.readsProxy() }
        val read = reads.singleOrNull()
            ?: refuse("expected one $PROXY_READ() in $TIGON_SERVICE_LAYER, found ${reads.size}")
        val loadsHostProp = read.instructions.any { insn ->
            ((insn as? ReferenceInstruction)?.reference as? StringReference)?.string == PROXY_HOST_PROPERTY
        }
        if (!loadsHostProp) {
            refuse("$TIGON_SERVICE_LAYER->$PROXY_READ no longer reads \"$PROXY_HOST_PROPERTY\"")
        }

        mutableClassDefBy(TIGON_SERVICE_LAYER).methods.single { it.readsProxy() }.addInstruction(
            0,
            "invoke-static {}, $APP_PROXY_CLASS->route()V",
        )
        classDefByOrNull(TIGON_MNS_HOLDER)?.let {
            mutableClassDefBy(TIGON_MNS_HOLDER).methods
                .filter { m -> m.name == "<init>" && m.implementation != null }
                .forEach { ctor ->
                    val retIdx = ctor.instructions.indexOfLast { insn ->
                        insn.opcode == com.android.tools.smali.dexlib2.Opcode.RETURN_VOID
                    }
                    if (retIdx >= 0) {
                        ctor.addInstruction(
                            retIdx,
                            "invoke-static { p0 }, $APP_PROXY_CLASS->captureTigonHolder(Ljava/lang/Object;)V",
                        )
                    }
                }
        }
        markPatchIncluded(APP_PROXY_CLASS)
    }
}

private fun Method.readsProxy() =
    name == PROXY_READ && parameterTypes.isEmpty() && implementation != null
