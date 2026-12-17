package com.foodcam

import android.app.Activity
import android.content.ClipData
import android.content.Intent
import android.net.Uri
import android.widget.Toast

/**
 * 把一张照片交给系统分享面板。
 *
 * 用 MediaStore 的 content:// Uri 直接分享，不复制文件：接收方拿到的就是相册里那张，
 * 也不需要我们自己再维护一份临时副本。读权限靠 FLAG_GRANT_READ_URI_PERMISSION，
 * 同时塞一份 ClipData——Android 4.4 以后一些接收方只认 ClipData 里带过去的授权，
 * 只给 EXTRA_STREAM 会出现「附件打不开」。
 */
object Share {

    fun sendMultiple(activity: Activity, uris: List<Uri>, chooserTitle: String) {
        if (uris.isEmpty()) return
        if (uris.size == 1) {
            send(activity, uris[0], chooserTitle)
            return
        }
        val clip = ClipData.newRawUri("", uris[0]).apply {
            for (i in 1 until uris.size) addItem(ClipData.Item(uris[i]))
        }
        val send = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
            type = "image/*"
            putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
            clipData = clip
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(send, chooserTitle).apply {
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        try {
            activity.startActivity(chooser)
        } catch (t: Throwable) {
            Toast.makeText(activity, activity.getString(R.string.share_no_app), Toast.LENGTH_SHORT)
                .show()
        }
    }

    fun send(activity: Activity, uri: Uri, chooserTitle: String) {
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "image/jpeg"
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = ClipData.newRawUri("", uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(send, chooserTitle).apply {
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        try {
            activity.startActivity(chooser)
        } catch (t: Throwable) {
            Toast.makeText(activity, activity.getString(R.string.share_no_app), Toast.LENGTH_SHORT)
                .show()
        }
    }
}