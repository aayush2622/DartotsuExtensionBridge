package com.aayush262.dartotsu_extension_bridge

import com.alexmercerind.mediakitandroidhelper.MediaKitAndroidHelper
import com.aayush262.dartotsu_extension_bridge.aniyomi.AniyomiBridge
import com.aayush262.dartotsu_extension_bridge.CustomMethods
import com.aayush262.dartotsu_extension_bridge.cloudStream.CloudStreamBridge
import com.aayush262.dartotsu_extension_bridge.ireader.IreaderBridge
import com.aayush262.dartotsu_extension_bridge.kotatsu.KotatsuBridge
import com.aayush262.dartotsu_extension_bridge.shosetsu.ShosetsuBridge
import com.aayush262.dartotsu_extension_bridge.tsundoku.TsundokuBridge
import io.flutter.embedding.engine.plugins.FlutterPlugin
import io.flutter.embedding.engine.plugins.activity.ActivityAware
import io.flutter.embedding.engine.plugins.activity.ActivityPluginBinding
import io.flutter.plugin.common.MethodChannel

/** DartotsuExtensionBridgePlugin */
class DartotsuExtensionBridgePlugin : FlutterPlugin, ActivityAware {

    private lateinit var aniyomiBridge: AniyomiBridge
    private lateinit var cloudStreamBridge: CloudStreamBridge
    private lateinit var tsundokuBridge: TsundokuBridge
    private lateinit var ireaderBridge: IreaderBridge
    private lateinit var kotatsuBridge: KotatsuBridge
    private lateinit var shosetsuBridge: ShosetsuBridge
    private lateinit var loggerChannel: MethodChannel
    private lateinit var networkChannel: MethodChannel
    private lateinit var apkInstaller: ApkInstaller
    override fun onAttachedToEngine(binding: FlutterPlugin.FlutterPluginBinding) {
        loggerChannel = MethodChannel(
            binding.binaryMessenger, "flutterKotlinBridge.logger"
        )
        networkChannel = MethodChannel(
            binding.binaryMessenger, "flutterKotlinBridge.network"
        )

        Logger.init(loggerChannel)
        apkInstaller = ApkInstaller(binding.binaryMessenger)
        try {
            MediaKitAndroidHelper.setApplicationContextJava(binding.applicationContext)
        } catch (_: Throwable) {
            // The player engine is not part of this build.
        }
        val customMethods = CustomMethods(networkChannel)

        aniyomiBridge = AniyomiBridge(binding.applicationContext, customMethods).apply {
            attach(binding)
        }
        cloudStreamBridge = CloudStreamBridge(binding.applicationContext, customMethods).apply {
            attach(binding)
        }
        tsundokuBridge = TsundokuBridge(binding.applicationContext, customMethods).apply {
            attach(binding)
        }
        ireaderBridge = IreaderBridge(binding.applicationContext, customMethods).apply {
            attach(binding)
        }
        kotatsuBridge = KotatsuBridge(binding.applicationContext, customMethods).apply {
            attach(binding)
        }
        shosetsuBridge = ShosetsuBridge(binding.applicationContext, customMethods).apply {
            attach(binding)
        }
        Logger.log("Plugin attached to engine", LogLevel.INFO)
        println("Plugin attached to engine")

    }

    override fun onAttachedToActivity(binding: ActivityPluginBinding) =
        apkInstaller.attach(binding)

    override fun onDetachedFromActivity() = apkInstaller.detachActivity()

    override fun onReattachedToActivityForConfigChanges(binding: ActivityPluginBinding) =
        apkInstaller.attach(binding)

    override fun onDetachedFromActivityForConfigChanges() = apkInstaller.detachActivity()

    override fun onDetachedFromEngine(binding: FlutterPlugin.FlutterPluginBinding) {
        apkInstaller.detach()
        aniyomiBridge.detach()
        cloudStreamBridge.detach()
        tsundokuBridge.detach()
        ireaderBridge.detach()
        kotatsuBridge.detach()
        shosetsuBridge.detach()
        loggerChannel.setMethodCallHandler(null)
        networkChannel.setMethodCallHandler(null)

    }
}
