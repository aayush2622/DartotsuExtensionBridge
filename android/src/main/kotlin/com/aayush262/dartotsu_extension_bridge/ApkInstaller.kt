package com.aayush262.dartotsu_extension_bridge

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import io.flutter.embedding.engine.plugins.activity.ActivityPluginBinding
import io.flutter.plugin.common.BinaryMessenger
import io.flutter.plugin.common.MethodCall
import io.flutter.plugin.common.MethodChannel
import io.flutter.plugin.common.PluginRegistry
import java.io.File

/**
 * Opens Android's installer and keeps the failure code it answers with, so a
 * failed install can be told apart from a cancelled one.
 */
class ApkInstaller(messenger: BinaryMessenger) :
    MethodChannel.MethodCallHandler,
    PluginRegistry.ActivityResultListener {

    private val channel = MethodChannel(messenger, "flutterKotlinBridge.installer")
    private var binding: ActivityPluginBinding? = null
    private var pending: MethodChannel.Result? = null
    private var path: String? = null

    init {
        channel.setMethodCallHandler(this)
    }

    fun attach(activity: ActivityPluginBinding) {
        binding = activity
        activity.addActivityResultListener(this)
    }

    fun detachActivity() {
        binding?.removeActivityResultListener(this)
        binding = null
    }

    fun detach() {
        detachActivity()
        channel.setMethodCallHandler(null)
    }

    override fun onMethodCall(call: MethodCall, result: MethodChannel.Result) {
        if (call.method != "install") return result.notImplemented()
        val file = call.argument<String>("path")
        val activity = binding?.activity
        if (file == null || activity == null) return result.success(reply("unavailable"))
        finish("cancelled")
        pending = result
        path = file
        try {
            if (mayInstall(activity)) open(activity, file) else askPermission(activity)
        } catch (e: Exception) {
            finish("failed", message = e.message)
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?): Boolean {
        when (requestCode) {
            PERMISSION -> {
                val activity = binding?.activity
                val file = path
                if (activity != null && file != null && mayInstall(activity)) {
                    open(activity, file)
                } else {
                    finish("permission")
                }
            }

            INSTALL -> when (resultCode) {
                Activity.RESULT_OK -> finish("ok")
                Activity.RESULT_CANCELED -> finish("cancelled")
                else -> finish("failed", data?.getIntExtra("android.intent.extra.INSTALL_RESULT", 0))
            }

            else -> return false
        }
        return true
    }

    private fun mayInstall(activity: Activity) =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.O ||
            activity.packageManager.canRequestPackageInstalls()

    private fun askPermission(activity: Activity) {
        val intent = Intent(
            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.parse("package:${activity.packageName}"),
        )
        activity.startActivityForResult(intent, PERMISSION)
    }

    @Suppress("DEPRECATION")
    private fun open(activity: Activity, file: String) {
        val uri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            FileProvider.getUriForFile(
                activity,
                "${activity.packageName}.installFileProvider.install",
                File(file),
            )
        } else {
            Uri.fromFile(File(file))
        }
        val intent = Intent(Intent.ACTION_INSTALL_PACKAGE)
            .setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            .putExtra(Intent.EXTRA_RETURN_RESULT, true)
        activity.startActivityForResult(intent, INSTALL)
    }

    private fun reply(status: String, code: Int? = null, message: String? = null) =
        mapOf("status" to status, "code" to code, "message" to message)

    private fun finish(status: String, code: Int? = null, message: String? = null) {
        pending?.success(reply(status, code, message))
        pending = null
        path = null
    }

    private companion object {
        const val INSTALL = 0x4453
        const val PERMISSION = 0x4454
    }
}
