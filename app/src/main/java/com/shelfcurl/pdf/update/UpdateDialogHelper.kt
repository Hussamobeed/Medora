package com.shelfcurl.pdf.update

import android.view.Gravity
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import java.io.File

/**
 * UI flow for checking, confirming, downloading (with 0-100% progress),
 * checking install permission, and launching the APK installer.
 */
object UpdateDialogHelper {

    fun runSilentAutoCheck(activity: AppCompatActivity, manager: GitHubUpdateManager) {
        if (!manager.shouldRunAutoCheck()) return
        manager.markCheckedNow()
        activity.lifecycleScope.launch {
            when (val res = manager.checkForUpdate()) {
                is UpdateCheckResult.Available -> showUpdateAvailableDialog(activity, manager, res.info)
                is UpdateCheckResult.UpToDate, is UpdateCheckResult.Error -> Unit
            }
        }
    }

    fun runManualCheck(activity: AppCompatActivity, manager: GitHubUpdateManager) {
        val checkingDialog = AlertDialog.Builder(activity)
            .setTitle("التحقق من التحديثات")
            .setMessage("جاري الاتصال بـ GitHub…")
            .setCancelable(false)
            .show()

        activity.lifecycleScope.launch {
            manager.markCheckedNow()
            val result = manager.checkForUpdate()
            checkingDialog.dismiss()
            when (result) {
                is UpdateCheckResult.Available -> showUpdateAvailableDialog(activity, manager, result.info)
                is UpdateCheckResult.UpToDate -> {
                    Toast.makeText(activity, "التطبيق محدّث لأحدث إصدار", Toast.LENGTH_SHORT).show()
                }
                is UpdateCheckResult.Error -> {
                    Toast.makeText(activity, "تعذر التحقق من التحديثات: ${result.message}", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    fun showUpdateAvailableDialog(
        activity: AppCompatActivity,
        manager: GitHubUpdateManager,
        info: ReleaseUpdateInfo
    ) {
        val notes = info.releaseNotes.ifBlank { "لا توجد ملاحظات إضافية لهذا الإصدار." }
        val sizeStr = GitHubUpdateManager.formatFileSize(info.apkSizeBytes)
        val message = "الإصدار الجديد: ${info.tagName}\nحجم الملف: $sizeStr\n\nملاحظات الإصدار:\n$notes"

        AlertDialog.Builder(activity)
            .setTitle("يتوفر تحديث جديد")
            .setMessage(message)
            .setPositiveButton("تحديث الآن") { _, _ ->
                startDownloadAndInstall(activity, manager, info)
            }
            .setNegativeButton("لاحقاً", null)
            .show()
    }

    private fun startDownloadAndInstall(
        activity: AppCompatActivity,
        manager: GitHubUpdateManager,
        info: ReleaseUpdateInfo
    ) {
        val container = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 36, 48, 24)
        }
        val progressBar = ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = 0
        }
        val tvPercent = TextView(activity).apply {
            text = "0%"
            gravity = Gravity.END
            setPadding(0, 12, 0, 0)
        }
        container.addView(progressBar)
        container.addView(tvPercent)

        val progressDialog = AlertDialog.Builder(activity)
            .setTitle("جاري تنزيل التحديث (${info.tagName})")
            .setView(container)
            .setCancelable(false)
            .show()

        activity.lifecycleScope.launch {
            val result = manager.downloadApk(info.apkDownloadUrl) { pct ->
                progressBar.progress = pct
                tvPercent.text = "$pct%"
            }
            progressDialog.dismiss()

            result.onSuccess { apkFile ->
                triggerInstallWithPermissionCheck(activity, manager, apkFile)
            }.onFailure { err ->
                Toast.makeText(
                    activity,
                    "فشل تنزيل التحديث: ${err.message ?: "خطأ غير معروف"}",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    private fun triggerInstallWithPermissionCheck(
        activity: AppCompatActivity,
        manager: GitHubUpdateManager,
        apkFile: File
    ) {
        if (!manager.canInstallPackages()) {
            AlertDialog.Builder(activity)
                .setTitle("إذن التثبيت مطلوب")
                .setMessage("يرجى السماح لتطبيق ShelfCurl PDF بتثبيت التطبيقات من هذا المصدر ثم العودة لإكمال التحديث.")
                .setPositiveButton("فتح الإعدادات") { _, _ ->
                    activity.startActivity(manager.buildUnknownSourcesSettingsIntent())
                }
                .setNegativeButton("إلغاء", null)
                .show()
            return
        }
        manager.installApk(apkFile)
    }
}
